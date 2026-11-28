package app.siliconear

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
import app.siliconear.model.ModelRepo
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

private fun gb(bytes: Long) = if (bytes >= 1e9) "%.1f GB".format(bytes / 1e9) else "%d MB".format(bytes / 1_000_000)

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
    val catalog = remember(revision) { ModelStore.catalog(c) }
    val active = remember(revision, rev) { ModelStore.activeManifest(c) }
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        if (uri != null) Installer.install(c, ModelStore.TreeSource(c, uri))
    }

    Column(
        Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.padding(horizontal = 4.dp, vertical = 8.dp)) {
            Text("SiliconEar", style = MaterialTheme.typography.headlineSmall)
            Text(
                "${Build.MODEL} · ${ModelStore.soc()}",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Group(stringResource(R.string.sec_models), help = stringResource(R.string.models_import_hint)) {
            val all = installed + catalog.filter { k -> installed.none { it.id == k.id } }
            for (m in all) ModelRow(m, installed = installed.any { it.id == m.id }, active = m.id == active?.id) { rev++ }
            InstallProgress(install)
            DownloadProgress()
            var refreshMsg by remember { mutableStateOf<String?>(null) }
            refreshMsg?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = {
                    refreshMsg = null
                    Thread {
                        val msg = runCatching { ModelRepo.refresh(c) }.fold(
                            { c.getString(R.string.models_refresh_done, it) },
                            { c.getString(R.string.models_refresh_failed, it.message ?: it.javaClass.simpleName) },
                        )
                        refreshMsg = msg
                        Installer.revision.value++
                    }.start()
                }) { Text(stringResource(R.string.models_refresh)) }
                TextButton(onClick = { pickFolder.launch(null) }, enabled = install !is Installer.State.Running) {
                    Text(stringResource(R.string.action_install_folder))
                }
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

        Text(
            (active?.attribution?.let { "$it\n" } ?: "") + stringResource(R.string.about_app),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
        )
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
private fun ModelRow(m: ModelManifest, installed: Boolean, active: Boolean, changed: () -> Unit) {
    val c = LocalContext.current
    val runs = remember(m.id) { ModelStore.deviceSupports(m) }
    var menu by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val where = stringResource(if (m.accelerator == "cpu") R.string.model_runs_cpu else R.string.model_runs_npu)
    val status = when {
        !runs -> stringResource(R.string.model_unsupported, m.soc.joinToString())
        active -> stringResource(R.string.model_active, gb(m.totalSize), m.languages.size)
        installed -> stringResource(R.string.model_installed, gb(m.totalSize))
        else -> stringResource(R.string.model_not_installed, gb(m.totalSize))
    }
    val dl by Downloads.state.collectAsState()
    var askMetered by remember { mutableStateOf(false) }
    var noSpace by remember { mutableStateOf<String?>(null) }
    val notify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    fun download() {
        val (need, free) = Downloads.space(c, m)
        if (free < need) { noSpace = c.getString(R.string.dl_no_space, gb(need), gb(free)); return }
        if (Build.VERSION.SDK_INT >= 33 && c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            notify.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        DownloadService.start(c, m.id)
    }
    SettingRow("${m.name} · $where", help = m.description, subtitle = noSpace ?: status) {
        if (!installed && runs && !(dl is Downloads.State.Running && (dl as Downloads.State.Running).id == m.id)) {
            val partial = remember(dl) { Downloads.downloaded(c, m) > 0 }
            TextButton(onClick = { if (Downloads.metered(c)) askMetered = true else download() }, enabled = !Downloads.busy) {
                Text(stringResource(if (partial) R.string.dl_resume else R.string.dl_download))
            }
        }
        if (installed) Box {
            IconButton(onClick = { menu = true }) {
                Icon(painterResource(R.drawable.ic_more), contentDescription = stringResource(R.string.more), modifier = Modifier.size(20.dp))
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                if (!active && runs) DropdownMenuItem(text = { Text(stringResource(R.string.action_use)) },
                    onClick = { menu = false; Prefs.setActiveModel(c, m.id); changed() })
                DropdownMenuItem(text = { Text(stringResource(R.string.model_delete)) },
                    enabled = !Installer.busy, onClick = { menu = false; confirmDelete = true })
            }
        }
    }
    if (askMetered) AlertDialog(
        onDismissRequest = { askMetered = false },
        title = { Text(stringResource(R.string.dl_metered_title)) },
        text = { Text(stringResource(R.string.dl_metered_text, m.name, gb(m.totalSize - Downloads.downloaded(c, m)))) },
        confirmButton = { TextButton(onClick = { askMetered = false; download() }) { Text(stringResource(R.string.dl_download)) } },
        dismissButton = { TextButton(onClick = { askMetered = false }) { Text(stringResource(R.string.action_cancel)) } },
    )
    if (confirmDelete) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text(m.name) },
        text = { Text(stringResource(R.string.model_delete_confirm, gb(m.totalSize))) },
        confirmButton = {
            TextButton(onClick = { ModelStore.remove(c, m.id); confirmDelete = false; Installer.revision.value++ }) {
                Text(stringResource(R.string.model_delete), color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(stringResource(R.string.action_no)) } },
    )
}

@Composable
private fun DownloadProgress() {
    val s by Downloads.state.collectAsState()
    when (val d = s) {
        is Downloads.State.Running -> Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(vertical = 4.dp)) {
            Text(
                stringResource(R.string.dl_title, d.name) + "  " +
                    if (d.verifying) stringResource(R.string.dl_verifying) else stringResource(R.string.dl_progress, gb(d.done), gb(d.total)),
                style = MaterialTheme.typography.bodySmall,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                LinearProgressIndicator(progress = { if (d.total > 0) d.done.toFloat() / d.total else 0f }, modifier = Modifier.weight(1f))
                TextButton(onClick = { Downloads.cancel() }) { Text(stringResource(R.string.action_cancel)) }
            }
        }
        is Downloads.State.Failed -> Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.dl_error, d.message), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error)
            TextButton(onClick = { Downloads.dismiss() }) { Text(stringResource(R.string.action_ok)) }
        }
        is Downloads.State.Done -> Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.dl_done, d.name), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary)
            TextButton(onClick = { Downloads.dismiss() }) { Text(stringResource(R.string.action_ok)) }
        }
        Downloads.State.Idle -> {}
    }
}

@Composable
private fun InstallProgress(s: Installer.State) {
    when (s) {
        is Installer.State.Running -> Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(vertical = 4.dp)) {
            Text(if (s.total > 0) "${s.label}: ${gb(s.done)} / ${gb(s.total)}" else s.label, style = MaterialTheme.typography.bodySmall)
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (s.total > 0) LinearProgressIndicator(progress = { s.done.toFloat() / s.total }, modifier = Modifier.weight(1f))
                else LinearProgressIndicator(Modifier.weight(1f))
                if (s.total > 0) TextButton(onClick = { Installer.cancel() }) { Text(stringResource(R.string.action_cancel)) }
            }
        }
        is Installer.State.Finished -> Row(verticalAlignment = Alignment.CenterVertically) {
            Text(s.message, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
                color = if (s.ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
            TextButton(onClick = { Installer.dismiss() }) { Text(stringResource(R.string.action_ok)) }
        }
        Installer.State.Idle -> {}
    }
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
        val pivotHelp = (m.translationPivot ?: m.translationInto.firstOrNull())?.let { stringResource(R.string.lang_pivot, Languages.name(it)) }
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
    var silence by remember { mutableStateOf(Prefs.silenceMs(c)) }
    val options = listOf(1_000L, 1_500L, 2_000L, 3_000L, 5_000L, 10_000L)
    fun label(ms: Long) = if (ms % 1000 == 0L) "${ms / 1000} s" else "%.1f s".format(ms / 1000f)
    SettingRow(stringResource(R.string.end_after_silence), help = stringResource(R.string.end_hint)) {
        Picker(label(silence), options.map(::label)) { i -> Prefs.setSilenceMs(c, options[i]); silence = options[i] }
    }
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
