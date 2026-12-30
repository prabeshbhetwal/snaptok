package app.snaptok.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.snaptok.data.MediaOutput
import app.snaptok.data.isMedia

internal fun shareChoices(outputs: List<MediaOutput>) =
    outputs.filterNot { it.unfinished }.distinctBy { it.uri }

internal fun defaultShareFiles(choices: List<MediaOutput>) = choices.filter { it.isMedia && !it.kept && !it.unfinished }

/** A player shares one item directly. Library and album actions confirm which of several files to include. */
@Composable
internal fun rememberFileShare(outputs: List<MediaOutput>, onShared: () -> Unit = {}): () -> Unit {
    val context = LocalContext.current
    val choices = remember(outputs) { shareChoices(outputs) }
    val defaults = remember(choices) { defaultShareFiles(choices) }
    var showing by remember(choices) { mutableStateOf(false) }
    if (showing) {
        var selected by remember(choices) { mutableStateOf<Set<String>>(defaults.mapTo(mutableSetOf()) { it.uri }) }
        val count = selected.size
        AlertDialog(
            onDismissRequest = { showing = false },
            title = { Text("Choose files to share") },
            text = {
                LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    items(choices, key = { it.uri }) { file ->
                        val checked = file.uri in selected
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 52.dp)
                                .toggleable(checked, role = Role.Checkbox) {
                                    selected = if (it) selected + file.uri else selected - file.uri
                                },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(checked, onCheckedChange = null)
                            Column(Modifier.padding(start = 12.dp)) {
                                Text(file.label, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                val type = if (file.isMedia) file.mimeType else "Subtitle · ${file.mimeType}"
                                Text(if (file.kept) "Earlier copy · $type" else type,
                                    style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = count > 0, onClick = {
                    showing = false
                    if (shareOutputs(context, choices.filter { it.uri in selected })) onShared()
                }) { Text(if (count == 1) "Share 1 file" else "Share $count files") }
            },
            dismissButton = { TextButton(onClick = { showing = false }) { Text("Cancel") } },
        )
    }
    return {
        if (choices.size > 1 || (choices.isNotEmpty() && defaults.isEmpty())) showing = true
        else if (shareOutputs(context, defaults)) onShared()
    }
}
