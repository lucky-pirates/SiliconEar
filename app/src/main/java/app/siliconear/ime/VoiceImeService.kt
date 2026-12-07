package app.siliconear.ime

import android.os.Handler
import android.os.Looper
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
    /** The field the keyboard is in now ([editorKey]) and its app. */
    private var currentEditor: String? = null
    private var currentPackage: String? = null
    /** The app whose field the dictation is for. */
    private var dictationPackage: String? = null
    /** The dictation went on with the screen off (or another field in front): its field is away. */
    private var background = false
    /** A result whose field wasn't there: inserted when the field returns, else put on the clipboard. */
    private var pendingText: String? = null
    /**
     * What of this dictation is already committed in the field, and what is there as composing text. When the
     * screen goes off the app commits the composing text itself; after that only the rest is added, so the
     * beginning isn't written twice.
     */
    private var inField = ""
    private var composing = ""

    private fun log(m: String) = app.siliconear.AppLog.i(m)

    override fun onCreate() {
        super.onCreate()
        savedState.performRestore(null)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        // Used as a voice keyboard another keyboard switches to (and back from): a new service means a switch.
        // Kept as the keyboard ("back to the keyboard" off), a new service is just Android recreating it, and it
        // must not show itself (and start the microphone) in a field the app didn't open the keyboard for.
        justSwitched = Prefs.imeReturn(this)
    }

    override fun onUnbindInput() {
        handler.removeCallbacks(showWhenBound)
        super.onUnbindInput()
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

    /**
     * Set when this keyboard has just been switched to: a new keyboard service, or one that switched back to the
     * previous keyboard (Android may keep it running for the next switch).
     * Some apps (e.g. Claude, Discord) don't ask for the new keyboard to be shown after another keyboard switched
     * to it (its mic key): the old keyboard hides and nothing appears until the field is tapped again. So the first
     * field after the switch shows the keyboard itself.
     */
    private var justSwitched = false

    private val handler = Handler(Looper.getMainLooper())
    // Removed again in onUnbindInput, onStartInputView and onDestroy.
    private val showWhenBound = Runnable { showAfterSwitch("bound") }

    override fun onBindInput() {
        super.onBindInput()
        // The field may not come at all (onStartInput) when the app hides the keyboard while the switch happens, so
        // the keyboard is shown from here too, once the binding settled.
        if (justSwitched) {
            handler.removeCallbacks(showWhenBound)
            handler.postDelayed(showWhenBound, 150)
        }
    }

    override fun onStartInput(editorInfo: EditorInfo?, restarting: Boolean) {
        super.onStartInput(editorInfo, restarting)
        if (!isStandIn(editorInfo)) showAfterSwitch("field")
    }

    private fun showAfterSwitch(from: String) {
        if (!justSwitched) return
        // Only while this is the selected keyboard, not for a field that comes in while switching back.
        if (!isSelected()) return
        justSwitched = false
        if (!isInputViewShown) {
            log("keyboard: the app didn't show the keyboard after the switch, showing it ($from)")
            requestShowSelf(0)
        }
    }

    /** This keyboard is the selected one (not, e.g., while switching back to the previous keyboard). */
    private fun isSelected(): Boolean {
        val selected = android.provider.Settings.Secure.getString(contentResolver, android.provider.Settings.Secure.DEFAULT_INPUT_METHOD)
        return selected != null && android.content.ComponentName.unflattenFromString(selected) == ownComponent
    }

    private val ownComponent by lazy { android.content.ComponentName(this, VoiceImeService::class.java) }

    override fun onStartInputView(editorInfo: EditorInfo?, restarting: Boolean) {
        justSwitched = false
        handler.removeCallbacks(showWhenBound)
        super.onStartInputView(editorInfo, restarting)
        move(Lifecycle.Event.ON_RESUME)
        languagesOpen = false
        val editor = editorKey(editorInfo)
        currentEditor = editor
        currentPackage = editorInfo?.packageName
        val running = recognition != null || phase == Phase.Starting
        // Back in the dictation's app after the screen was off: a field of the same app that isn't a password
        // field counts as its field (apps may give the field a new id when the window comes back).
        val sameApp = background && currentPackage != null && currentPackage == dictationPackage && !isPassword(editorInfo)
        // The same field again (a restart, or back after the screen was off) keeps the running dictation.
        if (running && (editor == dictationEditor || sameApp)) {
            if (background) { log("keyboard: back in the dictation's field" + if (editor != dictationEditor) " (new field id)" else ""); reattach() }
            dictationEditor = editor
            background = false
            return
        }
        // Another app's field (e.g. the lock screen's) while a dictation goes on for its own field: leave it
        // alone; its text only ever goes to its own app.
        if (running && background) { log("keyboard: another app's field while dictating in the background, left alone"); return }
        pendingText?.let { text ->
            pendingText = null
            phase = Phase.Idle
            if (editor == dictationEditor || sameApp) {
                reattach()
                currentInputConnection?.commitText(rest(text), 1)
                log("keyboard: waiting text inserted (${text.length} characters)")
                background = false
                inField = ""; composing = ""
                if (Prefs.imeReturn(this)) switchBack()
            } else {
                background = false
                toClipboard(rest(text))
                message = getString(R.string.kb_recovered)
                log("keyboard: waiting text put on the clipboard (another field)")
                inField = ""; composing = ""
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

    /**
     * No real field, only the app's stand-in connection (e.g. Claude or Discord take the focus off their field when
     * the previous keyboard hides during the switch): text sent there goes nowhere.
     */
    private fun isStandIn(e: EditorInfo?) = e == null || e.inputType == EditorInfo.TYPE_NULL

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
        // the dictation goes on (Android keeps the active keyboard's microphone).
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
        handler.removeCallbacks(showWhenBound)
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
        if (isStandIn(currentInputEditorInfo)) {
            // Nothing is recorded until the user taps the field.
            log("keyboard: no field to write into, waiting for a tap on the field")
            partial = ""; level = 0f
            message = getString(R.string.kb_no_field)
            phase = Phase.Idle
            return
        }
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
        dictationPackage = currentPackage
        inField = ""; composing = ""
        // No microphone notification here: Android refuses a microphone foreground service to a keyboard
        // (it isn't "in front"), but keeps the active keyboard's microphone when the screen goes off.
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
        if (keepPartial && ownField()) currentInputConnection?.finishComposingText()
        inField = ""; composing = ""
        releaseMic()
    }

    private fun toClipboard(text: String) =
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("SiliconEar", text))

    /** The keyboard is in the field the dictation is for (its text may go there). */
    private fun ownField() = !background && currentEditor == dictationEditor

    /**
     * Back in the field after the screen was off: if the composing text from before is in front of the cursor,
     * the app committed it, so it counts as in the field; whatever is still composing is fixed as it is.
     */
    private fun reattach() {
        val ic = currentInputConnection ?: return
        ic.finishComposingText()
        if (composing.isNotEmpty()) {
            val b = ic.getTextBeforeCursor(composing.length, 0)?.toString()
            if (b == composing) inField += composing
            log("keyboard: back in the field, earlier text ${if (b == composing) "is there" else "is not there"}")
        }
        composing = ""
    }

    /** The part of the dictation's [prepared] text that isn't in the field yet. */
    private fun rest(prepared: String): String {
        if (inField.isEmpty()) return prepared
        if (prepared.startsWith(inField)) return prepared.substring(inField.length)
        // a correction changed the beginning: add what follows the common part
        return prepared.substring(prepared.commonPrefixWith(inField).length)
    }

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
            if (ownField()) {
                val r = rest(DictationText.prepare(before, text))
                if (currentInputConnection?.setComposingText(r, 1) == true) composing = r
            }
        }
        override fun onEndOfSpeech() { phase = Phase.Transcribing; level = 0f; endedAt = SystemClock.elapsedRealtime(); releaseMic() }
        override fun onResult(text: String) {
            recognition = null
            val prepared = DictationText.prepare(before, text)
            val add = rest(prepared)
            val ic = currentInputConnection
            val inserted = ownField() && ic?.commitText(add, 1) == true
            // Committed, but the field has nothing before the cursor: the app dropped its field meanwhile. (Only a
            // clear miss counts; apps may change the text, e.g. emoji or a length limit, so it isn't compared.)
            val dropped = inserted && add.isNotBlank() && ic?.getTextBeforeCursor(1, 0)?.isEmpty() == true
            partial = ""
            phase = Phase.Idle
            when {
                !inserted -> {
                    // The field is away (screen off, lock screen): the text waits for it (see onStartInputView).
                    pendingText = prepared
                    log("keyboard: the text waits for its field (${prepared.length} characters)")
                    return
                }
                dropped -> {
                    toClipboard(add)
                    message = getString(R.string.kb_not_inserted)
                    log("keyboard: the field didn't take the text, put on the clipboard (${add.length} characters)")
                }
                else -> log("keyboard: text inserted (${add.length} characters)")
            }
            inField = ""; composing = ""
            background = false
            if (!dropped && Prefs.imeReturn(this@VoiceImeService)) switchBack()
        }
        override fun onError(code: Int, message: String) {
            recognition = null
            releaseMic()
            if (ownField()) currentInputConnection?.finishComposingText()
            background = false
            inField = ""; composing = ""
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
        // Android may keep this service for the next switch to it, so that one counts as just switched too.
        if (switchToPreviousInputMethod()) justSwitched = true else log("keyboard: no previous keyboard")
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
                        // the text itself is in the field; the panel only says what is going on
                        Phase.Listening -> stringResource(R.string.kb_listening)
                        Phase.Transcribing -> stringResource(R.string.dlg_transcribing)
                        Phase.Idle -> message.ifEmpty { stringResource(R.string.kb_idle) }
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
