package app.snaptok.download

import java.util.UUID

enum class TransferPhase { DOWNLOADING, PROCESSING }

/** What a running download is doing now. It holds only numbers, never a link, title or path, and it is never stored. */
data class TransferDetails(
    val phase: TransferPhase,
    val downloadedBytes: Long? = null,
    /** The size of the current stream. A video and its separate sound are two streams, one after the other. */
    val totalBytes: Long? = null,
    val totalIsEstimate: Boolean = false,
    val bytesPerSecond: Long? = null,
    val etaSeconds: Long? = null,
    /** Set only when a post has several items to go through, counted from 1. */
    val item: Int? = null,
    val itemCount: Int? = null,
    val reportedPercent: Int? = null,
) {
    /** Null when the source did not state a size, and while a finished download is processed. */
    val percent: Int?
        get() = reportedPercent ?: when {
            downloadedBytes == null -> null
            downloadedBytes == 0L -> 0
            totalBytes == null || totalBytes <= 0 -> null
            else -> (100.0 * downloadedBytes / totalBytes).toInt().coerceIn(0, 100)
        }
}

/**
 * Reads the progress lines of one engine run. They start with a mark that no source can know, so a title that is
 * printed by the engine can never pass for progress.
 */
internal class TransferProgress(private val listener: (TransferDetails) -> Unit) {
    private val mark = "SNAPTOK-${UUID.randomUUID()}"
    private val items = "%(info.playlist_autonumber)s %(info.n_entries)s"

    val options = listOf(
        "--progress-template",
        "download:$mark D %(progress.status)s $items %(progress.downloaded_bytes)s %(progress.total_bytes)s " +
            "%(progress.total_bytes_estimate)s %(progress.speed)s %(progress.eta)s",
        "--progress-template", "postprocess:$mark P %(progress.status)s $items %(progress.postprocessor)s",
    )

    /** True when [line] was progress, which does not belong in the output of the engine. */
    fun consume(line: String): Boolean {
        if (!line.startsWith("$mark ")) return false
        parse(line.split(' ').drop(1))?.let(listener)
        return true
    }

    private fun parse(fields: List<String>): TransferDetails? {
        // The engine writes NA for what it does not know.
        fun number(index: Int) = fields.getOrNull(index)?.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 }?.toLong()
        val count = number(3)?.takeIf { it in 2..MAX_ITEMS }?.toInt()
        val item = number(2)?.toInt()?.takeIf { count != null && it in 1..count }
        val itemCount = count.takeIf { item != null }
        return when (fields.getOrNull(0)) {
            "D" -> {
                val finished = fields.getOrNull(1) == "finished"
                val exact = number(5) ?: number(4).takeIf { finished }
                // A stream that was complete already has a size only.
                val downloaded = number(4) ?: exact.takeIf { finished }
                val total = exact ?: number(6)
                TransferDetails(
                    TransferPhase.DOWNLOADING, downloaded, total, exact == null && total != null,
                    number(7), number(8), item, itemCount,
                )
            }
            // This plugin runs before the download, and only sorts the formats.
            "P" -> TransferDetails(TransferPhase.PROCESSING, item = item, itemCount = itemCount)
                .takeIf { fields.getOrNull(1) == "started" && fields.getOrNull(4) != "SnapTokPlan" }
            else -> null
        }
    }

    private companion object {
        const val MAX_ITEMS = 100_000L
    }
}
