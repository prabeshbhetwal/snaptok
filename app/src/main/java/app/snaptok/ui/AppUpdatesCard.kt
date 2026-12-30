package app.snaptok.ui

import android.content.ActivityNotFoundException
import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.snaptok.BuildConfig
import app.snaptok.update.AppUpdateState
import app.snaptok.update.AppUpdateViewModel
import kotlinx.coroutines.launch

@Composable
internal fun AppUpdatesCard(model: AppUpdateViewModel = viewModel(), reduceMotion: Boolean = false) {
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
        discard = model::discard,
        reduceMotion = reduceMotion,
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
    discard: () -> Unit,
    reduceMotion: Boolean = false,
) {
    val context = LocalContext.current
    SettingCard("App updates") {
        SettingsDetail("Installed version ${BuildConfig.VERSION_NAME}")
        when (val value = state) {
            is AppUpdateState.Check -> {
                value.message?.let { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
                Button(
                    onClick = check,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.titaniumPressScale(reduceMotion = reduceMotion),
                ) { Text(if (value.canRetry) "Retry update check" else "Check for app update") }
            }
            AppUpdateState.Checking -> {
                Text("Checking for an app update…", Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                LinearProgressIndicator(Modifier.fillMaxWidth().semanticsLabel("Checking for app updates"))
            }
            is AppUpdateState.Available -> {
                Text("Version ${value.update.versionName} is available", style = MaterialTheme.typography.titleSmall)
                SettingsDetail("${Formatter.formatFileSize(context, value.update.size)} download")
                UpdateReleaseNotes(value.update.releaseNotes)
                value.message?.let { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(SnapTokLayout.ItemGap)) {
                    Button(
                        onClick = download,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.titaniumPressScale(reduceMotion = reduceMotion),
                    ) { Text(if (value.message == null) "Download update" else "Retry download") }
                    if (value.message != null) {
                        TextButton(onClick = check) { Text("Check again") }
                    }
                    TextButton(onClick = deferUpdate) { Text("Not now") }
                }
            }
            is AppUpdateState.Downloading -> {
                val bytes by value.progress.collectAsStateWithLifecycle()
                val progress = (bytes.toDouble() / value.update.size).toFloat().coerceIn(0f, 1f)
                val statusLabel = if (progress >= 1f) "Verifying update…" else "Downloading update…"
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(statusLabel, Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite })
                    if (progress < 1f) {
                        SettingsDetail("${Formatter.formatFileSize(context, bytes)} of ${Formatter.formatFileSize(context, value.update.size)}")
                    }
                }
                if (progress >= 1f) LinearProgressIndicator(Modifier.fillMaxWidth().semanticsLabel("Verifying update"))
                else LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth().semanticsLabel("Downloading update"))
                TextButton(onClick = cancelDownload) { Text("Cancel download") }
            }
            is AppUpdateState.Ready -> {
                val semantics = LocalSnapTokSemanticColors.current
                Text("Version ${value.update.versionName} is ready to install", style = MaterialTheme.typography.titleSmall)
                Text(
                    buildString {
                        append("Verified · SHA-256 and signing continuity checked · Build ${BuildConfig.VERSION_CODE} → ${value.update.versionCode}")
                        if (value.update.signatureVerified) append(" · Signed manifest")
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = semantics.success,
                )
                UpdateReleaseNotes(value.update.releaseNotes)
                Text(
                    value.message ?: "Android will ask you to confirm the installation.",
                    Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(SnapTokLayout.ItemGap)) {
                    Button(
                        onClick = install,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.titaniumPressScale(reduceMotion = reduceMotion),
                    ) { Text("Install update") }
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
    val lines = remember(releaseNotes) {
        releaseNotes.lines()
            .map(String::trim)
            .filter(String::isNotEmpty)
            .ifEmpty { listOf("Release notes unavailable for this update.") }
    }
    val previewLimit = 4
    val truncated = lines.size > previewLimit || lines.any { it.length > 140 }
    var showFullNotes by rememberSaveable(releaseNotes) { mutableStateOf(false) }

    Text(
        "What's new",
        Modifier.semantics { heading() },
        style = MaterialTheme.typography.titleSmall,
    )
    ReleaseNotesLines(lines.take(previewLimit), maxLinesPerLine = 3)
    if (truncated) {
        TextButton(onClick = { showFullNotes = true }) { Text("Read full release notes") }
    }
    if (showFullNotes) {
        AlertDialog(
            onDismissRequest = { showFullNotes = false },
            title = { Text("What's new") },
            text = {
                Column(
                    Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    ReleaseNotesLines(lines, maxLinesPerLine = Int.MAX_VALUE)
                }
            },
            confirmButton = { TextButton(onClick = { showFullNotes = false }) { Text("Done") } },
        )
    }
}

@Composable
private fun ReleaseNotesLines(lines: List<String>, maxLinesPerLine: Int) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        lines.forEach { raw ->
            val isHeading = raw.endsWith(':') && !raw.startsWith("•") && !raw.startsWith("-") && !raw.startsWith("*")
            val cleaned = raw.removePrefix("•").removePrefix("-").removePrefix("*").trim()
            if (isHeading) {
                Text(
                    raw.removeSuffix(":"),
                    modifier = Modifier.padding(top = 4.dp),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                )
            } else {
                val formatted = if (raw.startsWith("•") || raw.startsWith("-") || raw.startsWith("*")) "• $cleaned" else raw
                Text(
                    formatted,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = maxLinesPerLine,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
