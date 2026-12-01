package app.siliconear

import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.delay
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.siliconear.model.ModelRepo
import app.siliconear.model.ModelStore

/**
 * Adding a model: models from the one repository (Hugging Face) that aren't installed yet, with
 * download, and importing any model of one's own from a folder, with the requirements it must meet.
 */
class ModelsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(Modifier.fillMaxSize()) { Screen() }
            }
        }
    }

    @Composable
    private fun Screen() {
        val c = LocalContext.current
        val revision by Installer.revision.collectAsState()
        val install by Installer.state.collectAsState()
        val installed = remember(revision) { ModelStore.installed(c).map { it.id }.toSet() }
        val available = remember(revision) { ModelStore.catalog(c).filter { it.id !in installed } }
        var refreshMsg by remember { mutableStateOf<String?>(null) }
        var refreshing by remember { mutableStateOf(false) }
        var requirements by remember { mutableStateOf(false) }
        // The expanded requirements are below the fold: scroll them into view so the tap visibly does something.
        val requirementsView = remember { BringIntoViewRequester() }
        LaunchedEffect(requirements) { if (requirements) { delay(50); requirementsView.bringIntoView() } }
        val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
            if (uri != null) Installer.install(c, ModelStore.TreeSource(c, uri))
        }
        fun refresh() {
            refreshing = true
            Thread {
                refreshMsg = runCatching { ModelRepo.refresh(c) }.fold(
                    { c.getString(R.string.models_refresh_done, it) },
                    { c.getString(R.string.models_refresh_failed, it.message ?: it.javaClass.simpleName) },
                )
                refreshing = false
                Installer.revision.value++
            }.start()
        }
        // The offer follows the repository: fetch the index each time the screen opens (once per screen).
        LaunchedEffect(Unit) { refresh() }

        Column(
            Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.models_add_title), style = MaterialTheme.typography.headlineSmall)

            // where the offered models come from
            Text(stringResource(R.string.models_available), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            Text(stringResource(R.string.models_repo_info, ModelRepo.BASE.substringBefore("/resolve/").removePrefix("https://")),
                style = MaterialTheme.typography.bodyMedium)
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                refreshMsg?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f)) }
                    ?: androidx.compose.foundation.layout.Spacer(Modifier.weight(1f))
                TextButton(onClick = { refresh() }, enabled = !refreshing) { Text(stringResource(R.string.models_refresh)) }
            }
            if (available.isEmpty()) Text(stringResource(R.string.models_none_available), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            for (m in available) AvailableModelCard(m)

            // own model
            Text(stringResource(R.string.models_own), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(top = 12.dp))
            Text(stringResource(R.string.models_import_hint), style = MaterialTheme.typography.bodyMedium)
            InstallProgress(install)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { pickFolder.launch(null) }, enabled = install !is Installer.State.Running) {
                    Text(stringResource(R.string.action_install_folder))
                }
                TextButton(onClick = { requirements = !requirements }) {
                    Text(stringResource(R.string.models_requirements_title) + if (requirements) "  ▴" else "  ▾")
                }
            }
            if (requirements) Card(Modifier.fillMaxWidth().bringIntoViewRequester(requirementsView)) {
                Column(Modifier.padding(14.dp)) {
                    Text(stringResource(R.string.models_requirements), style = MaterialTheme.typography.bodyMedium)
                    // link to the export scripts and the manifest format in the app's repository
                    TextButton(onClick = {
                        runCatching {
                            c.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW,
                                Uri.parse("https://github.com/lucky-pirates/SiliconEar/tree/main/tools/models")))
                        }
                    }) { Text("github.com/lucky-pirates/SiliconEar › tools/models") }
                }
            }
        }
    }
}
