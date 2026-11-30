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
import java.io.File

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

@Preview(name = "Updates ready", widthDp = 390)
@Composable
private fun UpdatesReadyPreview() {
    val sample = PreviewUpdate(
        versionCode = BuildConfig.VERSION_CODE + 1L,
        versionName = "0.7.0",
        minSdk = 29,
        size = 85_000_000L,
        sha256 = "a".repeat(64),
        url = "https://example.invalid/update.apk",
        releaseNotes = ""
    )
    SnapTokTheme {
        Surface {
            Column(
                Modifier.fillMaxWidth().padding(SnapTokLayout.PagePadding),
                verticalArrangement = Arrangement.spacedBy(SnapTokLayout.SectionGap)
            ) {
                SettingsSectionHeading("Updates")
                AppUpdatesCardContent(
                    state = AppUpdateState.Ready(sample, File("preview.apk")),
                    check = {},
                    download = {},
                    cancelDownload = {},
                    install = {},
                    discard = {}
                )
                DownloadEngineCard("Bundled engine", updating = false) {}
            }
        }
    }
}
