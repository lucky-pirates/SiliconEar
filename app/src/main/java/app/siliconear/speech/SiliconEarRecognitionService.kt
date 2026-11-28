package app.siliconear.speech

import android.Manifest
import android.content.ContextParams
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.speech.RecognitionService
import android.speech.RecognitionSupport
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import app.siliconear.MainActivity
import app.siliconear.Prefs
import app.siliconear.model.Languages
import app.siliconear.model.ModelStore

/**
 * Prepis reči pre ostatné appky cez `SpeechRecognizer`. Appky sa pripájajú explicitne:
 * `SpeechRecognizer.createSpeechRecognizer(ctx, ComponentName("com.luckypirates.siliconear",
 * "app.siliconear.speech.SiliconEarRecognitionService"))`.
 *
 * Zvuk: z rúry od appky (EXTRA_AUDIO_SOURCE), inak vlastným mikrofónom podľa nastavení.
 * Jazyk: EXTRA_LANGUAGE a [Extras], inak nastavenia (pozri [RequestResolver]).
 * Naraz jedna požiadavka (TPU je jedno), ďalšia dostane ERROR_RECOGNIZER_BUSY.
 */
class SiliconEarRecognitionService : RecognitionService() {

    private var current: Recognition? = null
    private var currentCallback: Callback? = null
    private var bluetooth = false

    private fun log(m: String) = Log.i("SiliconEar", m)

    override fun onStartListening(intent: Intent, callback: Callback) {
        if (currentCallback != null) { callback.safe { error(SpeechRecognizer.ERROR_RECOGNIZER_BUSY) }; return }
        val model = ModelStore.active(this, intent.getStringExtra(Extras.MODEL))
        if (model == null) {
            log("prepis: žiadny použiteľný model")
            callback.safe { error(SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE) }
            return
        }
        val defaults = RequestResolver.Defaults(Prefs.sourceLanguage(this), Prefs.targetLanguage(this), Prefs.punctuation(this))
        val punctuation = if (intent.hasExtra(Extras.PUNCTUATION)) intent.getBooleanExtra(Extras.PUNCTUATION, true) else null
        val request = when (val r = RequestResolver.resolve(model.manifest, intent.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE),
            intent.getStringExtra(Extras.TARGET_LANGUAGE), punctuation, defaults)) {
            is RequestResolver.Result.Unsupported -> { log("prepis: ${r.message}"); callback.safe { error(SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED) }; return }
            is RequestResolver.Result.Ok -> r.request
        }
        val options = Recognition.Options(
            fixer = Prefs.fixer(this),
            partialResults = intent.getBooleanExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false),
            // Dĺžka ticha: appka, ak ju pošle, inak nastavenie SiliconEar.
            silenceMs = intent.getLongExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, Prefs.silenceMs(this)).coerceIn(300L, 30_000L),
            minLengthMs = intent.getLongExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 0L),
        )
        val stream = intent.getParcelableExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, ParcelFileDescriptor::class.java)
        val listener = Events(callback, Languages.tag(request.target))
        log("prepis: ${model.manifest.id} ${request.source}→${request.target}" + if (stream != null) ", zvuk od appky" else "")

        if (stream != null) {
            val input = runCatching {
                AudioInput.Stream(
                    stream,
                    intent.getIntExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT),
                    intent.getIntExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1),
                    intent.getIntExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, AudioInput.RATE),
                )
            }.getOrElse { log("prepis: ${it.message}"); runCatching { stream.close() }; callback.safe { error(SpeechRecognizer.ERROR_CLIENT) }; return }
            begin(Recognition(model, request, input, options.copy(endpointing = false), listener), callback)
            return
        }

        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            log("prepis: SiliconEar nemá povolený mikrofón (povoliť v appke)")
            callback.safe { error(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) }
            return
        }
        // Mikrofón nahráva v mene volajúcej appky (indikátor súkromia a účtovanie povolení ukážu ju).
        val recordContext = createContext(ContextParams.Builder().setNextAttributionSource(callback.callingAttributionSource).build())
        val choice = Microphones.choose(this)
        bluetooth = choice.bluetooth
        // Rezervovať hneď, kým sa zapína Bluetooth (ďalšia požiadavka medzitým = BUSY).
        currentCallback = callback
        Microphones.prepare(this, choice, ::log) { ready ->
            if (currentCallback !== callback) return@prepare // medzitým zrušené
            begin(Recognition(model, request, AudioInput.Mic(recordContext, ready), options, listener), callback)
        }
    }

    private fun begin(r: Recognition, callback: Callback) {
        current = r
        currentCallback = callback
        r.start()
    }

    override fun onStopListening(callback: Callback) {
        current?.stop()
    }

    override fun onCancel(callback: Callback) {
        finish()
    }

    private fun finish() {
        current?.cancel()
        current = null
        currentCallback = null
        if (bluetooth) { Microphones.release(this); bluetooth = false }
    }

    override fun onDestroy() {
        finish()
        super.onDestroy()
    }

    /** Ktoré jazyky sú v telefóne (nainštalovaný model) a ktoré by sa dali doinštalovať. */
    override fun onCheckRecognitionSupport(recognizerIntent: Intent, supportCallback: SupportCallback) {
        val installed = ModelStore.activeManifest(this)?.languages?.keys.orEmpty()
        val available = ModelStore.catalog(this).filter { ModelStore.deviceSupports(it) }.flatMap { it.languages.keys }.toSet() - installed
        supportCallback.onSupportResult(
            RecognitionSupport.Builder()
                .setInstalledOnDeviceLanguages(installed.sorted().map(Languages::tag))
                .setSupportedOnDeviceLanguages(available.sorted().map(Languages::tag))
                .build(),
        )
    }

    /** Appka žiada stiahnuť model: zatiaľ otvorí správcu modelov (import), sťahovanie príde neskôr. */
    override fun onTriggerModelDownload(recognizerIntent: Intent) {
        runCatching { startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure { log("správcu modelov sa nepodarilo otvoriť: ${it.message}") }
    }

    /** Udalosti relácie → volajúca appka. Po výsledku alebo chybe sa relácia uvoľní. */
    private inner class Events(private val cb: Callback, private val languageTag: String) : Recognition.Listener {
        override fun onReady() = cb.safe { readyForSpeech(Bundle()) }
        override fun onBeginningOfSpeech() = cb.safe { beginningOfSpeech() }
        override fun onRms(rmsDb: Float) = cb.safe { rmsChanged(rmsDb) }
        override fun onPartial(text: String) = cb.safe { partialResults(results(text)) }
        override fun onEndOfSpeech() {
            if (bluetooth) { Microphones.release(this@SiliconEarRecognitionService); bluetooth = false }
            cb.safe { endOfSpeech() }
        }
        override fun onResult(text: String) {
            cb.safe { results(results(text)) }
            if (currentCallback === cb) finish()
        }
        override fun onError(code: Int, message: String) {
            log("prepis: chyba $code ($message)")
            cb.safe { error(code) }
            if (currentCallback === cb) finish()
        }

        private fun results(text: String) = Bundle().apply {
            putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf(text))
            putFloatArray(SpeechRecognizer.CONFIDENCE_SCORES, floatArrayOf(1f))
            putString(Extras.RESULT_LANGUAGE, languageTag)
        }
    }

    /** Appka mohla medzitým zaniknúť (RemoteException) – to nie je chyba služby. */
    private inline fun Callback.safe(block: Callback.() -> Unit) {
        runCatching { block() }.onFailure { log("volajúca appka neodpovedá: ${it.message}") }
    }
}
