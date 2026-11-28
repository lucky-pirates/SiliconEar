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
import app.siliconear.speech.Extras
import app.siliconear.speech.SiliconEarRecognitionService
import java.io.File

/**
 * Len v debug builde: pošle surový zvuk zo súboru službe cez rúru (EXTRA_AUDIO_SOURCE), ako cudzia
 * appka, a výsledok vypíše do logcatu (značka SiliconEarDebug). Funguje aj pri zamknutom telefóne.
 *
 * Súbor patrí do `Android/data/<balík>/files/debug/` (priečinok vytvorí prvé volanie; adb do
 * priečinkov, ktoré vytvoril shell, appka nevidí):
 *
 *     adb shell am broadcast -n com.luckypirates.siliconear/app.siliconear.debug.DebugTranscribeReceiver \
 *         --es file rec_48k_stereo.raw --ei rate 48000 --ei channels 2 --es lang sk-SK [--es target en] [--es model id]
 */
class DebugTranscribeReceiver : BroadcastReceiver() {
    private fun log(m: String) { Log.i("SiliconEarDebug", m) }

    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        val dir = app.getExternalFilesDir("debug")!!
        val file = File(dir, intent.getStringExtra("file") ?: "")
        if (!file.isFile) { log("chýba súbor ${file.absolutePath}; obsah: ${dir.list()?.toList()}"); return }
        val pending = goAsync()
        val rate = intent.getIntExtra("rate", 16_000)
        val channels = intent.getIntExtra("channels", 1)
        val pipe = ParcelFileDescriptor.createPipe()
        val recognizer = SpeechRecognizer.createSpeechRecognizer(app, ComponentName(app, SiliconEarRecognitionService::class.java))
        val t0 = SystemClock.elapsedRealtime()
        fun done() { recognizer.destroy(); runCatching { pipe[0].close() }; pending.finish() }
        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) = log("pripravené po ${SystemClock.elapsedRealtime() - t0} ms")
            override fun onBeginningOfSpeech() = log("začiatok reči")
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() = log("koniec reči po ${SystemClock.elapsedRealtime() - t0} ms")
            override fun onPartialResults(partialResults: Bundle?) =
                log("čiastočne: ${partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)}")
            override fun onResults(results: Bundle?) {
                log("VÝSLEDOK po ${SystemClock.elapsedRealtime() - t0} ms [${results?.getString(Extras.RESULT_LANGUAGE)}]: " +
                    "${results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)}")
                done()
            }
            override fun onError(error: Int) { log("CHYBA $error po ${SystemClock.elapsedRealtime() - t0} ms"); done() }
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
        log("posielam ${file.name} (${file.length()} B, $rate Hz, $channels kanály)")
        Thread {
            runCatching { ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]).use { out -> file.inputStream().use { it.copyTo(out) } } }
                .onFailure { log("zápis do rúry zlyhal: ${it.message}") }
        }.start()
    }
}
