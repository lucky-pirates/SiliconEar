package app.siliconear.model

import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import app.siliconear.Prefs
import app.siliconear.canary.CanaryModel
import app.siliconear.parakeet.ParakeetModel
import app.siliconear.whisper.WhisperModel
import com.google.ai.edge.litert.NpuCompatibilityChecker
import java.io.File
import java.io.InputStream
import java.security.MessageDigest

/**
 * Models on the phone: the catalog of known models (bundled `assets/models/<id>.json` plus the
 * repository index), installed models (`files/models/<id>/model.json` + files) and the active model.
 *
 * Models live in the app's internal storage, which loads noticeably faster than shared storage.
 * Installation ([install]) copies into `<id>.part`, checks the size and SHA-256 of every file and
 * only then renames the folder, so a half-copied model is never "installed".
 */
object ModelStore {

    private const val BUNDLED = "models"

    fun root(c: Context) = File(c.filesDir, "models")
    fun dir(c: Context, id: String) = File(root(c), id)

    /** Models can be pushed here over adb: `Android/data/<package>/files/import/`. */
    fun incoming(c: Context): File? = c.getExternalFilesDir("import")

    // ---- catalog and installed models ----

    /**
     * Models the app knows (installed or not). Bundled manifests stand in until the repository index is
     * downloaded; after that the index decides, so a bundled model that isn't in the repository (yet or
     * any more) is not offered for download.
     */
    fun catalog(c: Context): List<ModelManifest> {
        val remote = ModelRepo.cached(c)
        if (remote.isNotEmpty()) return remote
        return c.assets.list(BUNDLED).orEmpty().filter { it.endsWith(".json") }.mapNotNull { name ->
            runCatching { ModelManifest.parse(c.assets.open("$BUNDLED/$name").bufferedReader().use { it.readText() }) }.getOrNull()
        }
    }

    /** A downloaded and verified folder [d] becomes the installed model [m]. */
    @Synchronized
    fun adopt(c: Context, m: ModelManifest, d: File) {
        File(d, ModelManifest.FILE).writeText(m.raw)
        open.remove(m.id)?.release()
        val dst = dir(c, m.id)
        dst.deleteRecursively()
        check(d.renameTo(dst)) { "moving to ${dst.name} failed" }
        if (Prefs.activeModel(c) == null) Prefs.setActiveModel(c, m.id)
    }

    /** Installed models (a folder with `model.json` and all files in the right size). */
    fun installed(c: Context): List<ModelManifest> {
        val known = catalog(c)
        return root(c).listFiles().orEmpty().filter { it.isDirectory && !it.name.endsWith(".part") && !it.name.endsWith(".download") }.mapNotNull { d ->
            runCatching { ModelManifest.parse(File(d, ModelManifest.FILE).readText()) }.getOrNull()
                ?.takeIf { m -> m.id == d.name && m.files.all { File(d, it.name).length() == it.size } }
                // Same files as in the catalog: take description and texts from the catalog (may be newer, e.g. translated).
                ?.let { m -> known.firstOrNull { k -> k.id == m.id && k.version == m.version && k.files == m.files } ?: m }
        }.sortedBy { it.name }
    }

    /** The phone has the chip the model is compiled for (CPU models run everywhere). */
    fun deviceSupports(m: ModelManifest): Boolean {
        if (m.engine !in ENGINES) return false
        if (m.accelerator == "cpu") return true // the app is arm64 only, CPU models run on any phone
        val soc = Build.SOC_MODEL.trim()
        if (m.soc.isNotEmpty() && soc !in m.soc) return false
        return runCatching { NpuCompatibilityChecker.GoogleTensor.isDeviceSupported() }.getOrDefault(false)
    }

    /** Engines the app can run. */
    private val ENGINES = setOf(CanaryModel.ENGINE, WhisperModel.ENGINE, ParakeetModel.ENGINE)

    /** The phone's chip (for display). */
    fun soc(): String = Build.SOC_MODEL.trim().ifEmpty { "unknown" }

    /**
     * The active model: the one chosen in settings, otherwise the first installed one that runs here.
     * [id] = a model requested by the calling app (Extras.MODEL); null if it isn't installed.
     */
    fun activeManifest(c: Context, id: String? = null): ModelManifest? {
        val usable = installed(c).filter { deviceSupports(it) }
        if (id != null) return usable.firstOrNull { it.id == id }
        return usable.firstOrNull { it.id == Prefs.activeModel(c) } ?: usable.firstOrNull()
    }

    private val open = mutableMapOf<String, SpeechModel>()

    /** How long a model another app picked (not the owner's active one) stays loaded after its last use. */
    private const val OTHER_MODEL_KEEP_MS = 60_000L

    /**
     * The active model ready to transcribe (the instance is kept until the model is deleted).
     * A model requested by another app ([id]) is allowed, but at most the owner's active model and that one
     * stay in memory: the others are released, so an app can't load every installed model at once.
     */
    @Synchronized
    fun active(c: Context, id: String? = null): SpeechModel? {
        val m = activeManifest(c, id) ?: return null
        val ownerId = activeManifest(c)?.id
        for ((otherId, other) in open) if (otherId != m.id && otherId != ownerId) other.release()
        val keepMs = if (m.id == ownerId) Prefs.keepLoadedMs(c) else minOf(Prefs.keepLoadedMs(c), OTHER_MODEL_KEEP_MS)
        val existing = open[m.id]
        if (existing != null && existing.manifest.version == m.version) return existing.also { it.keepLoadedMs = keepMs }
        existing?.release()
        val model = when (m.engine) {
            CanaryModel.ENGINE -> CanaryModel(c, m, dir(c, m.id))
            WhisperModel.ENGINE -> WhisperModel(c, m, dir(c, m.id))
            ParakeetModel.ENGINE -> ParakeetModel(c, m, dir(c, m.id))
            else -> return null
        }
        model.keepLoadedMs = keepMs
        open[m.id] = model
        return model
    }

    @Synchronized
    fun remove(c: Context, id: String) {
        open.remove(id)?.release()
        dir(c, id).deleteRecursively()
    }

    // ---- installation ----

    /** Where model files are copied from: a folder on the phone or one picked in the system file picker. */
    interface Source {
        val label: String
        fun names(): Set<String>
        fun open(name: String): InputStream?
        /** After a successful install (an adb folder is deleted so the model doesn't take space twice). */
        fun cleanUp() {}
    }

    class DirSource(private val d: File, private val deleteAfter: Boolean) : Source {
        override val label = d.absolutePath
        override fun names() = d.list().orEmpty().toSet()
        override fun open(name: String) = File(d, name).takeIf { it.isFile }?.inputStream()
        override fun cleanUp() { if (deleteAfter) d.deleteRecursively() }
    }

    /** A folder picked with ACTION_OPEN_DOCUMENT_TREE. */
    class TreeSource(private val c: Context, private val tree: Uri) : Source {
        private val children: Map<String, Uri> by lazy {
            val parent = DocumentsContract.getTreeDocumentId(tree)
            val list = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parent)
            val cols = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            buildMap {
                c.contentResolver.query(list, cols, null, null, null)?.use { cur ->
                    while (cur.moveToNext()) put(cur.getString(1), DocumentsContract.buildDocumentUriUsingTree(tree, cur.getString(0)))
                }
            }
        }
        override val label: String get() = tree.lastPathSegment ?: tree.toString()
        override fun names() = children.keys
        override fun open(name: String) = children[name]?.let { c.contentResolver.openInputStream(it) }
    }

    /**
     * Which model is in [src]: from its `model.json` if present, otherwise by matching the files of a
     * catalog model (the large files are enough; small ones like the vocabulary come from the app).
     */
    fun identify(c: Context, src: Source): ModelManifest? {
        val names = src.names()
        if (ModelManifest.FILE in names) {
            return src.open(ModelManifest.FILE)?.bufferedReader()?.use { ModelManifest.parse(it.readText()) }
        }
        return catalog(c).firstOrNull { m -> m.files.all { it.name in names || bundled(c, m, it.name) } }
    }

    private fun bundled(c: Context, m: ModelManifest, name: String) =
        runCatching { c.assets.open("$BUNDLED/${m.id}/$name").close(); true }.getOrDefault(false)

    private fun openFile(c: Context, src: Source, m: ModelManifest, name: String): InputStream =
        src.open(name) ?: runCatching { c.assets.open("$BUNDLED/${m.id}/$name") }.getOrNull()
            ?: throw IllegalStateException("missing file $name")

    class Cancelled : RuntimeException("cancelled")

    /**
     * Installs model [m] from [src]. Slow (gigabytes), call off the main thread. [progress] gets copied
     * and total bytes; [cancelled] is checked as it goes. On failure the previous version stays.
     */
    fun install(
        c: Context, src: Source, m: ModelManifest,
        verify: Boolean = true,
        progress: (done: Long, total: Long, file: String) -> Unit = { _, _, _ -> },
        cancelled: () -> Boolean = { false },
    ) {
        val part = File(root(c), "${m.id}.part").apply { deleteRecursively(); mkdirs() }
        try {
            var done = 0L
            val total = m.totalSize
            val buf = ByteArray(1 shl 20)
            for (f in m.files) {
                val digest = MessageDigest.getInstance("SHA-256")
                var size = 0L
                openFile(c, src, m, f.name).use { input ->
                    File(part, f.name).outputStream().use { out ->
                        while (true) {
                            if (cancelled()) throw Cancelled()
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            if (verify) digest.update(buf, 0, n)
                            size += n
                            done += n
                            progress(done, total, f.name)
                        }
                    }
                }
                check(size == f.size) { "${f.name}: ${size} B, expected ${f.size} B" }
                if (verify) {
                    val hex = digest.digest().joinToString("") { "%02x".format(it) }
                    check(hex == f.sha256) { "${f.name}: checksum mismatch (damaged or different file)" }
                }
            }
            File(part, ModelManifest.FILE).writeText(m.raw)
            synchronized(this) {
                open.remove(m.id)?.release()
                val dst = dir(c, m.id)
                dst.deleteRecursively()
                check(part.renameTo(dst)) { "moving to ${dst.name} failed" }
            }
            src.cleanUp()
        } finally {
            part.deleteRecursively()
        }
    }

    /**
     * At startup: models pushed over adb into [incoming] (directly or in a subfolder), and once the
     * models from the old location `files/canary` (version 0.1).
     */
    fun installPending(c: Context, log: (String) -> Unit) {
        migrateLegacy(c, log)
        val inc = incoming(c) ?: return log("import storage is not available")
        log("import: ${inc.absolutePath} ${inc.list()?.toList()}")
        val dirs = listOf(inc) + inc.listFiles().orEmpty().filter { it.isDirectory }
        for (d in dirs) {
            val src = DirSource(d, deleteAfter = d != inc)
            val names = src.names()
            if (names.isEmpty() || names.all { File(d, it).isDirectory }) continue
            val m = runCatching { identify(c, src) }
                .onFailure { log("${d.name}: can't read model.json: ${it.message}") }.getOrNull()
            if (m == null) { log("${d.name}: no known model in files ${names.sorted()}"); continue }
            log("installing ${m.name} from ${d.name}")
            runCatching { install(c, src, m) }
                .onSuccess {
                    if (d == inc) (m.files.map { it.name } + ModelManifest.FILE).forEach { File(inc, it).delete() }
                    log("${m.name} installed")
                }
                .onFailure { log("${m.name}: installation failed: ${it.message}") }
        }
    }

    private fun migrateLegacy(c: Context, log: (String) -> Unit) {
        val old = File(c.filesDir, "canary")
        if (!old.isDirectory) return
        val m = catalog(c).firstOrNull { it.id == "canary-1b-v2-g5" } ?: return // the old location held only the TPU Canary
        val dst = dir(c, m.id)
        val big = m.files.filter { !bundled(c, m, it.name) }
        if (!dst.exists() && big.all { File(old, it.name).length() == it.size }) {
            dst.mkdirs()
            big.forEach { File(old, it.name).renameTo(File(dst, it.name)) }
            m.files.filter { bundled(c, m, it.name) }.forEach { f ->
                c.assets.open("$BUNDLED/${m.id}/${f.name}").use { i -> File(dst, f.name).outputStream().use { i.copyTo(it) } }
            }
            File(dst, ModelManifest.FILE).writeText(m.raw)
            log("${m.name} moved from the old location")
        }
        old.deleteRecursively()
    }
}
