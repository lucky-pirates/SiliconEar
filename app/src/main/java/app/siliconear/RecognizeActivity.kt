package app.siliconear

import android.os.PowerManager
import android.annotation.SuppressLint
import androidx.compose.ui.res.stringResource
import android.Manifest
import android.app.Activity
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.IconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.withFrameMillis
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.unit.dp
import app.siliconear.model.Languages
import app.siliconear.model.ModelStore
import app.siliconear.speech.Extras
import app.siliconear.speech.Recognition
import app.siliconear.speech.RequestResolver
import app.siliconear.speech.SiliconEarRecognitionService
import app.siliconear.speech.OwnSession
import app.siliconear.ui.MicButton
import app.siliconear.ui.AutoStopToggle
import app.siliconear.ui.ElapsedTime
import app.siliconear.ui.rememberSilenceCountdown

/**
 * Dictation dialog for apps that call `RecognizerIntent.ACTION_RECOGNIZE_SPEECH`
 * (a microphone button). A panel at the bottom over the calling app: listens, shows live text and returns
 * the result via setResult or EXTRA_RESULTS_PENDINGINTENT. Transcription is done by SiliconEar's own
 * service; the caller's extras (language, [Extras]) are passed to it unchanged.
 */
class RecognizeActivity : ComponentActivity() {

    private enum class Phase { Starting, Listening, Transcribing, Failed }

    private var phase by mutableStateOf(Phase.Starting)
    private var text by mutableStateOf("")
    private var message by mutableStateOf("")
    private var level by mutableFloatStateOf(0f)
    /** Speech has started; since [lastSpeechAt] (elapsedRealtime) it's silent – countdown to the end of listening. */
    private var heard by mutableStateOf(false)
    private var lastSpeechAt by mutableLongStateOf(0L)
    /** Silence ends this dictation (switch in the panel; on for every new dictation). */
    private var autoStop by mutableStateOf(true)
    /** Recording time for the panel (elapsedRealtime): from ready to the end of recording. */
    private var startedAt by mutableStateOf<Long?>(null)
    private var endedAt by mutableStateOf<Long?>(null)
    /** The same silence length the service uses (from the app, otherwise the setting). */
    private val silenceMs by lazy {
        intent.getLongExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, Prefs.silenceMs(this)).coerceIn(300L, 30_000L)
    }
    /** Code for setResult if the user closes the dialog after an error. */
    private var failResult = Activity.RESULT_CANCELED
    private var finished = false
    /** A recognition request is running (not before the permission prompt, not after a failure). */
    private var listening = false

    private lateinit var recognizer: SpeechRecognizer
    // ComponentActivity, no fragments: lint's Fragment-version warning doesn't apply.
    @SuppressLint("InvalidFragmentVersionForActivityResult")
    private val askMic = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) listen() else fail(RecognizerIntent.RESULT_CLIENT_ERROR, getString(R.string.err_no_mic_permission))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        recognizer = SpeechRecognizer.createSpeechRecognizer(this, ComponentName(this, SiliconEarRecognitionService::class.java))
        recognizer.setRecognitionListener(listener)
        onBackPressedDispatcher.addCallback(this) { dismiss() }
        val prompt = intent.getStringExtra(RecognizerIntent.EXTRA_PROMPT)
        val languages = describeLanguages()
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Sheet(prompt, languages)
            }
        }
        if (savedInstanceState == null) start()
    }

    private fun start() {
        if (ModelStore.activeManifest(this) == null) {
            fail(RecognizerIntent.RESULT_CLIENT_ERROR, getString(R.string.err_no_model))
            return
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            askMic.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        listen()
    }

    /** Spoken and output language as the service will use them (for display). */
    private fun describeLanguages(): String {
        val m = ModelStore.activeManifest(this) ?: return ""
        val r = RequestResolver.resolve(
            m, intent.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE), intent.getStringExtra(Extras.TARGET_LANGUAGE), null,
            RequestResolver.Defaults(Prefs.sourceLanguage(this), Prefs.targetLanguage(this), true),
        )
        return when (r) {
            is RequestResolver.Result.Ok -> Languages.name(r.request.source) +
                if (r.request.target != r.request.source) " → ${Languages.name(r.request.target)}" else ""
            is RequestResolver.Result.Unsupported -> ""
        }
    }

    /** Stop button of the microphone notification: ends listening, what was said is transcribed. */
    private val notificationStop: () -> Unit = { if (listening && !finished) recognizer.stopListening() }

    /** The screen is off: the dialog is only hidden, the dictation goes on under the microphone notification. */
    private fun screenOff() = !getSystemService(PowerManager::class.java).isInteractive

    private fun listen() {
        listening = true
        DictationService.start(this, notificationStop)
        text = ""; message = ""; level = 0f; heard = false; phase = Phase.Starting
        autoStop = true; OwnSession.autoStop = true
        startedAt = null; endedAt = null
        // The caller's extras unchanged (language, translation, silence), plus partial results for the panel.
        val request = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        intent.extras?.let { request.putExtras(it) }
        request.removeExtra(RecognizerIntent.EXTRA_RESULTS_PENDINGINTENT)
        request.removeExtra(RecognizerIntent.EXTRA_RESULTS_PENDINGINTENT_BUNDLE)
        request.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        recognizer.startListening(request)
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) { phase = Phase.Listening; startedAt = SystemClock.elapsedRealtime() }
        override fun onBeginningOfSpeech() { heard = true; lastSpeechAt = SystemClock.elapsedRealtime() }
        override fun onRmsChanged(rmsdB: Float) {
            level = ((rmsdB + 2) / 12).coerceIn(0f, 1f)
            if (rmsdB > Recognition.SPEECH_RMS_DB) lastSpeechAt = SystemClock.elapsedRealtime()
        }
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() { phase = Phase.Transcribing; level = 0f; endedAt = SystemClock.elapsedRealtime() }
        override fun onPartialResults(partialResults: Bundle?) {
            partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.let { text = it }
        }
        override fun onResults(results: Bundle?) {
            val list = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
            if (list.isEmpty() || list.first().isBlank()) fail(RecognizerIntent.RESULT_NO_MATCH, getString(R.string.err_nothing_recognized))
            else deliver(ArrayList(list), results?.getFloatArray(SpeechRecognizer.CONFIDENCE_SCORES))
        }
        override fun onError(error: Int) {
            level = 0f
            when (error) {
                SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> fail(RecognizerIntent.RESULT_NO_MATCH, getString(R.string.err_nothing_heard))
                SpeechRecognizer.ERROR_NO_MATCH -> fail(RecognizerIntent.RESULT_NO_MATCH, getString(R.string.err_nothing_recognized))
                SpeechRecognizer.ERROR_AUDIO -> fail(RecognizerIntent.RESULT_AUDIO_ERROR, getString(R.string.err_mic))
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> fail(RecognizerIntent.RESULT_CLIENT_ERROR, getString(R.string.err_mic_permission))
                SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED -> fail(RecognizerIntent.RESULT_CLIENT_ERROR, getString(R.string.err_language))
                SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> fail(RecognizerIntent.RESULT_CLIENT_ERROR, getString(R.string.err_model_missing))
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> fail(RecognizerIntent.RESULT_CLIENT_ERROR, getString(R.string.err_busy))
                else -> fail(RecognizerIntent.RESULT_SERVER_ERROR, getString(R.string.err_failed_code, error))
            }
        }
        override fun onEvent(eventType: Int, params: Bundle?) {}
    }

    private fun fail(result: Int, why: String) {
        listening = false
        DictationService.stop(this, notificationStop)
        if (startedAt != null && endedAt == null) endedAt = SystemClock.elapsedRealtime()
        failResult = result
        message = why
        phase = Phase.Failed
    }

    /** Result to the calling app: into its PendingIntent if it sent one, otherwise via setResult. */
    private fun deliver(results: ArrayList<String>, confidence: FloatArray?) {
        if (finished) return
        finished = true
        DictationService.stop(this, notificationStop)
        val data = Intent()
            .putStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS, results)
            .putExtra(RecognizerIntent.EXTRA_CONFIDENCE_SCORES, confidence ?: FloatArray(results.size) { 1f })
        val pending = intent.getParcelableExtra(RecognizerIntent.EXTRA_RESULTS_PENDINGINTENT, PendingIntent::class.java)
        if (pending != null) {
            intent.getBundleExtra(RecognizerIntent.EXTRA_RESULTS_PENDINGINTENT_BUNDLE)?.let { data.putExtras(it) }
            runCatching { pending.send(this, Activity.RESULT_OK, data) }
            setResult(Activity.RESULT_OK)
        } else {
            setResult(Activity.RESULT_OK, data)
        }
        finish()
    }

    private fun dismiss() {
        if (finished) return
        finished = true
        DictationService.stop(this, notificationStop)
        recognizer.cancel()
        setResult(if (phase == Phase.Failed) failResult else Activity.RESULT_CANCELED)
        finish()
    }

    override fun onStop() {
        super.onStop()
        // The dialog is gone (home, another app): dictation is cancelled, the mic must not run without the panel.
        // Not when the screen went off: then the dictation goes on and the result reaches the app as usual.
        if (!isChangingConfigurations && !finished && !(listening && screenOff())) dismiss()
    }

    override fun onTopResumedActivityChanged(isTopResumedActivity: Boolean) {
        super.onTopResumedActivityChanged(isTopResumedActivity)
        // Another activity is on top (it may cover the panel while this one is only paused, e.g. a translucent
        // window of the calling app): the mic records under SiliconEar's permission, so it must stop too.
        if (!isTopResumedActivity && listening && !isChangingConfigurations && !finished && !screenOff()) dismiss()
    }

    override fun onDestroy() {
        DictationService.stop(this, notificationStop)
        recognizer.destroy()
        super.onDestroy()
    }

    @Composable
    private fun Sheet(prompt: String?, languages: String) {
        val listening = phase == Phase.Listening
        Box(
            Modifier.fillMaxSize()
                .background(Color.Black.copy(alpha = 0.45f))
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { dismiss() },
            contentAlignment = Alignment.BottomCenter,
        ) {
            // The same panel as the voice keyboard; only the keyboard button is a close button here.
            Surface(
                shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
                tonalElevation = 4.dp,
                modifier = Modifier.fillMaxWidth()
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {},
            ) {
                Column(
                    Modifier.navigationBarsPadding().padding(horizontal = 16.dp, vertical = 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    if (languages.isNotEmpty()) Text(
                        languages,
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(6.dp),
                    )
                    // there is no field: the live text is shown here, the newest words in view
                    if (text.isNotEmpty() && phase != Phase.Failed) {
                        val scroll = rememberScrollState()
                        LaunchedEffect(text) { scroll.animateScrollTo(scroll.maxValue) }
                        Text(
                            text,
                            style = MaterialTheme.typography.bodyLarge,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth().heightIn(max = 120.dp).verticalScroll(scroll).padding(bottom = 6.dp),
                        )
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        // three equal columns: close, microphone in the middle, auto-stop
                        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                            IconButton(onClick = { dismiss() }, modifier = Modifier.size(56.dp)) {
                                Icon(painterResource(R.drawable.ic_close), contentDescription = stringResource(R.string.action_close),
                                    tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(28.dp))
                            }
                        }
                        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                            MicButton(
                                active = listening, level = level,
                                countdown = rememberSilenceCountdown(listening && autoStop, heard, lastSpeechAt, silenceMs),
                                onClick = {
                                    when (phase) {
                                        Phase.Listening -> recognizer.stopListening()
                                        Phase.Failed -> listen()
                                        else -> {}
                                    }
                                },
                                size = 96.dp,
                                stop = listening && !autoStop,
                            )
                        }
                        // whether silence ends the dictation (only while it can still matter)
                        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                            if (phase == Phase.Starting || listening) AutoStopToggle(autoStop, onToggle = { on ->
                                autoStop = on
                                OwnSession.autoStop = on
                                // switched back on: the countdown starts from now, like the silence in the service
                                if (on) lastSpeechAt = SystemClock.elapsedRealtime()
                            }, size = 56.dp)
                        }
                    }
                    if (startedAt != null && (listening || phase == Phase.Transcribing)) ElapsedTime(startedAt, endedAt)
                    Text(
                        when (phase) {
                            Phase.Failed -> stringResource(R.string.dlg_failed, message)
                            Phase.Starting -> stringResource(R.string.dlg_preparing)
                            Phase.Listening -> prompt ?: stringResource(R.string.kb_listening)
                            Phase.Transcribing -> stringResource(R.string.dlg_transcribing)
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (phase == Phase.Failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        maxLines = if (phase == Phase.Failed) 3 else 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 40.dp),
                    )
                }
            }
        }
    }
}
