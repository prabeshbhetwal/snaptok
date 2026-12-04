package app.snaptok.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.snaptok.core.VideoQuality
import app.snaptok.data.DownloadSettings

/**
 * Compact first-run Titanium banner rendered unobtrusively on Save so new users can finish
 * the 3-step setup in under 45 seconds without blocking immediate pasting or UI automation.
 */
@Composable
internal fun OnboardingBanner(
    reduceMotion: Boolean,
    onStart: () -> Unit,
    onDismiss: () -> Unit,
) {
    val semantics = LocalSnapTokSemanticColors.current
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, semantics.hairline, RoundedCornerShape(20.dp)),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(SnapIcons.Download, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("Quick setup · 3 steps", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Set quality, theme, and 1-tap floating capture.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = onDismiss) { Text("Skip") }
                Spacer(Modifier.width(8.dp))
                FilledTonalButton(
                    onClick = onStart,
                    modifier = Modifier.titaniumPressScale(reduceMotion = reduceMotion),
                    shape = RoundedCornerShape(14.dp),
                ) { Text("Start setup") }
            }
        }
    }
}

/**
 * Sub-45-second 3-step Titanium Monochrome onboarding modal with Endowed Progress (33% -> 66% -> 100%),
 * directional Living Flow slide transitions, and thumb-pinned primary CTA.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun OnboardingSheet(
    settings: DownloadSettings,
    onThemeChange: (String) -> Unit,
    onQualityChange: (Int) -> Unit,
    onOpenSettings: () -> Unit,
    onComplete: () -> Unit,
    onDismiss: () -> Unit,
) {
    var step by rememberSaveable { mutableIntStateOf(0) }
    val progress by animateFloatAsState(
        targetValue = (step + 1) / 3f,
        animationSpec = if (settings.reduceMotion) tween(0) else tween(320, easing = SnapTokMotion.AppleEase),
        label = "OnboardingProgress",
    )

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        contentWindowInsets = { WindowInsets.navigationBars },
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 24.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    "Step ${step + 1} of 3",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(onClick = onComplete) { Text("Skip") }
            }

            // Endowed Progress bar
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            ) {
                Box(
                    Modifier
                        .fillMaxWidth(progress)
                        .fillMaxHeight()
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary)
                )
            }

            AnimatedContent(
                targetState = step,
                transitionSpec = { SnapTokMotion.pageTransition(targetState > initialState, settings.reduceMotion) },
                label = "OnboardingStep",
            ) { current ->
                when (current) {
                    0 -> Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(
                            "One tap from any app",
                            Modifier.semantics { heading() },
                            style = MaterialTheme.typography.headlineLarge,
                        )
                        Text(
                            "Share a post directly to SnapTok, paste any public link, or use the floating Titanium shutter while browsing TikTok, YouTube, Instagram, X, Reddit, Chrome, Brave, or 1,000+ public sites.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        TitaniumHairline()
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(SnapIcons.Playlist, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
                            Text(
                                "Supports videos, photo carousels, audio extraction, and playlists.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    1 -> Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        Text(
                            "Tune your defaults",
                            Modifier.semantics { heading() },
                            style = MaterialTheme.typography.headlineLarge,
                        )
                        Text(
                            "Default video quality",
                            style = MaterialTheme.typography.titleSmall,
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(0, 1080, 720).forEach { height ->
                                FilterChip(
                                    selected = settings.options.qualityHeight == height,
                                    onClick = { onQualityChange(height) },
                                    label = { Text(VideoQuality.label(height)) },
                                )
                            }
                        }
                        Text("Titanium appearance", style = MaterialTheme.typography.titleSmall)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf("dark" to "Dark", "amoled" to "AMOLED", "light" to "Light", "system" to "System").forEach { (id, label) ->
                                FilterChip(
                                    selected = settings.theme == id,
                                    onClick = { onThemeChange(id) },
                                    label = { Text(label) },
                                )
                            }
                        }
                    }

                    else -> Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(
                            "Private by design",
                            Modifier.semantics { heading() },
                            style = MaterialTheme.typography.headlineLarge,
                        )
                        Text(
                            "No accounts, no trackers, no ads. Everything runs locally on your phone with an updatable yt-dlp engine so SnapTok stays reliable for the long haul.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        TitaniumHairline()
                        OutlinedButton(
                            onClick = {
                                onComplete()
                                onOpenSettings()
                            },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            shape = RoundedCornerShape(16.dp),
                        ) {
                            Icon(SnapIcons.Tune, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Enable Floating Save button in Settings")
                        }
                    }
                }
            }

            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (step > 0) {
                    OutlinedButton(
                        onClick = { step-- },
                        modifier = Modifier.heightIn(min = 52.dp),
                        shape = RoundedCornerShape(18.dp),
                    ) { Text("Back") }
                }
                Button(
                    onClick = {
                        if (step < 2) step++ else onComplete()
                    },
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 52.dp)
                        .titaniumPressScale(reduceMotion = settings.reduceMotion),
                    shape = RoundedCornerShape(18.dp),
                ) {
                    Text(if (step < 2) "Continue" else "Start saving")
                }
            }
        }
    }
}
