package app.snaptok.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.snaptok.data.DownloadJob

private val playbackSpeeds = listOf(.5f, .75f, 1f, 1.25f, 1.5f, 1.75f, 2f)
private val mutedText = Color(0xFFA4A6B0)

/** A plain class: every seek is a new hint, even in the same direction. */
internal class SeekHint(val forward: Boolean)

/** [title] is shown here only when there is no room for it under the video. */
@Composable
internal fun PlayerHeader(
    title: String?,
    speed: Float,
    speedMenu: Boolean,
    onSpeedMenu: (Boolean) -> Unit,
    onSpeed: (Float) -> Unit,
    onShare: () -> Unit,
    onLevels: (() -> Unit)?,
    close: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = if (title != null) 4.dp else 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                "Now playing",
                Modifier.semantics { heading() },
                color = if (title != null) mutedText else Color.White,
                style = if (title != null) MaterialTheme.typography.labelMedium else MaterialTheme.typography.titleMedium,
            )
            title?.let {
                Text(it, color = Color.White, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Box {
            OutlinedButton(
                onClick = { onSpeedMenu(true) },
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                modifier = Modifier.heightIn(min = SnapTokLayout.TouchTarget).semantics {
                    contentDescription = "Playback speed"
                    stateDescription = speedLabel(speed)
                },
            ) { Text(speedLabel(speed)) }
            DropdownMenu(speedMenu, { onSpeedMenu(false) }) {
                playbackSpeeds.forEach { rate ->
                    DropdownMenuItem(
                        text = { Text(speedLabel(rate)) },
                        onClick = { onSpeed(rate); onSpeedMenu(false) },
                        modifier = Modifier.semantics { role = Role.RadioButton; selected = rate == speed },
                        trailingIcon = { if (rate == speed) Icon(SnapIcons.Check, null) },
                    )
                }
            }
        }
        if (onLevels != null) {
            IconButton(onClick = onLevels) { Icon(SnapIcons.Settings, "Video controls", tint = Color.White) }
        }
        IconButton(onClick = onShare) { Icon(SnapIcons.Share, "Share this file", tint = Color.White) }
        TextButton(onClick = close, modifier = Modifier.heightIn(min = SnapTokLayout.TouchTarget)) { Text("Done") }
    }
}

/** The live region is always present, because a screen reader may miss one that appears together with its text. */
@Composable
internal fun PlayerProblemPanel(problem: PlayerProblem?, onRetry: () -> Unit, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    Box(modifier.padding(24.dp).widthIn(max = 420.dp).semantics { liveRegion = LiveRegionMode.Assertive }) {
        if (problem != null) {
            Surface(shape = RoundedCornerShape(18.dp), color = Color(0xFF1D1D24), contentColor = Color.White) {
                Column(
                    Modifier.padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(problem.message, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
                    FilledTonalButton(
                        onClick = if (problem.canRetry) onRetry else onDismiss,
                        modifier = Modifier.heightIn(min = SnapTokLayout.TouchTarget),
                    ) { Text(if (problem.canRetry) "Try again" else "OK") }
                }
            }
        }
    }
}

@Composable
internal fun BoxScope.SeekHintOverlay(hint: SeekHint?) {
    Box(
        Modifier.align(if (hint?.forward == false) Alignment.CenterStart else Alignment.CenterEnd)
            .padding(24.dp).semantics { liveRegion = LiveRegionMode.Polite },
    ) {
        if (hint != null) {
            Text(
                if (hint.forward) "+10 s" else "−10 s",
                Modifier.clip(CircleShape).background(Color.Black.copy(alpha = .7f)).padding(horizontal = 16.dp, vertical = 10.dp)
                    .semantics { contentDescription = if (hint.forward) "Forward 10 seconds" else "Back 10 seconds" },
                color = Color.White,
                style = MaterialTheme.typography.titleMedium,
            )
        }
    }
}

@Composable
internal fun AudioStage(job: DownloadJob, isPlaying: Boolean, modifier: Modifier = Modifier) {
    val semantics = LocalSnapTokSemanticColors.current
    Box(modifier.fillMaxWidth().padding(horizontal = 24.dp), contentAlignment = Alignment.Center) {
        Column(
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .widthIn(max = 360.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(24.dp))
                .background(Color(0xFF111115))
                .border(SnapTokLayout.CardBorder, semantics.hairline, RoundedCornerShape(24.dp))
                .padding(horizontal = 24.dp, vertical = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(72.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF1D1D24))
                    .border(SnapTokLayout.CardBorder, semantics.hairline, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(SnapIcons.MusicNote, null, Modifier.size(34.dp), tint = Color.White)
            }
            Text(
                job.title,
                style = MaterialTheme.typography.titleMedium,
                color = Color.White,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
            if (job.creator.isNotBlank()) {
                Text(
                    job.creator,
                    style = MaterialTheme.typography.bodyMedium,
                    color = mutedText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                )
            }
            Text(
                if (isPlaying) "Playing audio" else "Audio paused",
                style = MaterialTheme.typography.labelMedium,
                color = if (isPlaying) semantics.success else mutedText,
            )
        }
    }
}
