package app.siliconear.debug

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import app.siliconear.canary.CanaryModel
import app.siliconear.speech.Extras
import app.siliconear.speech.SiliconEarRecognitionService
import java.io.File

/**
 * Debug build only: sends raw audio from a file to the service through a pipe (EXTRA_AUDIO_SOURCE), like
 * another app would, and logs the result (tag SiliconEarDebug). The phone must be unlocked with the app
 * in the foreground (Android refuses microphone-type data delivery to background callers).
 *
 * The file goes to `Android/data/<package>/files/debug/` (the first call creates the folder; the app
 * can't see folders created by adb shell):
 *
 *     adb shell am broadcast -n com.luckypirates.siliconear.debug/app.siliconear.debug.DebugTranscribeReceiver \
 *         --es file rec_48k_stereo.raw --ei rate 48000 --ei channels 2 --es lang sk-SK [--es target en] [--es model id] [--ez dump true]
 *
 * With `--ez dump true` Canary writes each piece's input and TPU results to `files/debug/dump/`.
 */
class DebugTranscribeReceiver : BroadcastReceiver() {
    private fun log(m: String) { Log.i("SiliconEarDebug", m) }

    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        val dir = app.getExternalFilesDir("debug")!!
        val name = intent.getStringExtra("file").orEmpty()
        // A plain file name in the debug folder only (no paths into the app's private files).
        if (name.isBlank() || name.contains('/') || name.contains('\\') || name == "." || name == "..") { log("invalid file name"); return }
        val file = File(dir, name)
        if (!file.isFile) { log("missing file ${file.absolutePath}; contents: ${dir.list()?.toList()}"); return }
        val pending = goAsync()
        val rate = intent.getIntExtra("rate", 16_000)
        val channels = intent.getIntExtra("channels", 1)
        val pipe = ParcelFileDescriptor.createPipe()
        val recognizer = SpeechRecognizer.createSpeechRecognizer(app, ComponentName(app, SiliconEarRecognitionService::class.java))
        val t0 = SystemClock.elapsedRealtime()
        val dump = intent.getBooleanExtra("dump", false)
        CanaryModel.dumpDir = if (dump) File(dir, "dump").also { it.deleteRecursively() } else null
        fun done() {
            CanaryModel.dumpDir = null
            recognizer.destroy(); runCatching { pipe[0].close() }; pending.finish()
        }
        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) = log("ready after ${SystemClock.elapsedRealtime() - t0} ms")
            override fun onBeginningOfSpeech() = log("beginning of speech")
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() = log("end of speech after ${SystemClock.elapsedRealtime() - t0} ms")
            override fun onPartialResults(partialResults: Bundle?) =
                log("partial: ${partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)}")
            override fun onResults(results: Bundle?) {
                log("RESULT after ${SystemClock.elapsedRealtime() - t0} ms [${results?.getString(Extras.RESULT_LANGUAGE)}]: " +
                    "${results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)}")
                done()
            }
            override fun onError(error: Int) { log("ERROR $error after ${SystemClock.elapsedRealtime() - t0} ms"); done() }
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        val request = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, pipe[0])
            .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, channels)
            .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, rate)
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        intent.getStringExtra("lang")?.let { request.putExtra(RecognizerIntent.EXTRA_LANGUAGE, it) }
        intent.getStringExtra("target")?.let { request.putExtra(Extras.TARGET_LANGUAGE, it) }
        intent.getStringExtra("model")?.let { request.putExtra(Extras.MODEL, it) }
        recognizer.startListening(request)
        log("sending ${file.name} (${file.length()} B, $rate Hz, $channels channels)")
        Thread {
            runCatching { ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]).use { out -> file.inputStream().use { it.copyTo(out) } } }
                .onFailure { log("writing to the pipe failed: ${it.message}") }
        }.start()
    }
}
