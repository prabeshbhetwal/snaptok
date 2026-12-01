package app.snaptok.ui

import android.content.res.Configuration
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import app.snaptok.BuildConfig
import app.snaptok.data.DownloadOptions
import app.snaptok.update.AppUpdateState
import app.snaptok.update.PreviewUpdate

@Preview(name = "Download settings", widthDp = 390)
@Preview(
    name = "Download settings at large text",
    widthDp = 360,
    fontScale = 1.8f,
    uiMode = Configuration.UI_MODE_NIGHT_YES
)
@Composable
private fun DownloadDefaultsPreview() {
    SnapTokTheme {
        Surface {
            Column(
                Modifier.fillMaxWidth().padding(SnapTokLayout.PagePadding),
                verticalArrangement = Arrangement.spacedBy(SnapTokLayout.SectionGap)
            ) {
                SettingsHeading()
                SaveLocationCard(DownloadOptions(), chooseFolder = {}, resetFolder = {})
                DownloadQualityCard(1080) {}
            }
        }
    }
}

@Preview(name = "Update available", widthDp = 390)
@Preview(name = "Update available at large text", widthDp = 360, fontScale = 1.8f)
@Composable
private fun UpdateAvailablePreview() {
    val sample = PreviewUpdate(
        versionCode = BuildConfig.VERSION_CODE + 1L,
        versionName = "0.7.0",
        minSdk = 29,
        size = 85_000_000L,
        sha256 = "a".repeat(64),
        url = "https://example.invalid/update.apk",
        releaseNotes = "• Paste a link from Save.\n• Quickly find recent downloads in Library."
    )
    SnapTokTheme {
        Surface {
            Column(
                Modifier.fillMaxWidth().padding(SnapTokLayout.PagePadding),
                verticalArrangement = Arrangement.spacedBy(SnapTokLayout.SectionGap)
            ) {
                SettingsSectionHeading("Updates")
                AppUpdatesCardContent(
                    state = AppUpdateState.Available(sample),
                    check = {},
                    download = {},
                    deferUpdate = {},
                    cancelDownload = {},
                    install = {},
                    discard = {}
                )
                DownloadEngineCard("Bundled engine", updating = false) {}
            }
        }
    }
}
