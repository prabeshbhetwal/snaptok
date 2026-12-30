package app.snaptok.ui

import app.snaptok.data.DownloadJob
import app.snaptok.data.JobStatus
import app.snaptok.data.MediaStats
import org.junit.Assert.*
import org.junit.Test

class LibraryQueryTest {
    @Test fun allTenThousandEntriesSortIndependentlyOfTheThumbnailCache() {
        val rows = (1..10_000).map { DownloadJob("$it", "https://example.org/$it", mediaUri = "content://media/$it",
            status = JobStatus.SAVED, title = "Post $it", creator = "Alice", collection = "Album") }
        val stats = rows.associate { row ->
            val id = row.id.toLong()
            val uri = requireNotNull(row.mediaUri)
            uri to MediaStats(uri, id * 1_000_000, 10_001 - id, 1L)
        }
        val missing = DownloadJob("unknown", "https://example.org/unknown")
        val input = listOf(missing) + rows
        assertEquals(rows.reversed() + missing, LibraryQuery(sort = "Largest file").apply(input, stats))
        assertEquals(rows + missing, LibraryQuery(sort = "Longest").apply(input, stats))
        assertEquals(listOf(rows.last()), LibraryQuery(collection = "Album", search = " alice   10000 ").apply(input))
    }
}
