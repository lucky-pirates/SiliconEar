package app.siliconear.ime

import app.siliconear.R
import androidx.compose.ui.res.stringResource
import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.inputmethodservice.InputMethodService
import android.os.SystemClock
import android.util.Log
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalView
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
import app.siliconear.ui.rememberSilenceCountdown
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Hlasová klávesnica: namiesto klávesov panel s mikrofónom. Po otvorení hneď počúva, priebežný
 * prepis ukazuje v poli ako rozpísaný (podčiarknutý) text a po dohovorení ho vloží. Potom sa
 * podľa nastavenia vráti na predošlú klávesnicu.
 *
 * Dostane sa k nej prepínačom klávesníc, alebo tlačidlom mikrofónu v klávesniciach, ktoré
 * prepínajú na hlasovú klávesnicu (subtyp „voice“, napr. klávesnice odvodené od AOSP).
 *
 * Prepis beží priamo v procese (model, mikrofón, [Recognition]), nie cez RecognitionService:
 * nahráva samotná klávesnica, ktorá je počas písania na obrazovke.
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
    private var languagesOpen by mutableStateOf(false)
    /** Mení sa pri zmene jazyka (panel si načíta nastavenia znova). */
    private var prefsRev by mutableStateOf(0)

    private var recognition: Recognition? = null
    private var bluetooth = false
    /** Text pred kurzorom na začiatku diktovania (medzery a veľké písmená, pozri [DictationText]). */
    private var before: CharSequence? = null

    private fun log(m: String) = Log.i("SiliconEar", m)

    override fun onCreate() {
        super.onCreate()
        savedState.performRestore(null)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
    }

    override fun onCreateInputView(): View {
        // Compose v okne klávesnice potrebuje vlastníka životného cyklu na koreňovom view okna.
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
        if (!restarting || recognition == null) start()
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        // Klávesnica zmizla: mikrofón nesmie bežať ďalej. Rozpísaný text ostane v poli.
        cancel(keepPartial = true)
        phase = Phase.Idle
        move(Lifecycle.Event.ON_PAUSE)
        super.onFinishInputView(finishingInput)
    }

    override fun onDestroy() {
        cancel(keepPartial = true)
        // super.onDestroy() ešte zavolá onFinishInputView, preto DESTROYED až potom.
        super.onDestroy()
        move(Lifecycle.Event.ON_DESTROY)
    }

    /** Prechod životného cyklu pre Compose; po zničení sa už nič nemení. */
    private fun move(event: Lifecycle.Event) {
        if (lifecycleRegistry.currentState != Lifecycle.State.DESTROYED) lifecycleRegistry.handleLifecycleEvent(event)
    }

    // ---- diktovanie ----

    private fun request(model: SpeechModel): SpeechModel.Request {
        return Prefs.request(this, model.manifest)
    }

    private fun start() {
        cancel(keepPartial = true)
        partial = ""; message = ""; level = 0f; heard = false
        val model = ModelStore.active(this)
        if (model == null) { fail(getString(R.string.err_no_model)); return }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            fail(getString(R.string.err_no_mic_permission_app)); return
        }
        before = currentInputConnection?.getTextBeforeCursor(64, 0)
        phase = Phase.Starting
        val request = request(model)
        val choice = Microphones.choose(this)
        bluetooth = choice.bluetooth
        val token = Any()
        startToken = token
        Microphones.prepare(this, choice, ::log) { ready ->
            if (startToken !== token) return@prepare // medzitým zrušené
            val r = Recognition(
                model, request, AudioInput.Mic(this, ready),
                Recognition.Options(partialResults = true, silenceMs = Prefs.silenceMs(this), fixer = Prefs.fixer(this)),
                events,
            )
            recognition = r
            log("klávesnica: diktovanie ${request.source}→${request.target}")
            r.start()
        }
    }

    private var startToken: Any? = null

    private fun cancel(keepPartial: Boolean) {
        startToken = null
        recognition?.cancel()
        recognition = null
        if (keepPartial) currentInputConnection?.finishComposingText()
        releaseMic()
    }

    private fun releaseMic() {
        if (bluetooth) { Microphones.release(this); bluetooth = false }
    }

    private fun fail(why: String) {
        message = why
        phase = Phase.Failed
        level = 0f
    }

    private val events = object : Recognition.Listener {
        override fun onReady() { phase = Phase.Listening }
        override fun onBeginningOfSpeech() { heard = true; lastSpeechAt = SystemClock.elapsedRealtime() }
        override fun onRms(rmsDb: Float) {
            level = ((rmsDb + 2) / 12).coerceIn(0f, 1f)
            if (rmsDb > Recognition.SPEECH_RMS_DB) lastSpeechAt = SystemClock.elapsedRealtime()
        }
        override fun onPartial(text: String) {
            partial = text
            currentInputConnection?.setComposingText(DictationText.prepare(before, text), 1)
        }
        override fun onEndOfSpeech() { phase = Phase.Transcribing; level = 0f; releaseMic() }
        override fun onResult(text: String) {
            recognition = null
            currentInputConnection?.commitText(DictationText.prepare(before, text), 1)
            partial = ""
            phase = Phase.Idle
            if (Prefs.imeReturn(this@VoiceImeService)) switchBack()
        }
        override fun onError(code: Int, message: String) {
            recognition = null
            releaseMic()
            currentInputConnection?.finishComposingText()
            log("klávesnica: chyba $code ($message)")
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

    /** Späť na predošlú klávesnicu (ak nejaká je). */
    private fun switchBack() {
        if (!switchToPreviousInputMethod()) log("klávesnica: predošlá klávesnica nie je")
    }

    private fun backspace() {
        val ic = currentInputConnection ?: return
        ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL))
        ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DEL))
    }

    // ---- panel ----

    /**
     * Mazanie: ťuknutie zmaže jeden znak, držanie maže ďalej (po 0,4 s opakovane, po chvíli rýchlejšie),
     * kým sa tlačidlo nepustí.
     */
    @Composable
    private fun BackspaceKey() {
        val scope = rememberCoroutineScope()
        val view = LocalView.current
        Box(
            Modifier.size(56.dp).clip(CircleShape).pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown()
                    view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    backspace()
                    val repeat = scope.launch {
                        delay(400)
                        var n = 0
                        while (isActive) {
                            backspace()
                            n++
                            delay(if (n < 15) 70 else 35)
                        }
                    }
                    waitForUpOrCancellation()
                    repeat.cancel()
                }
            },
            contentAlignment = Alignment.Center,
        ) {
            Text("⌫", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary)
        }
    }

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
                    TextButton(onClick = { cancel(keepPartial = true); phase = Phase.Idle; switchBack() }) { Text(stringResource(R.string.kb_keyboard)) }
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        MicButton(
                            active = listening, level = level,
                            countdown = rememberSilenceCountdown(listening, heard, lastSpeechAt, Prefs.silenceMs(this@VoiceImeService)),
                            onClick = {
                                when (phase) {
                                    Phase.Listening -> recognition?.stop()
                                    Phase.Idle, Phase.Failed -> start()
                                    else -> {}
                                }
                            },
                            size = 96.dp,
                        )
                    }
                    BackspaceKey()
                }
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

    /** Jazyk diktovania; ťuknutím sa rozbalí výber (mení predvolený jazyk v nastaveniach). */
    @Composable
    private fun LanguageBar() {
        val rev = prefsRev // čítanie stavu: po zmene jazyka sa panel prekreslí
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
            // po zmene jazyka reči ostane výber otvorený (ešte sa dá zvoliť preklad)
            if (s == source) languagesOpen = false
            prefsRev++
            start()
        }
    }
}
