package app.siliconear.model

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.StatFs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Sťahovanie modelov z [ModelRepo] priamo do `files/models/<id>.download/` s pokračovaním po
 * prerušení (HTTP Range). Po stiahnutí všetkých súborov sa overí veľkosť a sha256 a priečinok sa
 * premenuje na nainštalovaný model ([ModelStore.adopt]). Naraz sa sťahuje jeden model; beží v
 * [app.siliconear.DownloadService] (služba v popredí s notifikáciou).
 */
object Downloads {
    sealed interface State {
        data object Idle : State
        data class Running(val id: String, val name: String, val done: Long, val total: Long, val verifying: Boolean = false) : State
        data class Failed(val id: String, val message: String) : State
        data class Done(val id: String, val name: String) : State
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state
    @Volatile private var cancel = false

    val busy get() = _state.value is State.Running

    fun cancel() { cancel = true }

    fun dismiss() { if (!busy) _state.value = State.Idle }

    fun dir(c: Context, id: String) = File(ModelStore.root(c), "$id.download")

    /** Koľko z modelu je už stiahnuté (z prerušeného sťahovania). */
    fun downloaded(c: Context, m: ModelManifest): Long =
        m.files.sumOf { minOf(File(dir(c, m.id), it.name).length(), it.size) }

    /** Koľko miesta ešte treba (so zálohou 200 MB) a koľko je voľného. */
    fun space(c: Context, m: ModelManifest): Pair<Long, Long> =
        (m.totalSize - downloaded(c, m) + 200_000_000L) to StatFs(c.filesDir.path).availableBytes

    /** Telefón je na sieti, ktorá sa platí podľa dát (mobilné dáta, zdieľaný hotspot). */
    fun metered(c: Context): Boolean {
        val cm = c.getSystemService(ConnectivityManager::class.java)
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    /** Zahodí rozpracované sťahovanie. */
    fun discard(c: Context, id: String) { dir(c, id).deleteRecursively() }

    class Cancelled : RuntimeException("zrušené")

    /** Stiahne a nainštaluje model (volá služba, mimo hlavného vlákna). */
    fun run(c: Context, m: ModelManifest) {
        cancel = false
        val d = dir(c, m.id).apply { mkdirs() }
        val total = m.totalSize
        _state.value = State.Running(m.id, m.name, downloaded(c, m), total)
        try {
            val (need, free) = space(c, m)
            check(free >= need) { "málo miesta: treba ${need / 1_000_000} MB, voľných ${free / 1_000_000} MB" }
            for (f in m.files) {
                val dest = File(d, f.name)
                fetch(ModelRepo.url(m, f), dest, f.size) { _state.value = State.Running(m.id, m.name, downloaded(c, m), total) }
            }
            _state.value = State.Running(m.id, m.name, total, total, verifying = true)
            for (f in m.files) {
                val file = File(d, f.name)
                check(file.length() == f.size) { "${f.name}: ${file.length()} B, čakám ${f.size} B" }
                if (sha256(file) != f.sha256) {
                    file.delete() // poškodený: pri ďalšom pokuse sa stiahne znova
                    error("${f.name}: kontrolný súčet nesedí")
                }
            }
            ModelStore.adopt(c, m, d)
            _state.value = State.Done(m.id, m.name)
        } catch (t: Throwable) {
            _state.value = State.Failed(m.id, if (t is Cancelled) "" else t.message ?: t.javaClass.simpleName)
            if (t is Cancelled) _state.value = State.Idle
        }
    }

    /** Stiahne [url] do [dest]; ak časť už existuje, pokračuje od nej (Range). */
    private fun fetch(url: String, dest: File, size: Long, progress: () -> Unit) {
        if (dest.length() == size) return
        if (dest.length() > size) dest.delete()
        var attempt = 0
        while (true) {
            if (cancel) throw Cancelled()
            val have = dest.length()
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.connectTimeout = 15_000
            conn.readTimeout = 60_000
            conn.instanceFollowRedirects = true
            if (have > 0) conn.setRequestProperty("Range", "bytes=$have-")
            try {
                val code = conn.responseCode
                val append = code == 206
                check(code == 200 || code == 206) { "HTTP $code pre ${dest.name}" }
                conn.inputStream.use { input ->
                    FileOutputStream(dest, append).use { out ->
                        val buf = ByteArray(1 shl 16)
                        var last = 0L
                        while (true) {
                            if (cancel) throw Cancelled()
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            val now = System.currentTimeMillis()
                            if (now - last > 300) { progress(); last = now }
                        }
                    }
                }
                progress()
                check(dest.length() == size) { "${dest.name}: stiahnutých ${dest.length()} B z $size B" }
                return
            } catch (e: java.io.IOException) {
                // výpadok siete: pár pokusov, potom chyba (rozpracovaný súbor ostane na pokračovanie)
                if (++attempt >= 3) throw e
                Thread.sleep(2_000L * attempt)
            } finally {
                conn.disconnect()
            }
        }
    }

    private fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { i ->
            val buf = ByteArray(1 shl 20)
            while (true) {
                if (cancel) throw Cancelled()
                val n = i.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
