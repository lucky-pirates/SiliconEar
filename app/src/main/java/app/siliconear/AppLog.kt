package app.siliconear

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.core.content.FileProvider
import app.siliconear.model.ModelStore
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The app's log: always to logcat (tag SiliconEar); while the troubleshooting log is on (Settings, for an
 * hour, a day or until switched off), also to a private file in the app that only leaves it when the user
 * shares it. It holds events and timings (model, languages, microphone, errors), never recognized text.
 * Two files of [MAX_BYTES] at most: when the current one is full it replaces the older one.
 */
object AppLog {
    const val TAG = "SiliconEar"
    private const val MAX_BYTES = 1_000_000L
    /** "Until switched off". */
    const val FOREVER = Long.MAX_VALUE

    @Volatile private var dir: File? = null
    @Volatile private var until = 0L
    private val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.ROOT)

    fun init(c: Context) {
        dir = File(c.filesDir, "logs")
        until = Prefs.logUntil(c)
    }

    /** Until when the file log is on (epoch ms; [FOREVER]; 0 or past = off). */
    fun until(): Long = until

    fun enabled() = System.currentTimeMillis() < until

    /** Turns the file log on until [untilMs] (or off with 0); a new period starts with a header about the phone. */
    fun setUntil(c: Context, untilMs: Long) {
        val was = enabled()
        until = untilMs
        Prefs.setLogUntil(c, untilMs)
        if (enabled() && !was) {
            val version = runCatching { c.packageManager.getPackageInfo(c.packageName, 0).versionName }.getOrNull()
            write("I", "log on: SiliconEar $version, ${Build.MANUFACTURER} ${Build.MODEL}, ${ModelStore.soc()}, " +
                "Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT}), model ${Prefs.activeModel(c) ?: "none"}", null)
        }
    }

    fun i(m: String) {
        Log.i(TAG, m)
        write("I", m, null)
    }

    fun w(m: String, t: Throwable? = null) {
        Log.w(TAG, m, t)
        write("W", m, t)
    }

    @Synchronized
    private fun write(level: String, m: String, t: Throwable?) {
        if (!enabled()) return
        val d = dir ?: return
        runCatching {
            d.mkdirs()
            val f = File(d, "log.txt")
            if (f.length() > MAX_BYTES) f.renameTo(File(d, "log.1.txt"))
            val line = buildString {
                append(time.format(Date())).append(' ').append(level).append(' ').append(m).append('\n')
                if (t != null) append(Log.getStackTraceString(t)).append('\n')
            }
            f.appendText(line)
        }
    }

    /** Is there anything to share? */
    fun hasLog(c: Context) = File(c.filesDir, "logs/log.txt").length() > 0

    @Synchronized
    fun clear(c: Context) {
        File(c.filesDir, "logs").listFiles()?.forEach { it.delete() }
    }

    /** A share intent with the log (older part first) as one text file, or null when there is none. */
    @Synchronized
    fun shareIntent(c: Context): Intent? {
        val src = File(c.filesDir, "logs")
        val parts = listOf(File(src, "log.1.txt"), File(src, "log.txt")).filter { it.length() > 0 }
        if (parts.isEmpty()) return null
        val out = File(c.cacheDir, "logs").apply { mkdirs() }.let { File(it, "siliconear-log.txt") }
        out.outputStream().use { o -> parts.forEach { p -> p.inputStream().use { it.copyTo(o) } } }
        val uri = FileProvider.getUriForFile(c, "${c.packageName}.files", out)
        return Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_STREAM, uri)
            .putExtra(Intent.EXTRA_SUBJECT, "SiliconEar log")
            .also { it.clipData = ClipData.newRawUri("SiliconEar log", uri) }
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}
