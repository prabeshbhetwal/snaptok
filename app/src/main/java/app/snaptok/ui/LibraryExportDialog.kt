package app.snaptok.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.snaptok.data.DownloadJob
import kotlin.math.abs
import kotlin.math.roundToLong

private val trimTimestamp = Regex("""(?:(?:(\d+):)?(\d+):)?(\d+)(?:\.(\d{1,3}))?""")
private const val MAX_TRIM_MS = Long.MAX_VALUE / 1_000L // Media3 converts milliseconds to microseconds.

internal fun parseTrimTime(input: String): Long? {
    val (hours, minutes, seconds, fraction) = trimTimestamp.matchEntire(input.trim())?.destructured ?: return null
    val h = hours.ifEmpty { "0" }.toLongOrNull() ?: return null
    val m = minutes.ifEmpty { "0" }.toLongOrNull() ?: return null
    val s = seconds.toLongOrNull() ?: return null
    if ((hours.isNotEmpty() && m >= 60L) || (minutes.isNotEmpty() && s >= 60L)) return null
    if (h > MAX_TRIM_MS / 3_600_000L || m > MAX_TRIM_MS / 60_000L || s > MAX_TRIM_MS / 1_000L) return null
    return (h * 3_600_000L + m * 60_000L + s * 1_000L + fraction.padEnd(3, '0').toLong())
        .takeIf { it <= MAX_TRIM_MS }
}

internal fun formatTrimTime(timeMs: Long): String {
    val whole = formatDurationClock(timeMs / 1_000L)
    val fraction = timeMs % 1_000L
    return if (fraction == 0L) whole else "$whole.${fraction.toString().padStart(3, '0')}"
}

internal fun trimRangeError(startMs: Long?, endMs: Long?, explicitEnd: Boolean, durationMs: Long?): String? = when {
    startMs == null -> "Enter a valid start time."
    durationMs != null && startMs >= durationMs -> "Start must be before the end of the clip."
    explicitEnd && endMs == null -> "Enter a valid end time or leave End blank."
    endMs != null && endMs <= startMs -> "End must be after Start."
    durationMs != null && endMs != null && endMs > durationMs -> "End must be within the clip."
    else -> null
}

@Composable
internal fun LibraryExportDialog(job: DownloadJob, dismiss: () -> Unit, export: (Long, Long?, Boolean) -> Unit) {
    val (loaded, media) = rememberSavedMedia(job.mediaUri)
    val duration = media?.durationMs?.takeIf { it in 1L..MAX_TRIM_MS }
    var start by rememberSaveable { mutableStateOf("0:00") }
    var end by rememberSaveable { mutableStateOf("") }
    var audio by rememberSaveable { mutableStateOf(job.audioOnly) }
    val startMs = parseTrimTime(start)
    val endMs = parseTrimTime(end)
    val invalidStart = startMs == null || (duration != null && startMs >= duration)
    val error = trimRangeError(startMs, endMs, end.isNotBlank(), duration)

    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("Create a new copy") },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(SnapTokLayout.ItemGap),
            ) {
                Text(
                    when {
                        duration != null -> "Clip length · ${formatTrimTime(duration)}"
                        !loaded -> "Reading clip length…"
                        else -> "Clip length unavailable"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (duration != null) {
                    TrimRangeScrubber(duration, startMs, endMs) { newStart, newEnd ->
                        if (startMs != newStart) start = formatTrimTime(newStart)
                        if (endMs != newEnd) end = if (newEnd == duration) "" else formatTrimTime(newEnd)
                    }
                }
                OutlinedTextField(
                    start, { start = it }, Modifier.fillMaxWidth(),
                    label = { Text("Start") },
                    supportingText = { Text("Use seconds or m:ss.sss") },
                    isError = invalidStart,
                    singleLine = true,
                )
                OutlinedTextField(
                    end, { end = it }, Modifier.fillMaxWidth(),
                    label = { Text("End (optional)") },
                    placeholder = { Text(duration?.let(::formatTrimTime) ?: "End of clip") },
                    supportingText = { Text("Leave blank to include the end of the clip.") },
                    isError = !invalidStart && error != null,
                    singleLine = true,
                )
                if (error != null) {
                    Text(
                        error,
                        Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                Row(
                    Modifier.fillMaxWidth().heightIn(min = SnapTokLayout.TouchTarget)
                        .toggleable(audio, enabled = !job.audioOnly, role = Role.Switch) { audio = it },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Audio only", Modifier.weight(1f))
                    Switch(audio, onCheckedChange = null, enabled = !job.audioOnly)
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = loaded && error == null,
                onClick = { startMs?.let { export(it, endMs?.takeUnless { end -> end == duration }, audio) } },
            ) { Text("Export copy") }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } },
    )
}

private fun trimProgress(timeMs: Long, durationMs: Long) = (timeMs.toDouble() / durationMs).toFloat()

private fun trimPosition(progress: Float, durationMs: Long) = (progress.toDouble() * durationMs).roundToLong()

internal fun draggedTrimRange(
    current: LongRange,
    progress: ClosedFloatingPointRange<Float>,
    durationMs: Long,
): LongRange {
    val start = trimPosition(progress.start, durationMs)
    val end = trimPosition(progress.endInclusive, durationMs)
    // Pixel conversion can shift the stationary thumb by a small amount.
    return if (abs(start - current.first) > abs(end - current.last)) {
        start.coerceIn(0L, current.last - 1L)..current.last
    } else {
        current.first..end.coerceIn(current.first + 1L, durationMs)
    }
}

@Composable
private fun TrimRangeScrubber(
    durationMs: Long,
    startMs: Long?,
    endMs: Long?,
    onChange: (Long, Long) -> Unit,
) {
    val end = (endMs ?: durationMs).coerceIn(1L, durationMs)
    val start = (startMs ?: 0L).coerceIn(0L, end - 1L)
    val range = trimProgress(start, durationMs)..trimProgress(end, durationMs)

    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(SnapTokLayout.ItemGap)) {
        TrimHandleValue("Trim start", start, 0L..(end - 1L), durationMs, Modifier.weight(1f)) {
            onChange(it, end)
        }
        TrimHandleValue("Trim end", end, (start + 1L)..durationMs, durationMs, Modifier.weight(1f), TextAlign.End) {
            onChange(start, it)
        }
    }
    // The readouts expose the adjustable values and their exact times to accessibility services.
    RangeSlider(
        value = range,
        onValueChange = { value ->
            val changed = draggedTrimRange(start..end, value, durationMs)
            if (changed.first != start || changed.last != end) onChange(changed.first, changed.last)
        },
        modifier = Modifier.fillMaxWidth().clearAndSetSemantics {},
    )
}

@Composable
private fun TrimHandleValue(
    label: String,
    timeMs: Long,
    bounds: LongRange,
    durationMs: Long,
    modifier: Modifier,
    align: TextAlign = TextAlign.Start,
    onChange: (Long) -> Unit,
) {
    val position = trimProgress(timeMs, durationMs)
    val text = formatTrimTime(timeMs)
    Text(
        "$label · $text",
        modifier.clearAndSetSemantics {
            contentDescription = label
            stateDescription = text
            progressBarRangeInfo = ProgressBarRangeInfo(
                position,
                trimProgress(bounds.first, durationMs)..trimProgress(bounds.last, durationMs),
            )
            if (bounds.first < bounds.last) {
                setProgress { requested ->
                    if (!requested.isFinite() || requested == position) return@setProgress false
                    val time = trimPosition(requested.coerceIn(0f, 1f), durationMs).coerceIn(bounds)
                    if (time == timeMs) false else {
                        onChange(time)
                        true
                    }
                }
            }
        },
        textAlign = align,
        style = MaterialTheme.typography.labelMedium,
    )
}
