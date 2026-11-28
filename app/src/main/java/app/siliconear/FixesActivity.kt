package app.siliconear

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

/** Editing corrections ("recognized → replace with") or the dictionary (words to keep in this form). */
class FixesActivity : ComponentActivity() {
    companion object {
        private const val EXTRA_MODE = "mode"
        const val CORRECTIONS = "corrections"
        const val DICTIONARY = "dictionary"

        fun intent(c: Context, mode: String) = Intent(c, FixesActivity::class.java).putExtra(EXTRA_MODE, mode)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val dictionary = intent.getStringExtra(EXTRA_MODE) == DICTIONARY
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(Modifier.fillMaxSize()) { if (dictionary) Dictionary() else Corrections() }
            }
        }
    }

    @Composable
    private fun Header(title: Int, help: Int) {
        Text(stringResource(title), style = MaterialTheme.typography.headlineSmall)
        Text(stringResource(help), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }

    @Composable
    private fun Corrections() {
        var items by remember { mutableStateOf(Prefs.corrections(this)) }
        var from by remember { mutableStateOf("") }
        var to by remember { mutableStateOf("") }
        fun save(list: List<Pair<String, String>>) { items = list; Prefs.setCorrections(this, list) }
        Column(Modifier.safeDrawingPadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Header(R.string.fix_corrections, R.string.fix_corrections_help)
            OutlinedTextField(from, { from = it }, label = { Text(stringResource(R.string.fix_from)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(to, { to = it }, label = { Text(stringResource(R.string.fix_to)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Button(onClick = {
                save(items.filter { !it.first.equals(from.trim(), ignoreCase = true) } + (from.trim() to to.trim()))
                from = ""; to = ""
            }, enabled = from.isNotBlank()) { Text(stringResource(R.string.action_add)) }
            Entries(items.map { "${it.first}  →  ${it.second}" }) { i -> save(items.filterIndexed { k, _ -> k != i }) }
        }
    }

    @Composable
    private fun Dictionary() {
        var items by remember { mutableStateOf(Prefs.dictionary(this)) }
        var word by remember { mutableStateOf("") }
        fun save(list: List<String>) { items = list; Prefs.setDictionary(this, list) }
        Column(Modifier.safeDrawingPadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Header(R.string.fix_dictionary, R.string.fix_dictionary_help)
            OutlinedTextField(word, { word = it }, label = { Text(stringResource(R.string.fix_word)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Button(onClick = {
                save((items.filter { !it.equals(word.trim(), ignoreCase = true) } + word.trim()).sortedBy { it.lowercase() })
                word = ""
            }, enabled = word.trim().length >= 4) { Text(stringResource(R.string.action_add)) }
            Entries(items) { i -> save(items.filterIndexed { k, _ -> k != i }) }
        }
    }

    @Composable
    private fun Entries(labels: List<String>, onDelete: (Int) -> Unit) {
        if (labels.isEmpty()) {
            Text(stringResource(R.string.fix_empty), color = MaterialTheme.colorScheme.onSurfaceVariant)
            return
        }
        LazyColumn {
            itemsIndexed(labels) { i, label ->
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(label, Modifier.weight(1f))
                    TextButton(onClick = { onDelete(i) }) { Text(stringResource(R.string.model_delete)) }
                }
                HorizontalDivider()
            }
        }
    }
}
