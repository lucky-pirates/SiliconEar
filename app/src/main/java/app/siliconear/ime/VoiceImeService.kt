package app.siliconear.ime

import app.siliconear.DictationService
import android.os.PowerManager
import android.content.ClipboardManager
import android.content.ClipData
import app.siliconear.R
import androidx.compose.ui.res.stringResource
import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.inputmethodservice.InputMethodService
import android.os.SystemClock
import android.view.View
import android.view.inputmethod.EditorInfo
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import app.siliconear.MainActivity
import app.siliconear.Prefs
import app.siliconear.model.Languages
import app.siliconear.model.ModelStore
import app.siliconear.model.SpeechModel
import app.siliconear.speech.AudioInput
import app.siliconear.speech.Microphones
import app.siliconear.speech.Recognition
import app.siliconear.ui.LanguageChips
import app.siliconear.ui.MicButton
import app.siliconear.ui.AutoStopToggle
import app.siliconear.ui.ElapsedTime
import app.siliconear.ui.rememberSilenceCountdown

/**
 * Voice keyboard: a panel with a microphone instead of keys. It starts listening when opened, shows the
 * partial transcript in the field as composing (underlined) text and commits it when you stop. Then,
 * depending on the setting, it switches back to the previous keyboard.
 *
 * Reached through the keyboard switcher, or through the microphone key of keyboards that switch to
 * a voice input method (subtype "voice", e.g. AOSP-based keyboards).
 *
 * Transcription runs in-process (model, microphone, [Recognition]), not through RecognitionService:
 * the keyboard itself records while it is on screen.
 */
class VoiceImeService : InputMethodService(), LifecycleOwner, SavedStateRegistryOwner {

    private enum class Phase { Idle, Starting, Listening, Transcribing, Failed }

    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedState = SavedStateRegistryController.create(this)
    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val savedStateRegistry: SavedStateRegistry get() = savedState.savedStateRegistry

    private var phase by mutableStateOf(Phase.Idle)
    private var partial by mutableStateOf("")
    private var message by mutableStateOf("")
    private var level by mutableFloatStateOf(0f)
    private var heard by mutableStateOf(false)
    private var lastSpeechAt by mutableLongStateOf(0L)
    /** Silence ends this dictation (switch in the panel; on for every new dictation). */
    private var autoStop by mutableStateOf(true)
    /** Recording time for the panel (elapsedRealtime): from ready to the end of recording. */
    private var startedAt by mutableStateOf<Long?>(null)
    private var endedAt by mutableStateOf<Long?>(null)
    private var languagesOpen by mutableStateOf(false)
    /** Changes when the language changes (the panel re-reads the settings). */
    private var prefsRev by mutableStateOf(0)

    private var recognition: Recognition? = null
    private var bluetooth = false
    /** Text before the cursor when dictation starts (spacing and capitals, see [DictationText]). */
    private var before: CharSequence? = null
    /** The field the keyboard is in now ([editorKey]). */
    private var currentEditor: String? = null
    /** The dictation went on with the screen off (or another field in front): its field is away. */
    private var background = false
    /** A result whose field wasn't there: inserted when the field returns, else put on the clipboard. */
    private var pendingText: String? = null
    /** Stop button of the microphone notification: ends the dictation and transcribes what was said. */
    private val notificationStop: () -> Unit = { recognition?.stop() }

    private fun log(m: String) = app.siliconear.AppLog.i(m)

    override fun onCreate() {
        super.onCreate()
        savedState.performRestore(null)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
    }

    override fun onCreateInputView(): View {
        // Compose in the keyboard window needs lifecycle owners on the window's root view.
        window.window?.decorView?.let {
            it.setViewTreeLifecycleOwner(this)
            it.setViewTreeSavedStateRegistryOwner(this)
        }
        return ComposeView(this).apply {
            setContent { MaterialTheme(colorScheme = darkColorScheme()) { Panel() } }
        }
    }

    override fun onStartInputView(editorInfo: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(editorInfo, restarting)
        move(Lifecycle.Event.ON_RESUME)
        languagesOpen = false
        val editor = editorKey(editorInfo)
        currentEditor = editor
        val running = recognition != null || phase == Phase.Starting
        // The same field again (a restart, or back after the screen was off) keeps the running dictation.
        if (running && editor == dictationEditor) { background = false; return }
        // Another field (e.g. the lock screen's) while a dictation goes on for its own field: leave it alone;
        // its text only ever goes to its own field.
        if (running && background) return
        pendingText?.let { text ->
            pendingText = null
            background = false
            phase = Phase.Idle
            if (editor == dictationEditor) {
                currentInputConnection?.commitText(text, 1)
                if (Prefs.imeReturn(this)) switchBack()
            } else {
                getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("SiliconEar", text))
                message = getString(R.string.kb_recovered)
            }
            return
        }
        // Any other field gets a new dictation, so speech meant for one field never lands in another
        // (another app's field, or a field that became a password).
        dictationEditor = editor
        if (isPassword(editorInfo)) {
            // Don't start the microphone by itself in a password field; tapping the mic still works.
            cancel(keepPartial = true)
            partial = ""; message = ""; level = 0f
            phase = Phase.Idle
            return
        }
        start()
    }

    /** The field the dictation was started for. */
    private var dictationEditor: String? = null

    private fun editorKey(e: EditorInfo?) = e?.let { "${it.packageName}/${it.fieldId}/${it.inputType}" }

    private fun isPassword(e: EditorInfo?): Boolean {
        val t = e?.inputType ?: return false
        val variation = t and EditorInfo.TYPE_MASK_VARIATION
        return when (t and EditorInfo.TYPE_MASK_CLASS) {
            EditorInfo.TYPE_CLASS_TEXT -> variation == EditorInfo.TYPE_TEXT_VARIATION_PASSWORD ||
                variation == EditorInfo.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD || variation == EditorInfo.TYPE_TEXT_VARIATION_WEB_PASSWORD
            EditorInfo.TYPE_CLASS_NUMBER -> variation == EditorInfo.TYPE_NUMBER_VARIATION_PASSWORD
            else -> false
        }
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        // The screen went off (or the lock screen's field went away while the dictation runs in the background):
        // the dictation goes on under the microphone notification, as with the screen on.
        val screenOn = getSystemService(PowerManager::class.java).isInteractive
        if ((recognition != null || phase == Phase.Starting) && (!screenOn || background)) {
            if (!background) log("keyboard: screen off, dictation goes on")
            background = true
            move(Lifecycle.Event.ON_PAUSE)
            super.onFinishInputView(finishingInput)
            return
        }
        // The keyboard is gone: the microphone must not keep running. Composing text stays in the field.
        cancel(keepPartial = true)
        phase = Phase.Idle
        move(Lifecycle.Event.ON_PAUSE)
        super.onFinishInputView(finishingInput)
    }

    override fun onDestroy() {
        cancel(keepPartial = true)
        // super.onDestroy() still calls onFinishInputView, so DESTROYED only afterwards.
        super.onDestroy()
        move(Lifecycle.Event.ON_DESTROY)
    }

    /** Lifecycle transition for Compose; nothing changes after destruction. */
    private fun move(event: Lifecycle.Event) {
        if (lifecycleRegistry.currentState != Lifecycle.State.DESTROYED) lifecycleRegistry.handleLifecycleEvent(event)
    }

    // ---- dictation ----

    private fun request(model: SpeechModel): SpeechModel.Request {
        return Prefs.request(this, model.manifest)
    }

    private fun start() {
        cancel(keepPartial = true)
        partial = ""; message = ""; level = 0f; heard = false
        autoStop = true; startedAt = null; endedAt = null
        val model = ModelStore.active(this)
        if (model == null) { fail(getString(R.string.err_no_model)); return }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            fail(getString(R.string.err_no_mic_permission_app)); return
        }
        before = currentInputConnection?.getTextBeforeCursor(64, 0)
        phase = Phase.Starting
        background = false
        DictationService.start(this, notificationStop)
        val request = request(model)
        val choice = Microphones.choose(this)
        bluetooth = choice.bluetooth
        val token = Any()
        startToken = token
        Microphones.prepare(this, choice, ::log) { ready ->
            if (startToken !== token) return@prepare // cancelled in the meantime
            val r = Recognition(
                model, request, AudioInput.Mic(this, ready),
                Recognition.Options(partialResults = true, silenceMs = Prefs.silenceMs(this), fixer = Prefs.fixer(this)),
                events,
            )
            r.endpointing = autoStop // the switch may have been flipped while the microphone was starting
            recognition = r
            log("keyboard: dictation ${request.source}→${request.target}")
            r.start()
        }
    }

    private var startToken: Any? = null

    private fun cancel(keepPartial: Boolean) {
        startToken = null
        recognition?.cancel()
        recognition = null
        DictationService.stop(this, notificationStop)
        if (keepPartial && ownField()) currentInputConnection?.finishComposingText()
        releaseMic()
    }

    /** The keyboard is in the field the dictation is for (its text may go there). */
    private fun ownField() = currentEditor == dictationEditor

    private fun releaseMic() {
        if (bluetooth) { Microphones.release(this); bluetooth = false }
    }

    private fun fail(why: String) {
        if (startedAt != null && endedAt == null) endedAt = SystemClock.elapsedRealtime()
        message = why
        phase = Phase.Failed
        level = 0f
    }

    private val events = object : Recognition.Listener {
        override fun onReady() { phase = Phase.Listening; startedAt = SystemClock.elapsedRealtime() }
        override fun onBeginningOfSpeech() { heard = true; lastSpeechAt = SystemClock.elapsedRealtime() }
        override fun onRms(rmsDb: Float) {
            level = ((rmsDb + 2) / 12).coerceIn(0f, 1f)
            if (rmsDb > Recognition.SPEECH_RMS_DB) lastSpeechAt = SystemClock.elapsedRealtime()
        }
        override fun onPartial(text: String) {
            partial = text
            if (ownField()) currentInputConnection?.setComposingText(DictationText.prepare(before, text), 1)
        }
        override fun onEndOfSpeech() { phase = Phase.Transcribing; level = 0f; endedAt = SystemClock.elapsedRealtime(); releaseMic() }
        override fun onResult(text: String) {
            recognition = null
            DictationService.stop(this@VoiceImeService, notificationStop)
            val prepared = DictationText.prepare(before, text)
            val inserted = ownField() && currentInputConnection?.commitText(prepared, 1) == true
            partial = ""
            phase = Phase.Idle
            if (!inserted) {
                // The field is away (screen off, lock screen): the text waits for it (see onStartInputView).
                pendingText = prepared
                log("keyboard: the text waits for its field")
                return
            }
            background = false
            if (Prefs.imeReturn(this@VoiceImeService)) switchBack()
        }
        override fun onError(code: Int, message: String) {
            recognition = null
            DictationService.stop(this@VoiceImeService, notificationStop)
            background = false
            releaseMic()
            if (ownField()) currentInputConnection?.finishComposingText()
            log("keyboard: error $code ($message)")
            fail(
                when (code) {
                    android.speech.SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> getString(R.string.err_nothing_heard)
                    android.speech.SpeechRecognizer.ERROR_NO_MATCH -> getString(R.string.err_nothing_recognized)
                    android.speech.SpeechRecognizer.ERROR_AUDIO -> getString(R.string.err_mic)
                    else -> getString(R.string.err_failed)
                },
            )
        }
    }

    /** Back to the previous keyboard (if there is one). */
    private fun switchBack() {
        if (!switchToPreviousInputMethod()) log("keyboard: no previous keyboard")
    }

    // ---- panel ----

    @Composable
    private fun Panel() {
        val listening = phase == Phase.Listening
        Surface(
            shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
            tonalElevation = 4.dp,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                Modifier.navigationBarsPadding().padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                LanguageBar()
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    // three equal columns: keyboard, microphone in the middle, backspace
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        IconButton(onClick = { cancel(keepPartial = true); phase = Phase.Idle; switchBack() }, modifier = Modifier.size(56.dp)) {
                            Icon(painterResource(R.drawable.ic_keyboard), contentDescription = stringResource(R.string.kb_keyboard),
                                tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(28.dp))
                        }
                    }
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        MicButton(
                            active = listening, level = level,
                            countdown = rememberSilenceCountdown(listening && autoStop, heard, lastSpeechAt, Prefs.silenceMs(this@VoiceImeService)),
                            onClick = {
                                when (phase) {
                                    Phase.Listening -> recognition?.stop()
                                    Phase.Idle, Phase.Failed -> start()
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
                            recognition?.endpointing = on
                            // switched back on: the countdown starts from now, like the silence in the recognizer
                            if (on) lastSpeechAt = SystemClock.elapsedRealtime()
                        }, size = 56.dp)
                    }
                }
                if (startedAt != null && (listening || phase == Phase.Transcribing)) ElapsedTime(startedAt, endedAt)
                Text(
                    when (phase) {
                        Phase.Failed -> message
                        Phase.Starting -> stringResource(R.string.dlg_preparing)
                        Phase.Listening -> partial.ifEmpty { stringResource(R.string.kb_listening) }
                        Phase.Transcribing -> partial.ifEmpty { stringResource(R.string.dlg_transcribing) }
                        Phase.Idle -> stringResource(R.string.kb_idle)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (phase == Phase.Failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 40.dp),
                )
                if (phase == Phase.Failed && message.contains("SiliconEar")) {
                    Button(onClick = {
                        startActivity(Intent(this@VoiceImeService, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }) { Text(stringResource(R.string.kb_open_app)) }
                }
            }
        }
    }

    /** Dictation language; tapping expands the choice (changes the default language in settings). */
    @Composable
    private fun LanguageBar() {
        val rev = prefsRev // read the state: the panel recomposes after a language change
        val m = ModelStore.activeManifest(this).takeIf { rev >= 0 } ?: return
        val (source, target) = Prefs.request(this, m)
        val label = Languages.name(source) + if (target != source) " → ${Languages.name(target)}" else ""
        Text(
            label + if (languagesOpen) "  ▴" else "  ▾",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.clickable { languagesOpen = !languagesOpen }.padding(6.dp),
        )
        if (!languagesOpen) return
        LanguageChips(m, source, target) { s, t ->
            Prefs.setSourceLanguage(this@VoiceImeService, s)
            Prefs.setTargetLanguage(this@VoiceImeService, t.takeIf { it != s })
            // after changing the spoken language the choice stays open (a translation can still be picked)
            if (s == source) languagesOpen = false
            prefsRev++
            start()
        }
    }
}
