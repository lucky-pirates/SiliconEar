package app.siliconear

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.siliconear.model.Downloads
import app.siliconear.model.Languages
import app.siliconear.model.ModelManifest
import app.siliconear.model.ModelStore

/** Size for display: GB from 1 GB, otherwise MB. */
fun gb(bytes: Long) = if (bytes >= 1e9) "%.1f GB".format(bytes / 1e9) else "%d MB".format(bytes / 1_000_000)

/** A small label (accelerator, size, languages). */
@Composable
private fun Tag(text: String, strong: Boolean = false, onClick: (() -> Unit)? = null) {
    val color = if (strong) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant
    val content = if (strong) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant
    val label: @Composable () -> Unit = {
        Text(text, style = MaterialTheme.typography.labelMedium, maxLines = 1, softWrap = false,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp))
    }
    if (onClick != null) Surface(onClick = onClick, shape = MaterialTheme.shapes.small, color = color, contentColor = MaterialTheme.colorScheme.primary) { label() }
    else Surface(shape = MaterialTheme.shapes.small, color = color, contentColor = content) { label() }
}

/** A thin always-visible scrollbar on the right edge of a [verticalScroll] area (put it before verticalScroll). */
private fun Modifier.scrollbar(state: ScrollState, color: Color): Modifier = drawWithContent {
    drawContent()
    if (state.maxValue <= 0 || state.maxValue == Int.MAX_VALUE) return@drawWithContent
    val viewport = size.height
    val width = 4.dp.toPx()
    val thumb = (viewport * viewport / (viewport + state.maxValue)).coerceAtLeast(32.dp.toPx())
    val top = (viewport - thumb) * state.value / state.maxValue
    drawRoundRect(color.copy(alpha = 0.25f), Offset(size.width - width, 0f), Size(width, viewport), CornerRadius(width / 2))
    drawRoundRect(color.copy(alpha = 0.8f), Offset(size.width - width, top), Size(width, thumb), CornerRadius(width / 2))
}

/** All languages of the model by name, plus whether it detects the language and what it translates. */
@Composable
private fun LanguagesDialog(m: ModelManifest, onDismiss: () -> Unit) {
    val names = remember(m.id) { m.languages.keys.map { Languages.name(it) }.sortedWith(java.text.Collator.getInstance()) }
    val notes = buildList {
        if (m.canDetectLanguage) add(stringResource(R.string.lang_list_detects))
        m.translationPivot?.let { add(stringResource(R.string.lang_list_pivot, Languages.nameInSentence(it))) }
        if (m.translationInto.isNotEmpty()) add(stringResource(R.string.lang_list_into, m.translationInto.joinToString { Languages.nameInSentence(it) }))
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.lang_list_title, names.size)) },
        text = {
            val scroll = rememberScrollState()
            // full width, so the right side of the list scrolls too; the bar shows where you are in the list
            Column(
                Modifier.fillMaxWidth().scrollbar(scroll, MaterialTheme.colorScheme.onSurfaceVariant).verticalScroll(scroll).padding(end = 14.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(m.name, style = MaterialTheme.typography.titleSmall)
                for (n in notes) Text(n, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(8.dp))
                for (n in names) Text(n, style = MaterialTheme.typography.bodyLarge)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_ok)) } },
    )
}

/** Where the model runs, its size and languages as labels, then the license with attribution. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ModelFacts(m: ModelManifest) {
    var languages by remember { mutableStateOf(false) }
    // tags wrap to the next line on narrow screens
    // short one-line tags of equal height, centred in each row; they wrap to the next row on narrow screens
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Tag(stringResource(if (m.accelerator == "cpu") R.string.model_runs_cpu else R.string.model_runs_npu))
        Tag(gb(m.totalSize))
        // tap: the full list of languages
        Tag(stringResource(R.string.model_languages, m.languages.size) + "  ›", onClick = { languages = true })
        if (m.languageMode == ModelManifest.LanguageMode.AUTO) Tag(stringResource(R.string.model_detects_language))
    }
    if (languages) LanguagesDialog(m) { languages = false }
    Text(licenseLine(m), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** "License CC-BY-4.0 · original model nvidia/canary-1b-v2" (the original's id from the attribution). */
@Composable
private fun licenseLine(m: ModelManifest): String {
    val original = Regex("""\(([^()\s]+/[^()\s]+)\)""").find(m.attribution)?.groupValues?.get(1)
    return if (original != null) stringResource(R.string.model_license_from, m.license, original)
    else stringResource(R.string.model_license, m.license.ifEmpty { m.attribution })
}

/**
 * An installed model as a card of its own. The active model is clearly highlighted (filled card,
 * border, "Active" badge); others have a Use button. Description and Delete are in the ⋮ menu.
 */
@Composable
fun InstalledModelCard(m: ModelManifest, active: Boolean, changed: () -> Unit) {
    val c = LocalContext.current
    val runs = remember(m.id) { ModelStore.deviceSupports(m) }
    var menu by remember { mutableStateOf(false) }
    var details by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = if (active) CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
            else CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHighest),
        border = if (active) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
    ) {
        Column(Modifier.padding(start = 14.dp, top = 10.dp, bottom = 12.dp, end = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(m.name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                if (active) Tag(stringResource(R.string.models_active_badge), strong = true)
                Box {
                    IconButton(onClick = { menu = true }) {
                        Icon(painterResource(R.drawable.ic_more), contentDescription = stringResource(R.string.more), modifier = Modifier.size(20.dp))
                    }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(text = { Text(stringResource(R.string.model_details)) }, onClick = { menu = false; details = true })
                        DropdownMenuItem(text = { Text(stringResource(R.string.model_delete)) },
                            enabled = !Installer.busy, onClick = { menu = false; confirmDelete = true })
                    }
                }
            }
            Column(Modifier.padding(end = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                ModelFacts(m)
                if (!runs) Text(stringResource(R.string.model_unsupported, m.soc.joinToString()),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                else if (!active) OutlinedButton(onClick = { Prefs.setActiveModel(c, m.id); changed() }) {
                    Text(stringResource(R.string.action_use))
                }
            }
        }
    }
    if (details) AlertDialog(
        onDismissRequest = { details = false },
        title = { Text(m.name) },
        text = { Text(m.description + "\n\n" + licenseLine(m) + "\n" + m.attribution + "\n\n" + m.version) },
        confirmButton = { TextButton(onClick = { details = false }) { Text(stringResource(R.string.action_ok)) } },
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

/** A model from the repository that isn't installed: description, facts, license and Download. */
@Composable
fun AvailableModelCard(m: ModelManifest) {
    val c = LocalContext.current
    val runs = remember(m.id) { ModelStore.deviceSupports(m) }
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
    val downloading = (dl as? Downloads.State.Running)?.id == m.id
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHighest)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(m.name, style = MaterialTheme.typography.titleMedium)
            if (m.description.isNotEmpty()) Text(m.description, style = MaterialTheme.typography.bodyMedium)
            ModelFacts(m)
            noSpace?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            when {
                !runs -> Text(stringResource(R.string.model_unsupported, m.soc.joinToString()),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                downloading -> DownloadProgress()
                else -> {
                    val partial = remember(dl) { Downloads.downloaded(c, m) > 0 }
                    Button(onClick = { if (Downloads.metered(c)) askMetered = true else download() }, enabled = !Downloads.busy) {
                        Text(stringResource(if (partial) R.string.dl_resume else R.string.dl_download) + " · " + gb(m.totalSize - Downloads.downloaded(c, m)))
                    }
                }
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
}

/** Progress of the running download (or its result), with Cancel. */
@Composable
fun DownloadProgress() {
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

/** Progress of a model import (or its result). */
@Composable
fun InstallProgress(s: Installer.State) {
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
