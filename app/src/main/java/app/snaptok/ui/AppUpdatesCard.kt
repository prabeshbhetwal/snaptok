package app.snaptok.ui

import android.content.ActivityNotFoundException
import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.snaptok.BuildConfig
import app.snaptok.update.AppUpdateState
import app.snaptok.update.AppUpdateViewModel
import kotlinx.coroutines.launch

@Composable
internal fun AppUpdatesCard(model: AppUpdateViewModel = viewModel()) {
    val state by model.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    AppUpdatesCardContent(
        state = state,
        check = model::check,
        download = model::download,
        deferUpdate = model::deferUpdate,
        cancelDownload = model::cancelDownload,
        install = {
            scope.launch {
                val intent = model.installIntent() ?: return@launch
                try {
                    context.startActivity(intent)
                } catch (_: ActivityNotFoundException) {
                    model.installerUnavailable()
                } catch (_: SecurityException) {
                    model.installerUnavailable()
                }
            }
        },
        discard = model::discard
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AppUpdatesCardContent(
    state: AppUpdateState,
    check: () -> Unit,
    download: () -> Unit,
    deferUpdate: () -> Unit,
    cancelDownload: () -> Unit,
    install: () -> Unit,
    discard: () -> Unit
) {
    val context = LocalContext.current
    SettingCard("App updates") {
        SettingsDetail("Installed version ${BuildConfig.VERSION_NAME} · build ${BuildConfig.VERSION_CODE}")
        when (val value = state) {
            is AppUpdateState.Check -> {
                value.message?.let { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
                Button(onClick = check) { Text("Check for app update") }
            }
            AppUpdateState.Checking -> {
                Text("Checking for an app update…", Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                LinearProgressIndicator(Modifier.fillMaxWidth().semanticsLabel("Checking for app updates"))
            }
            is AppUpdateState.Available -> {
                Text("Version ${value.update.versionName} is available", style = MaterialTheme.typography.titleSmall)
                SettingsDetail("Build ${value.update.versionCode} · ${Formatter.formatFileSize(context, value.update.size)} download")
                UpdateReleaseNotes(value.update.releaseNotes)
                value.message?.let { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(SnapTokLayout.ItemGap)) {
                    Button(onClick = download) { Text("Download update") }
                    TextButton(onClick = deferUpdate) { Text("Not now") }
                }
            }
            is AppUpdateState.Downloading -> {
                val progress = (value.bytes.toDouble() / value.update.size).toFloat().coerceIn(0f, 1f)
                val statusLabel = if (progress >= 1f) "Verifying update…" else "Downloading update…"
                Text(statusLabel, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                if (progress >= 1f) LinearProgressIndicator(Modifier.fillMaxWidth().semanticsLabel("Verifying update"))
                else LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth().semanticsLabel("Downloading update"))
                TextButton(onClick = cancelDownload) { Text("Cancel download") }
            }
            is AppUpdateState.Ready -> {
                Text("Version ${value.update.versionName} is ready to install", style = MaterialTheme.typography.titleSmall)
                SettingsDetail("Build ${value.update.versionCode}")
                UpdateReleaseNotes(value.update.releaseNotes)
                Text(
                    value.message ?: "Android will ask you to confirm the installation.",
                    Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(SnapTokLayout.ItemGap)) {
                    Button(onClick = install) { Text("Install update") }
                    TextButton(onClick = discard) { Text("Discard update") }
                }
            }
            AppUpdateState.OpeningInstaller -> {
                Text("Preparing Android installer…", Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                LinearProgressIndicator(Modifier.fillMaxWidth().semanticsLabel("Preparing Android installer"))
            }
        }
    }
}

@Composable
private fun UpdateReleaseNotes(releaseNotes: String) {
    val notes = releaseNotes.trim().ifEmpty { "Release notes unavailable for this build." }
    var truncated by remember(notes) { mutableStateOf(false) }
    var showFullNotes by rememberSaveable(notes) { mutableStateOf(false) }
    Text(
        "What's new",
        Modifier.semantics { heading() },
        style = MaterialTheme.typography.titleSmall
    )
    Text(
        notes,
        style = MaterialTheme.typography.bodyMedium,
        maxLines = 5,
        overflow = TextOverflow.Ellipsis,
        onTextLayout = { truncated = it.hasVisualOverflow }
    )
    if (truncated) {
        TextButton(onClick = { showFullNotes = true }) { Text("Read full release notes") }
    }
    if (showFullNotes) {
        AlertDialog(
            onDismissRequest = { showFullNotes = false },
            title = { Text("What's new") },
            text = {
                Text(
                    notes,
                    Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            confirmButton = { TextButton(onClick = { showFullNotes = false }) { Text("Done") } }
        )
    }
}
