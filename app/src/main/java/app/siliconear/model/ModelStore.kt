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
 * Modely v telefóne: katalóg známych modelov (zatiaľ v appke, `assets/models/<id>.json`, neskôr z repozitára),
 * nainštalované modely (`files/models/<id>/model.json` + súbory) a aktívny model.
 *
 * Modely sú vo vnútornom úložisku appky: odtiaľ sa načítajú citeľne rýchlejšie ako zo zdieľaného
 * úložiska. Inštalácia ([install]) kopíruje do `<id>.part`, overí veľkosť a sha256
 * každého súboru a až potom priečinok premenuje, takže polovičný model nikdy nie je „nainštalovaný“.
 */
object ModelStore {

    private const val BUNDLED = "models"

    fun root(c: Context) = File(c.filesDir, "models")
    fun dir(c: Context, id: String) = File(root(c), id)

    /** Sem sa dá model nahrať cez adb: `Android/data/<balík>/files/import/<ľubovoľný priečinok>/`. */
    fun incoming(c: Context): File? = c.getExternalFilesDir("import")

    // ---- katalóg a nainštalované modely ----

    /** Modely, ktoré appka pozná (aj nenainštalované): v appke + z indexu repozitára (index má prednosť). */
    fun catalog(c: Context): List<ModelManifest> {
        val bundled = c.assets.list(BUNDLED).orEmpty().filter { it.endsWith(".json") }.mapNotNull { name ->
            runCatching { ModelManifest.parse(c.assets.open("$BUNDLED/$name").bufferedReader().use { it.readText() }) }.getOrNull()
        }
        val remote = ModelRepo.cached(c)
        return remote + bundled.filter { b -> remote.none { it.id == b.id } }
    }

    /** Stiahnutý a overený priečinok [d] sa stane nainštalovaným modelom [m]. */
    @Synchronized
    fun adopt(c: Context, m: ModelManifest, d: File) {
        File(d, ModelManifest.FILE).writeText(m.raw)
        open.remove(m.id)?.release()
        val dst = dir(c, m.id)
        dst.deleteRecursively()
        check(d.renameTo(dst)) { "presun do ${dst.name} zlyhal" }
        if (Prefs.activeModel(c) == null) Prefs.setActiveModel(c, m.id)
    }

    /** Nainštalované modely (priečinok s `model.json` a všetkými súbormi v správnej veľkosti). */
    fun installed(c: Context): List<ModelManifest> {
        val known = catalog(c)
        return root(c).listFiles().orEmpty().filter { it.isDirectory && !it.name.endsWith(".part") && !it.name.endsWith(".download") }.mapNotNull { d ->
            runCatching { ModelManifest.parse(File(d, ModelManifest.FILE).readText()) }.getOrNull()
                ?.takeIf { m -> m.id == d.name && m.files.all { File(d, it.name).length() == it.size } }
                // Rovnaké súbory ako v katalógu appky: popis a texty z katalógu (môžu byť novšie, napr. preložené).
                ?.let { m -> known.firstOrNull { k -> k.id == m.id && k.version == m.version && k.files == m.files } ?: m }
        }.sortedBy { it.name }
    }

    /** Telefón má čip, pre ktorý je model skompilovaný. */
    fun deviceSupports(m: ModelManifest): Boolean {
        if (m.engine !in ENGINES) return false
        if (m.accelerator == "cpu") return true // appka je len pre arm64, CPU model beží všade
        val soc = Build.SOC_MODEL.trim()
        if (m.soc.isNotEmpty() && soc !in m.soc) return false
        return runCatching { NpuCompatibilityChecker.GoogleTensor.isDeviceSupported() }.getOrDefault(false)
    }

    /** Enginy, ktoré appka vie spustiť. */
    private val ENGINES = setOf(CanaryModel.ENGINE, WhisperModel.ENGINE, ParakeetModel.ENGINE)

    /** Čip telefónu (na zobrazenie). */
    fun soc(): String = Build.SOC_MODEL.trim().ifEmpty { "neznámy" }

    /**
     * Aktívny model: zvolený v nastaveniach, inak prvý nainštalovaný, ktorý na telefóne beží.
     * [id] = model, ktorý si vyžiadala appka (Extras.MODEL); ak nie je nainštalovaný, null.
     */
    fun activeManifest(c: Context, id: String? = null): ModelManifest? {
        val usable = installed(c).filter { deviceSupports(it) }
        if (id != null) return usable.firstOrNull { it.id == id }
        return usable.firstOrNull { it.id == Prefs.activeModel(c) } ?: usable.firstOrNull()
    }

    private val open = mutableMapOf<String, SpeechModel>()

    /** Aktívny model pripravený na prepis (inštancia sa drží, kým sa model nezmaže). */
    @Synchronized
    fun active(c: Context, id: String? = null): SpeechModel? {
        val m = activeManifest(c, id) ?: return null
        val existing = open[m.id]
        if (existing != null && existing.manifest.version == m.version) return existing.also { it.keepLoadedMs = Prefs.keepLoadedMs(c) }
        existing?.release()
        val model = when (m.engine) {
            CanaryModel.ENGINE -> CanaryModel(c, m, dir(c, m.id))
            WhisperModel.ENGINE -> WhisperModel(c, m, dir(c, m.id))
            ParakeetModel.ENGINE -> ParakeetModel(c, m, dir(c, m.id))
            else -> return null
        }
        model.keepLoadedMs = Prefs.keepLoadedMs(c)
        open[m.id] = model
        return model
    }

    @Synchronized
    fun remove(c: Context, id: String) {
        open.remove(id)?.release()
        dir(c, id).deleteRecursively()
    }

    // ---- inštalácia ----

    /** Odkiaľ sa kopírujú súbory modelu: priečinok v telefóne alebo priečinok vybraný v systémovom výbere. */
    interface Source {
        val label: String
        fun names(): Set<String>
        fun open(name: String): InputStream?
        /** Po úspešnej inštalácii (adb priečinok sa zmaže, aby nezaberal 2,3 GB dvakrát). */
        fun cleanUp() {}
    }

    class DirSource(private val d: File, private val deleteAfter: Boolean) : Source {
        override val label = d.absolutePath
        override fun names() = d.list().orEmpty().toSet()
        override fun open(name: String) = File(d, name).takeIf { it.isFile }?.inputStream()
        override fun cleanUp() { if (deleteAfter) d.deleteRecursively() }
    }

    /** Priečinok vybraný cez ACTION_OPEN_DOCUMENT_TREE. */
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
     * Ktorý model je v [src]: podľa `model.json`, ak ho priečinok má, inak podľa súborov modelu
     * z katalógu (stačia veľké súbory, malé ako slovník doplní appka zo svojej kópie).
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
            ?: throw IllegalStateException("chýba súbor $name")

    class Cancelled : RuntimeException("zrušené")

    /**
     * Nainštaluje model [m] zo [src]. Pomalé (GB), volať mimo hlavného vlákna. [progress] dostáva
     * skopírované a celkové bajty; [cancelled] sa kontroluje priebežne. Pri chybe ostane predošlá verzia.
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
                check(size == f.size) { "${f.name}: ${size} B, čakám ${f.size} B" }
                if (verify) {
                    val hex = digest.digest().joinToString("") { "%02x".format(it) }
                    check(hex == f.sha256) { "${f.name}: kontrolný súčet nesedí (poškodený alebo iný súbor)" }
                }
            }
            File(part, ModelManifest.FILE).writeText(m.raw)
            synchronized(this) {
                open.remove(m.id)?.release()
                val dst = dir(c, m.id)
                dst.deleteRecursively()
                check(part.renameTo(dst)) { "presun do ${dst.name} zlyhal" }
            }
            src.cleanUp()
        } finally {
            part.deleteRecursively()
        }
    }

    /**
     * Pri štarte: modely nahrané cez adb do [incoming] (každý vo vlastnom priečinku, alebo priamo
     * v ňom), a jednorazovo modely zo starého umiestnenia `files/canary` (verzia 0.1).
     */
    fun installPending(c: Context, log: (String) -> Unit) {
        migrateLegacy(c, log)
        val inc = incoming(c) ?: return log("úložisko na import nie je dostupné")
        log("import: ${inc.absolutePath} ${inc.list()?.toList()}")
        val dirs = listOf(inc) + inc.listFiles().orEmpty().filter { it.isDirectory }
        for (d in dirs) {
            val src = DirSource(d, deleteAfter = d != inc)
            val names = src.names()
            if (names.isEmpty() || names.all { File(d, it).isDirectory }) continue
            val m = runCatching { identify(c, src) }
                .onFailure { log("${d.name}: model.json sa nedá prečítať: ${it.message}") }.getOrNull()
            if (m == null) { log("${d.name}: nepoznám model zo súborov ${names.sorted()}"); continue }
            log("inštalujem ${m.name} z ${d.name}")
            runCatching { install(c, src, m) }
                .onSuccess {
                    if (d == inc) (m.files.map { it.name } + ModelManifest.FILE).forEach { File(inc, it).delete() }
                    log("${m.name} nainštalovaný")
                }
                .onFailure { log("${m.name}: inštalácia zlyhala: ${it.message}") }
        }
    }

    private fun migrateLegacy(c: Context, log: (String) -> Unit) {
        val old = File(c.filesDir, "canary")
        if (!old.isDirectory) return
        val m = catalog(c).firstOrNull { it.engine == CanaryModel.ENGINE } ?: return
        val dst = dir(c, m.id)
        val big = m.files.filter { !bundled(c, m, it.name) }
        if (!dst.exists() && big.all { File(old, it.name).length() == it.size }) {
            dst.mkdirs()
            big.forEach { File(old, it.name).renameTo(File(dst, it.name)) }
            m.files.filter { bundled(c, m, it.name) }.forEach { f ->
                c.assets.open("$BUNDLED/${m.id}/${f.name}").use { i -> File(dst, f.name).outputStream().use { i.copyTo(it) } }
            }
            File(dst, ModelManifest.FILE).writeText(m.raw)
            log("${m.name} presunutý zo starého umiestnenia")
        }
        old.deleteRecursively()
    }
}
