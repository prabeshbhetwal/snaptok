package app.snaptok.ui

import android.content.ActivityNotFoundException
import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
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
    cancelDownload: () -> Unit,
    install: () -> Unit,
    discard: () -> Unit
) {
    val context = LocalContext.current
    SettingCard("App updates") {
        SettingsDetail("Installed version ${BuildConfig.VERSION_NAME} · build ${BuildConfig.VERSION_CODE}")
        when (val value = state) {
            is AppUpdateState.Check -> {
                value.message?.let { Text(it) }
                Button(onClick = check) { Text("Check for app update") }
            }
            AppUpdateState.Checking -> {
                Text("Checking for an app update…")
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            is AppUpdateState.Available -> {
                Text("Version ${value.update.versionName} is available", style = MaterialTheme.typography.titleSmall)
                SettingsDetail(Formatter.formatFileSize(context, value.update.size))
                if (value.update.releaseNotes.isNotBlank()) SettingsDetail(value.update.releaseNotes)
                value.message?.let { Text(it) }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(SnapTokLayout.ItemGap)) {
                    Button(onClick = download) { Text("Download update") }
                    TextButton(onClick = check) { Text("Check again") }
                }
            }
            is AppUpdateState.Downloading -> {
                val progress = (value.bytes.toDouble() / value.update.size).toFloat().coerceIn(0f, 1f)
                Text(if (progress >= 1f) "Verifying update…" else "Downloading update…")
                if (progress >= 1f) LinearProgressIndicator(Modifier.fillMaxWidth())
                else LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                TextButton(onClick = cancelDownload) { Text("Cancel download") }
            }
            is AppUpdateState.Ready -> {
                Text("Version ${value.update.versionName} is ready to install", style = MaterialTheme.typography.titleSmall)
                SettingsDetail(value.message ?: "Android will ask you to confirm the installation.")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(SnapTokLayout.ItemGap)) {
                    Button(onClick = install) { Text("Install update") }
                    TextButton(onClick = discard) { Text("Discard update") }
                }
            }
            AppUpdateState.OpeningInstaller -> {
                Text("Preparing Android installer…")
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        }
    }
}
