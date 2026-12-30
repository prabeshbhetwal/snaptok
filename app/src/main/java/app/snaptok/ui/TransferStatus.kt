package app.snaptok.ui

import android.text.format.Formatter
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.snaptok.SnapTokApplication
import app.snaptok.data.DownloadJob
import app.snaptok.data.JobStatus
import app.snaptok.download.TransferDetails
import app.snaptok.download.TransferPhase
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

@Composable
internal fun currentTransfer(job: DownloadJob): TransferDetails? {
    if (job.status != JobStatus.DOWNLOADING) return null
    val app = LocalContext.current.applicationContext as? SnapTokApplication ?: return null
    val transfers = app.container.engine.transfers
    return remember(transfers, job.id) { transfers.map { it[job.id] }.distinctUntilChanged() }
        .collectAsStateWithLifecycle(initialValue = null).value
}

@Composable
internal fun transferLabel(details: TransferDetails, compact: Boolean): String {
    val context = LocalContext.current
    return remember(context, details, compact) {
        details.description(compact) { Formatter.formatShortFileSize(context, it) }
    }
}

internal fun TransferDetails.description(compact: Boolean, formatBytes: (Long) -> String): String = buildList {
    if (item != null && itemCount != null) add("$item of $itemCount")
    if (phase == TransferPhase.PROCESSING) {
        add("Processing media")
        return@buildList
    }
    add(percent?.let { "$it%" } ?: "Downloading")
    if (!compact && downloadedBytes != null) {
        val total = totalBytes?.let { " / " + (if (totalIsEstimate) "≈" else "") + formatBytes(it) }.orEmpty()
        add(formatBytes(downloadedBytes) + total)
    }
    if (bytesPerSecond != null && bytesPerSecond > 0) add("${formatBytes(bytesPerSecond)}/s")
    if (etaSeconds != null && etaSeconds > 0) add("${formatDurationClock(etaSeconds)} left")
}.joinToString(" · ")
