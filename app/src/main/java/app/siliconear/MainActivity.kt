package app.siliconear

import kotlin.math.roundToInt
import androidx.compose.material3.Slider
import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.speech.RecognizerIntent
import android.view.inputmethod.InputMethodManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.siliconear.model.Languages
import app.siliconear.model.ModelManifest
import app.siliconear.model.Downloads
import app.siliconear.model.ModelStore
import app.siliconear.speech.Microphones

/** Settings: phone, models, language, input, keyboard, tools. Longer explanations are behind ⓘ. */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(Modifier.fillMaxSize()) { Settings() }
            }
        }
    }
}

/** Opens a web page in the browser. */
private fun openUrl(c: android.content.Context, url: String) {
    runCatching { c.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

/** Calls [onResume] when returning to the app (e.g. from the system settings). */
@Composable
private fun OnResume(onResume: () -> Unit) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) onResume() }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs) }
    }
}

@Composable
private fun Settings() {
    val c = LocalContext.current
    val revision by Installer.revision.collectAsState()
    val install by Installer.state.collectAsState()
    var rev by remember { mutableStateOf(0) }
    OnResume { rev++ }
    val installed = remember(revision) { ModelStore.installed(c) }
    val active = remember(revision, rev) { ModelStore.activeManifest(c) }

    Column(
        Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.padding(horizontal = 4.dp, vertical = 8.dp)) {
            val version = remember { runCatching { c.packageManager.getPackageInfo(c.packageName, 0).versionName }.getOrNull().orEmpty() }
            // app name with the version in small type right after it
            Row {
                Text("SiliconEar", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.alignByBaseline())
                if (version.isNotEmpty()) Text(
                    " $version", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.alignByBaseline(),
                )
            }
            Text(
                "${Build.MODEL} · ${ModelStore.soc()}",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Group(stringResource(R.string.sec_models)) {
            if (installed.isEmpty()) Text(stringResource(R.string.models_installed_none), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                for (m in installed) InstalledModelCard(m, active = m.id == active?.id) { rev++ }
            }
            InstallProgress(install)
            DownloadProgress()
            Row(Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 10.dp), horizontalArrangement = Arrangement.End) {
                Button(onClick = { c.startActivity(Intent(c, ModelsActivity::class.java)) }) { Text(stringResource(R.string.models_add)) }
            }
            HorizontalDivider()
            val keep = remember(rev) { Prefs.keepLoadedMinutes(c) }
            val options = listOf(
                0 to stringResource(R.string.mem_release), 5 to stringResource(R.string.mem_min, 5),
                15 to stringResource(R.string.mem_min, 15), 60 to stringResource(R.string.mem_hour), -1 to stringResource(R.string.mem_always),
            )
            SettingRow(stringResource(R.string.mem_label), help = stringResource(R.string.mem_help)) {
                Picker(options.firstOrNull { it.first == keep }?.second ?: stringResource(R.string.mem_min, keep), options.map { it.second }) { i ->
                    Prefs.setKeepLoadedMinutes(c, options[i].first); rev++
                }
            }
        }

        if (active != null) Group(stringResource(R.string.sec_language), help = stringResource(R.string.lang_hint)) {
            LanguageRows(active, rev) { rev++ }
        }

        Group(stringResource(R.string.sec_input)) { InputRows() }

        Group(stringResource(R.string.sec_keyboard), help = stringResource(R.string.kb_hint)) { KeyboardRows(rev) }

        Group(stringResource(R.string.fix_section)) { FixRows(rev) }

        if (active != null) Group(stringResource(R.string.sec_tools)) { ToolRows() }

        Group(stringResource(R.string.sec_troubleshoot), help = stringResource(R.string.log_help)) { LogRows() }

        // footer: one line about the app, links to the source code and the author
        Column(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(stringResource(R.string.about_app), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.Center) {
                TextButton(onClick = { openUrl(c, "https://www.lucky-pirates.com") }) { Text("lucky-pirates.com") }
                TextButton(onClick = { openUrl(c, "https://github.com/lucky-pirates/SiliconEar") }) { Text("GitHub") }
            }
        }
    }
}

/** A settings group: a title (with ⓘ if it has an explanation) and rows. */
@Composable
private fun Group(title: String, help: String? = null, content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.heightIn(min = 40.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f))
                if (help != null) HelpIcon(title, help)
            }
            content()
        }
    }
}

/** A settings row: label on the left (with ⓘ), control on the right. */
@Composable
private fun SettingRow(label: String, help: String? = null, subtitle: String? = null, trailing: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f, fill = false))
                if (help != null) HelpIcon(label, help)
            }
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        trailing()
    }
}

@Composable
private fun HelpIcon(title: String, text: String) {
    var open by remember { mutableStateOf(false) }
    IconButton(onClick = { open = true }, modifier = Modifier.size(36.dp)) {
        Icon(painterResource(R.drawable.ic_info), contentDescription = stringResource(R.string.help),
            tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
    }
    if (open) AlertDialog(
        onDismissRequest = { open = false },
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = { TextButton(onClick = { open = false }) { Text(stringResource(R.string.action_ok)) } },
    )
}

@Composable
private fun LanguageRows(m: ModelManifest, rev: Int, changed: () -> Unit) {
    val c = LocalContext.current
    val req = remember(rev, m.id) { Prefs.request(c, m) }
    val sources = remember(m.id) { m.sourceChoices() }
    val targets = m.targets(req.source)
    if (sources.size > 1) SettingRow(stringResource(R.string.lang_source)) {
        Picker(Languages.name(req.source), sources.map { Languages.name(it) }) { i ->
            Prefs.setSourceLanguage(c, sources[i])
            if (!m.supports(sources[i], Prefs.targetLanguage(c) ?: sources[i])) Prefs.setTargetLanguage(c, null)
            changed()
        }
    }
    if (targets.size > 1) {
        val pivotHelp = (m.translationPivot ?: m.translationInto.firstOrNull())?.let { stringResource(R.string.lang_pivot, Languages.nameInSentence(it)) }
        SettingRow(stringResource(R.string.lang_output), help = pivotHelp) {
            val labels = targets.map {
                if (it == req.source) stringResource(R.string.lang_no_translation) else Languages.name(it)
            }
            Picker(labels[targets.indexOf(req.target).coerceAtLeast(0)], labels) { i ->
                Prefs.setTargetLanguage(c, targets[i].takeIf { it != req.source }); changed()
            }
        }
    }
    SettingRow(stringResource(R.string.lang_punctuation)) {
        Switch(checked = req.punctuation, onCheckedChange = { Prefs.setPunctuation(c, it); changed() })
    }
}

@Composable
private fun InputRows() {
    val c = LocalContext.current
    var granted by remember { mutableStateOf(c.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    var devices by remember { mutableStateOf(0) }
    // The microphone list refreshes when a device is connected or disconnected.
    DisposableEffect(Unit) {
        val am = c.getSystemService(AudioManager::class.java)
        val cb = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) { devices++ }
            override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) { devices++ }
        }
        am.registerAudioDeviceCallback(cb, null)
        onDispose { am.unregisterAudioDeviceCallback(cb) }
    }
    if (!granted) SettingRow(stringResource(R.string.mic_permission_missing), help = stringResource(R.string.mic_needs_permission)) {
        TextButton(onClick = { ask.launch(Manifest.permission.RECORD_AUDIO) }) { Text(stringResource(R.string.mic_allow)) }
    }
    val mics = remember(devices) { Microphones.list(c) }
    var selected by remember { mutableStateOf(Prefs.microphone(c)) }
    val keys = listOf(Microphones.AUTO) + mics.map { it.key }
    val labels = listOf(stringResource(R.string.mic_auto)) + mics.map { it.label }
    val current = keys.indexOf(selected).takeIf { it >= 0 }?.let { labels[it] } ?: stringResource(R.string.mic_auto_missing)
    SettingRow(stringResource(R.string.sec_microphone), help = stringResource(R.string.mic_hint)) {
        Picker(current, labels) { i -> Prefs.setMicrophone(c, keys[i]); selected = keys[i] }
    }
    // A slider over these steps: finer where a difference is felt (short pauses), coarser up to 30 s.
    val options = remember {
        (1..10).map { it * 500L } + (6..10).map { it * 1_000L } + listOf(12_000L, 15_000L, 20_000L, 25_000L, 30_000L)
    }
    var silence by remember { mutableStateOf(Prefs.silenceMs(c)) }
    fun label(ms: Long) = if (ms % 1000 == 0L) "${ms / 1000} s" else "%.1f s".format(ms / 1000f)
    val index = options.indexOfFirst { it >= silence }.let { if (it < 0) options.lastIndex else it }
    SettingRow(stringResource(R.string.end_after_silence), help = stringResource(R.string.end_hint)) {
        Text(label(options[index]), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(end = 12.dp))
    }
    Slider(
        value = index.toFloat(),
        onValueChange = { v -> silence = options[v.roundToInt().coerceIn(0, options.lastIndex)] },
        onValueChangeFinished = { Prefs.setSilenceMs(c, silence) },
        valueRange = 0f..options.lastIndex.toFloat(),
        steps = options.size - 2,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun KeyboardRows(rev: Int) {
    val c = LocalContext.current
    val imm = c.getSystemService(InputMethodManager::class.java)
    val enabled = remember(rev) { imm.enabledInputMethodList.any { it.packageName == c.packageName } }
    SettingRow(stringResource(R.string.kb_status), subtitle = stringResource(if (enabled) R.string.kb_on else R.string.kb_off)) {
        if (!enabled) TextButton(onClick = { c.startActivity(Intent(android.provider.Settings.ACTION_INPUT_METHOD_SETTINGS)) }) {
            Text(stringResource(R.string.kb_enable))
        } else TextButton(onClick = { imm.showInputMethodPicker() }) { Text(stringResource(R.string.kb_switch)) }
    }
    var returnAfter by remember { mutableStateOf(Prefs.imeReturn(c)) }
    SettingRow(stringResource(R.string.kb_return)) {
        Switch(checked = returnAfter, onCheckedChange = { Prefs.setImeReturn(c, it); returnAfter = it })
    }
}

@Composable
private fun FixRows(rev: Int) {
    val c = LocalContext.current
    val corrections = remember(rev) { Prefs.corrections(c).size }
    val words = remember(rev) { Prefs.dictionary(c).size }
    SettingRow(stringResource(R.string.fix_corrections), help = stringResource(R.string.fix_corrections_help),
        subtitle = stringResource(R.string.fix_count, corrections)) {
        TextButton(onClick = { c.startActivity(FixesActivity.intent(c, FixesActivity.CORRECTIONS)) }) { Text(stringResource(R.string.action_edit)) }
    }
    SettingRow(stringResource(R.string.fix_dictionary), help = stringResource(R.string.fix_dictionary_help),
        subtitle = stringResource(R.string.fix_count, words)) {
        TextButton(onClick = { c.startActivity(FixesActivity.intent(c, FixesActivity.DICTIONARY)) }) { Text(stringResource(R.string.action_edit)) }
    }
}

@Composable
private fun ToolRows() {
    val c = LocalContext.current
    var last by remember { mutableStateOf<String?>(null) }
    // Tests the whole path like another app would: the dictation dialog through the service, the result is shown here.
    val dictate = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        if (r.resultCode == Activity.RESULT_OK) last = r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
    }
    val pickAudio = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) c.startActivity(Intent(c, TranscribeActivity::class.java).setData(uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
    }
    SettingRow(stringResource(R.string.action_try), subtitle = last?.let { stringResource(R.string.try_result, it) }) {
        TextButton(onClick = {
            dictate.launch(Intent(c, RecognizeActivity::class.java).setAction(RecognizerIntent.ACTION_RECOGNIZE_SPEECH))
        }) { Text(stringResource(R.string.action_speak)) }
    }
    SettingRow(stringResource(R.string.action_transcribe_file), help = stringResource(R.string.file_hint)) {
        TextButton(onClick = { pickAudio.launch(arrayOf("audio/*", "video/*", "application/ogg")) }) { Text(stringResource(R.string.file_pick)) }
    }
}

@Composable
private fun LogRows() {
    val c = LocalContext.current
    var rev by remember { mutableStateOf(0) }
    val until = remember(rev) { AppLog.until() }
    val on = remember(rev) { AppLog.enabled() }
    val hasLog = remember(rev) { AppLog.hasLog(c) }
    val options = listOf(
        0L to stringResource(R.string.log_off), 3_600_000L to stringResource(R.string.log_hour),
        86_400_000L to stringResource(R.string.log_day), AppLog.FOREVER to stringResource(R.string.log_forever),
    )
    val current = when {
        !on -> options[0].second
        until == AppLog.FOREVER -> options[3].second
        else -> stringResource(R.string.log_on_until,
            java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(until)))
    }
    SettingRow(stringResource(R.string.log_label)) {
        Picker(current, options.map { it.second }) { i ->
            val span = options[i].first
            AppLog.setUntil(c, when (span) { 0L -> 0L; AppLog.FOREVER -> AppLog.FOREVER; else -> System.currentTimeMillis() + span })
            rev++
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        if (!hasLog) Text(stringResource(R.string.log_empty), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.align(Alignment.CenterVertically))
        TextButton(enabled = hasLog, onClick = { AppLog.clear(c); rev++ }) { Text(stringResource(R.string.log_clear)) }
        TextButton(enabled = hasLog, onClick = {
            AppLog.shareIntent(c)?.let { c.startActivity(Intent.createChooser(it, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }) { Text(stringResource(R.string.log_share)) }
    }
}

/** Compact picker: the current value with ▾, a list on tap. */
@Composable
private fun Picker(current: String, options: List<String>, onPick: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { open = true }) {
            Text(current, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 160.dp))
            Spacer(Modifier.width(4.dp))
            Text("▾")
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEachIndexed { i, o -> DropdownMenuItem(text = { Text(o) }, onClick = { open = false; onPick(i) }) }
        }
    }
}
