package app.snaptok.ui

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import app.snaptok.R
import app.snaptok.SnapTokApplication
import app.snaptok.core.VideoLink
import app.snaptok.core.VideoQuality
import app.snaptok.core.videoPlatform
import app.snaptok.data.DownloadOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

class ShareActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val container = (application as SnapTokApplication).container
        val settings = container.preferences.snapshot()
        val mimeType = intent.type?.substringBefore(';')?.trim()?.lowercase()
        val text = if (intent.action == Intent.ACTION_SEND && mimeType == "text/plain") {
            intent.sharedPostText()
        } else {
            ""
        }

        if (settings.shareMode == "sheet" && text.isNotBlank()) {
            val parsed = runCatching {
                VideoLink.parse(text, allowAnyHttps = settings.allowAnyHttps, allowPlaylists = true)
            }.getOrNull()
            if (parsed != null) {
                showQuickOptionsSheet(parsed.url, settings.theme, settings.dynamicColor, settings.reduceMotion)
                return
            }
        }
        queueLinkInstant(text)
    }

    private fun queueLinkInstant(text: String) {
        val container = (application as SnapTokApplication).container
        val settings = container.preferences.snapshot()
        val error = mutableStateOf<String?>(null)

        setContent {
            SnapTokTheme(mode = settings.theme, dynamicColor = settings.dynamicColor) {
                val semantics = LocalSnapTokSemanticColors.current
                Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                    Surface(
                        modifier = Modifier
                            .widthIn(max = 420.dp)
                            .fillMaxWidth()
                            .border(1.dp, semantics.hairline, RoundedCornerShape(24.dp)),
                        shape = RoundedCornerShape(24.dp),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                    ) {
                        Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text("SnapTok", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                            Text(
                                error.value ?: "Adding to your download queue…",
                                Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            if (error.value != null) {
                                TextButton(onClick = { finish() }) { Text("Back") }
                            } else {
                                Text(
                                    stringResource(R.string.download_use_notice),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                LinearProgressIndicator(Modifier.fillMaxWidth().semanticsLabel("Adding link to download queue"))
                            }
                        }
                    }
                }
            }
        }

        lifecycleScope.launch {
            try {
                val message = container.queue.enqueue(text)
                Toast.makeText(this@ShareActivity, message, Toast.LENGTH_SHORT).show()
                finish()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error.value = if (e is IllegalArgumentException) {
                    e.message
                } else {
                    "Could not schedule this download. Open SnapTok to recover the queue."
                }
            }
        }
    }

    @OptIn(ExperimentalLayoutApi::class)
    private fun showQuickOptionsSheet(url: String, theme: String, dynamicColor: Boolean, reduceMotion: Boolean) {
        val container = (application as SnapTokApplication).container
        val defaults = container.preferences.optionsFor(url)
        val platform = videoPlatform(url)

        setContent {
            SnapTokTheme(mode = theme, dynamicColor = dynamicColor) {
                val semantics = LocalSnapTokSemanticColors.current
                var quality by rememberSaveable { mutableIntStateOf(defaults.qualityHeight) }
                var audioOnly by rememberSaveable { mutableStateOf(defaults.audioOnly) }
                var submitting by remember { mutableStateOf(false) }
                var error by remember { mutableStateOf<String?>(null) }

                Box(Modifier.fillMaxSize().padding(20.dp), contentAlignment = Alignment.BottomCenter) {
                    Surface(
                        modifier = Modifier
                            .widthIn(max = 460.dp)
                            .fillMaxWidth()
                            .border(1.dp, semantics.hairline, RoundedCornerShape(28.dp)),
                        shape = RoundedCornerShape(28.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                    ) {
                        Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                                Column {
                                    Text("Quick save", Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineLarge)
                                    Text(platform, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                TextButton(onClick = { finish() }) { Text("Back") }
                            }

                            TitaniumHairline()

                            SettingsToggle(
                                title = "Audio only",
                                detail = if (defaults.audioFormat == "original") "Original audio stream" else "M4A audio file",
                                checked = audioOnly,
                                change = { audioOnly = it },
                            )

                            if (!audioOnly) {
                                Text("Video quality", style = MaterialTheme.typography.titleSmall)
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    listOf(0, 1080, 720, 480).forEach { h ->
                                        FilterChip(
                                            selected = quality == h,
                                            onClick = { quality = h },
                                            label = { Text(VideoQuality.label(h)) },
                                        )
                                    }
                                }
                            }

                            error?.let {
                                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                            }

                            Button(
                                onClick = {
                                    if (submitting) return@Button
                                    submitting = true
                                    error = null
                                    val chosen: DownloadOptions = defaults.copy(
                                        qualityHeight = quality,
                                        audioOnly = audioOnly,
                                    )
                                    lifecycleScope.launch {
                                        try {
                                            val msg = container.queue.enqueue(url, chosen)
                                            Toast.makeText(this@ShareActivity, msg, Toast.LENGTH_SHORT).show()
                                            finish()
                                        } catch (e: CancellationException) {
                                            throw e
                                        } catch (e: Exception) {
                                            submitting = false
                                            error = e.message ?: "Could not queue this download."
                                        }
                                    }
                                },
                                enabled = !submitting,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 52.dp)
                                    .titaniumPressScale(reduceMotion = reduceMotion),
                                shape = RoundedCornerShape(18.dp),
                            ) {
                                if (submitting) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                                else Icon(SnapIcons.Download, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(if (submitting) "Adding to queue…" else if (audioOnly) "Save audio" else "Save now")
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun Intent.sharedPostText(): String {
    val extra = getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
    val item = clipData?.takeIf { it.itemCount == 1 }?.getItemAt(0)
    val link = item?.uri?.takeIf { it.scheme in setOf("http", "https") }
    return listOfNotNull(extra, item?.text?.toString(), link?.toString()).distinct().joinToString("\n")
}
