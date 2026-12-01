package app.siliconear.speech

import android.Manifest
import android.app.AppOpsManager
import android.content.ContextParams
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import android.os.SystemClock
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
 * Speech recognition for other apps through `SpeechRecognizer`. Apps connect explicitly:
 * `SpeechRecognizer.createSpeechRecognizer(ctx, ComponentName("com.luckypirates.siliconear",
 * "app.siliconear.speech.SiliconEarRecognitionService"))`.
 *
 * Audio: from the app's pipe (EXTRA_AUDIO_SOURCE), otherwise from the microphone chosen in settings.
 * Language: EXTRA_LANGUAGE and [Extras], otherwise the settings (see [RequestResolver]).
 * One request at a time (there is one TPU); another one gets ERROR_RECOGNIZER_BUSY.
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
            log("recognition: no usable model")
            callback.safe { error(SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE) }
            return
        }
        val defaults = RequestResolver.Defaults(Prefs.sourceLanguage(this), Prefs.targetLanguage(this), Prefs.punctuation(this))
        val punctuation = if (intent.hasExtra(Extras.PUNCTUATION)) intent.getBooleanExtra(Extras.PUNCTUATION, true) else null
        val request = when (val r = RequestResolver.resolve(model.manifest, intent.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE),
            intent.getStringExtra(Extras.TARGET_LANGUAGE), punctuation, defaults)) {
            is RequestResolver.Result.Unsupported -> { log("recognition: ${r.message}"); callback.safe { error(SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED) }; return }
            is RequestResolver.Result.Ok -> r.request
        }
        val options = Recognition.Options(
            fixer = Prefs.fixer(this),
            partialResults = intent.getBooleanExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false),
            // Silence length: from the app if it sends one, otherwise SiliconEar's setting.
            silenceMs = intent.getLongExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, Prefs.silenceMs(this)).coerceIn(300L, 30_000L),
            // Bounded like the silence: a huge value from the app would keep the microphone open indefinitely.
            minLengthMs = intent.getLongExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 0L).coerceIn(0L, MAX_MIN_LENGTH_MS),
        )
        val stream = intent.getParcelableExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, ParcelFileDescriptor::class.java)
        val listener = Events(callback, Languages.tag(request.target))
        log("recognition: ${model.manifest.id} ${request.source}→${request.target}" + if (stream != null) ", audio from the app" else "")

        if (stream != null) {
            // The caller records, we don't touch the microphone. Creating the attribution context tells
            // RecognitionService that the service handles data delivery itself; otherwise it checks
            // RECORD_AUDIO for the whole chain including SiliconEar, which fails whenever SiliconEar is in the
            // background (the usual case) and the caller gets ERROR_INSUFFICIENT_PERMISSIONS.
            createContext(ContextParams.Builder().setNextAttributionSource(callback.callingAttributionSource).build())
            val input = runCatching {
                AudioInput.Stream(
                    stream,
                    intent.getIntExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT),
                    intent.getIntExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1),
                    intent.getIntExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, AudioInput.RATE),
                )
            }.getOrElse { log("recognition: ${it.message}"); runCatching { stream.close() }; callback.safe { error(SpeechRecognizer.ERROR_CLIENT) }; return }
            begin(Recognition(model, request, input, options.copy(endpointing = false), listener), callback)
            return
        }

        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            log("recognition: SiliconEar has no microphone permission (allow it in the app)")
            callback.safe { error(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) }
            return
        }
        // The microphone records on behalf of the calling app (privacy indicator and permission accounting show it).
        val recordContext = createContext(ContextParams.Builder().setNextAttributionSource(callback.callingAttributionSource).build())
        val choice = Microphones.choose(this)
        bluetooth = choice.bluetooth
        // Reserve right away while Bluetooth is switching on (another request meanwhile = BUSY).
        currentCallback = callback
        Microphones.prepare(this, choice, ::log) { ready ->
            if (currentCallback !== callback) return@prepare // cancelled in the meantime
            val r = Recognition(model, request, AudioInput.Mic(recordContext, ready), options, listener)
            // SiliconEar's own dictation dialog may switch the silence ending while it listens.
            if (callback.callingUid == android.os.Process.myUid()) OwnSession.attach(r)
            begin(r, callback)
            watchMicSession(callback)
        }
    }

    private fun begin(r: Recognition, callback: Callback) {
        current = r
        currentCallback = callback
        r.start()
    }

    private val handler = Handler(Looper.getMainLooper())

    /**
     * Whether the app at the end of [source] may use the microphone right now: the permission is granted and
     * the RECORD_AUDIO app-op evaluates to allowed (a while-in-use grant is not allowed once the app is in the
     * background without a microphone foreground service). SiliconEar itself (dialog) is checked the same way.
     */
    private fun mayRecord(source: android.content.AttributionSource): Boolean {
        var s: android.content.AttributionSource? = source
        while (s != null) {
            val pkg = s.packageName ?: return false
            if (packageManager.checkPermission(Manifest.permission.RECORD_AUDIO, pkg) != PackageManager.PERMISSION_GRANTED) return false
            val mode = getSystemService(AppOpsManager::class.java).unsafeCheckOpNoThrow(AppOpsManager.OPSTR_RECORD_AUDIO, s.uid, pkg)
            if (mode != AppOpsManager.MODE_ALLOWED) return false
            s = s.next
        }
        return true
    }

    /**
     * The microphone records on the calling app's behalf only while that app may use the microphone right
     * now (foreground, or a foreground service with microphone access) and at most [MAX_MIC_SESSION_MS].
     * When it may not, recording stops and what was said so far is transcribed.
     */
    private fun watchMicSession(callback: Callback) {
        val startedAt = SystemClock.elapsedRealtime()
        val tick = object : Runnable {
            override fun run() {
                if (currentCallback !== callback) return
                val allowed = mayRecord(callback.callingAttributionSource)
                val tooLong = SystemClock.elapsedRealtime() - startedAt >= MAX_MIC_SESSION_MS
                if (!allowed || tooLong) {
                    log("recognition: " + if (tooLong) "longest session reached" else "the calling app may no longer use the microphone")
                    current?.stop()
                    return
                }
                handler.postDelayed(this, PRESENCE_CHECK_MS)
            }
        }
        handler.postDelayed(tick, PRESENCE_CHECK_MS)
    }

    // Only the app that owns the session may stop or cancel it (the framework also checks this per listener).
    override fun onStopListening(callback: Callback) {
        if (callback === currentCallback) current?.stop()
    }

    override fun onCancel(callback: Callback) {
        if (callback === currentCallback) finish()
    }

    private fun finish() {
        OwnSession.detach(current)
        current?.cancel()
        current = null
        currentCallback = null
        if (bluetooth) { Microphones.release(this); bluetooth = false }
    }

    override fun onDestroy() {
        finish()
        super.onDestroy()
    }

    /** Which languages are on the phone (installed model) and which could be installed. */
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

    /** An app asks to download a model: opens the model manager in SiliconEar. */
    override fun onTriggerModelDownload(recognizerIntent: Intent) {
        runCatching { startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure { log("can't open the model manager: ${it.message}") }
    }

    /** Session events → calling app. After a result or an error the session is released. */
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
            log("recognition: error $code ($message)")
            cb.safe { error(code) }
            if (currentCallback === cb) finish()
        }

        private fun results(text: String) = Bundle().apply {
            putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf(text))
            putFloatArray(SpeechRecognizer.CONFIDENCE_SCORES, floatArrayOf(1f))
            putString(Extras.RESULT_LANGUAGE, languageTag)
        }
    }

    /**
     * The app may have died meanwhile (RemoteException) – that's not an error of the service, but its session
     * ends: nobody would receive the result, and the microphone must not keep running for a dead app.
     */
    private inline fun Callback.safe(block: Callback.() -> Unit) {
        runCatching { block() }.onFailure {
            log("calling app not responding: ${it.message}")
            if (it is RemoteException && currentCallback === this) finish()
        }
    }

    private companion object {
        /** Upper bound for EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS. */
        const val MAX_MIN_LENGTH_MS = 60_000L
        /** Longest microphone session for another app. */
        const val MAX_MIC_SESSION_MS = 10 * 60_000L
        const val PRESENCE_CHECK_MS = 1_000L
    }
}
