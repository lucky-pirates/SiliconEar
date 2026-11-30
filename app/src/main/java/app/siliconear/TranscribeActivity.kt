package app.siliconear

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.provider.OpenableColumns
import android.speech.SpeechRecognizer
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.siliconear.model.Languages
import app.siliconear.model.ModelStore
import app.siliconear.model.SpeechModel
import app.siliconear.speech.FileAudio
import app.siliconear.speech.Recognition
import app.siliconear.ui.LanguageChips

/**
 * Transcription of an audio file: a voice message or recording shared to SiliconEar (ACTION_SEND),
 * opened with SiliconEar (ACTION_VIEW) or picked in the app. The text grows during transcription and
 * can then be copied or shared. Language and translation are chosen just for this file.
 */
class TranscribeActivity : ComponentActivity() {

    private enum class Phase { Running, Done, Failed }

    private var phase by mutableStateOf(Phase.Running)
    private var text by mutableStateOf("")
    private var error by mutableStateOf(0)
    private var progress by mutableFloatStateOf(0f)
    private var tookMs by mutableLongStateOf(0L)
    private var source by mutableStateOf("")
    private var target by mutableStateOf("")
    private var languagesOpen by mutableStateOf(false)
    /** Model for this file: from the extra [app.siliconear.speech.Extras.MODEL], otherwise the active one. */
    private var modelId by mutableStateOf<String?>(null)

    private var uri: Uri? = null
    private var name by mutableStateOf("")
    private var durationMs by mutableLongStateOf(0L)
    private var recognition: Recognition? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        readIntent(intent)
        pickModel(intent.getStringExtra(app.siliconear.speech.Extras.MODEL))
        setContent { MaterialTheme(colorScheme = darkColorScheme()) { Surface(Modifier.fillMaxSize()) { Screen() } } }
        start()
    }

    /** Another file into the already open screen: transcribe the new one. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        readIntent(intent)
        start()
    }

    private fun readIntent(i: Intent) {
        uri = when (i.action) {
            Intent.ACTION_SEND -> i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            Intent.ACTION_VIEW, null -> i.data // null = started from SiliconEar's own file picker
            else -> null
        }?.takeIf { it.scheme == "content" } // only shared content, not file:// or http(s):// under SiliconEar's identity
        name = uri?.let { displayName(it) }.orEmpty()
        durationMs = 0L
    }

    private fun displayName(u: Uri): String = runCatching {
        contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull() ?: u.lastPathSegment.orEmpty()

    private fun fail(res: Int) {
        error = res
        phase = Phase.Failed
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun manifest() = ModelStore.activeManifest(this, modelId) ?: ModelStore.activeManifest(this)

    /** Another model: language and translation from the settings, adapted to what the model can do. */
    private fun pickModel(id: String?) {
        modelId = id?.takeIf { ModelStore.activeManifest(this, it) != null }
        manifest()?.let { m -> Prefs.request(this, m).let { source = it.source; target = it.target } }
    }

    private fun start() {
        recognition?.cancel()
        text = ""; progress = 0f; error = 0; phase = Phase.Running
        val u = uri ?: return fail(R.string.file_err_no_file)
        val model = ModelStore.active(this, manifest()?.id) ?: return fail(R.string.err_no_model)
        val input = FileAudio(this, u) { p -> runOnUiThread { progress = p } }
        when (input.probe()) {
            FileAudio.Problem.NoAudio -> return fail(R.string.file_err_no_audio)
            FileAudio.Problem.Unreadable -> return fail(R.string.file_err_unreadable)
            null -> {}
        }
        durationMs = input.durationMs
        // Transcription can take minutes: the screen stays on while it runs.
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val t0 = SystemClock.elapsedRealtime()
        val r = Recognition(
            model, SpeechModel.Request(source, target, Prefs.punctuation(this)), input,
            Recognition.Options(partialResults = true, endpointing = false, fixer = Prefs.fixer(this)),
            object : Recognition.Listener {
                override fun onReady() {}
                override fun onBeginningOfSpeech() {}
                override fun onRms(rmsDb: Float) {}
                override fun onEndOfSpeech() {}
                override fun onPartial(text: String) { this@TranscribeActivity.text = text }
                override fun onResult(text: String) {
                    this@TranscribeActivity.text = text
                    tookMs = SystemClock.elapsedRealtime() - t0
                    progress = 1f
                    phase = Phase.Done
                    recognition = null
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
                override fun onError(code: Int, message: String) {
                    recognition = null
                    android.util.Log.i("SiliconEar", "file: error $code ($message)")
                    fail(if (code == SpeechRecognizer.ERROR_NO_MATCH) R.string.file_err_no_speech else R.string.file_err_failed)
                }
            },
        )
        recognition = r
        r.start()
    }

    override fun onDestroy() {
        recognition?.cancel()
        super.onDestroy()
    }

    private fun copy() {
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(name, text))
    }

    private fun share() {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
        startActivity(Intent.createChooser(send, null))
    }

    private fun duration(ms: Long): String {
        val s = (ms + 500) / 1000
        return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
    }

    @Composable
    private fun Screen() {
        Column(
            Modifier.safeDrawingPadding().padding(20.dp).fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.file_title), style = MaterialTheme.typography.headlineSmall)
            Text(
                name.ifEmpty { "—" } + if (durationMs > 0) "  ·  ${duration(durationMs)}" else "",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val usable = ModelStore.installed(this@TranscribeActivity).filter { ModelStore.deviceSupports(it) }
            manifest()?.let { m ->
                if (usable.size > 1) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (u in usable) FilterChip(
                        selected = u.id == m.id,
                        onClick = { if (u.id != m.id) { pickModel(u.id); start() } },
                        label = { Text(u.name) },
                    )
                }
                // language choice only if there is something to choose (Parakeet always detects, no translation)
                if (source.isNotEmpty() && (m.sourceChoices().size > 1 || m.targets(source).size > 1)) {
                    val label = Languages.name(source) + if (target != source) " → ${Languages.name(target)}" else ""
                    TextButton(onClick = { languagesOpen = !languagesOpen }) { Text(label + if (languagesOpen) "  ▴" else "  ▾") }
                    if (languagesOpen) LanguageChips(m, source, target) { s, t ->
                        if (s == source) languagesOpen = false
                        source = s; target = t
                        start()
                    }
                }
            }
            when (phase) {
                Phase.Running -> {
                    LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                    Text(stringResource(R.string.file_running), style = MaterialTheme.typography.bodySmall)
                }
                Phase.Done -> Text(
                    stringResource(R.string.file_done, duration(tookMs)),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary,
                )
                Phase.Failed -> Text(stringResource(error), color = MaterialTheme.colorScheme.error)
            }
            Card(Modifier.fillMaxWidth().weight(1f)) {
                SelectionContainer {
                    Text(
                        text.ifEmpty { if (phase == Phase.Running) stringResource(R.string.file_waiting) else "" },
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.padding(16.dp).verticalScroll(rememberScrollState()),
                    )
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (phase == Phase.Running) OutlinedButton(onClick = { recognition?.cancel(); recognition = null; finish() }) {
                    Text(stringResource(R.string.action_cancel))
                } else OutlinedButton(onClick = { finish() }) { Text(stringResource(R.string.action_close)) }
                if (phase == Phase.Failed) Button(onClick = { start() }) { Text(stringResource(R.string.action_retry)) }
                if (text.isNotEmpty() && phase != Phase.Running) {
                    Button(onClick = { copy() }) { Text(stringResource(R.string.action_copy)) }
                    Button(onClick = { share() }) { Text(stringResource(R.string.action_share)) }
                }
            }
        }
    }
}
