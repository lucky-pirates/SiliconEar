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
 * Downloads models from [ModelRepo] straight into `files/models/<id>.download/`, resuming after an
 * interruption (HTTP Range). When all files are there, size and SHA-256 are verified and the folder
 * becomes the installed model ([ModelStore.adopt]). One model downloads at a time; it runs in
 * [app.siliconear.DownloadService] (a foreground service with a notification).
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

    /** How much of the model is already downloaded (from an interrupted download). */
    fun downloaded(c: Context, m: ModelManifest): Long =
        m.files.sumOf { minOf(File(dir(c, m.id), it.name).length(), it.size) }

    /** How much space is still needed (with a 200 MB margin) and how much is free. */
    fun space(c: Context, m: ModelManifest): Pair<Long, Long> =
        (m.totalSize - downloaded(c, m) + 200_000_000L) to StatFs(c.filesDir.path).availableBytes

    /** The phone is on a network billed by data (mobile data, shared hotspot). */
    fun metered(c: Context): Boolean {
        val cm = c.getSystemService(ConnectivityManager::class.java)
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    /** Discards a partial download. */
    fun discard(c: Context, id: String) { dir(c, id).deleteRecursively() }

    class Cancelled : RuntimeException("cancelled")

    /** Downloads and installs a model (called by the service, off the main thread). */
    fun run(c: Context, m: ModelManifest) {
        cancel = false
        val d = dir(c, m.id).apply { mkdirs() }
        val total = m.totalSize
        _state.value = State.Running(m.id, m.name, downloaded(c, m), total)
        try {
            val (need, free) = space(c, m)
            check(free >= need) { "not enough space: ${need / 1_000_000} MB needed, ${free / 1_000_000} MB free" }
            for (f in m.files) {
                val dest = File(d, f.name)
                fetch(ModelRepo.url(m, f), dest, f.size) { _state.value = State.Running(m.id, m.name, downloaded(c, m), total) }
            }
            _state.value = State.Running(m.id, m.name, total, total, verifying = true)
            for (f in m.files) {
                val file = File(d, f.name)
                check(file.length() == f.size) { "${f.name}: ${file.length()} B, expected ${f.size} B" }
                if (sha256(file) != f.sha256) {
                    file.delete() // damaged: downloaded again on the next attempt
                    error("${f.name}: checksum mismatch")
                }
            }
            ModelStore.adopt(c, m, d)
            _state.value = State.Done(m.id, m.name)
        } catch (t: Throwable) {
            _state.value = State.Failed(m.id, if (t is Cancelled) "" else t.message ?: t.javaClass.simpleName)
            if (t is Cancelled) _state.value = State.Idle
        }
    }

    /** Downloads [url] into [dest]; if part of it exists, continues from there (Range). */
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
                check(code == 200 || code == 206) { "HTTP $code for ${dest.name}" }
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
                check(dest.length() == size) { "${dest.name}: downloaded ${dest.length()} B of $size B" }
                return
            } catch (e: java.io.IOException) {
                // network outage: a few retries, then an error (the partial file stays for resuming)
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
