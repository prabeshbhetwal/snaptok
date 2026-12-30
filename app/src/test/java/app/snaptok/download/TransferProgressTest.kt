package app.snaptok.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TransferProgressTest {
    private val received = mutableListOf<TransferDetails>()
    private val progress = TransferProgress(received::add)
    private val mark = progress.options[1].removePrefix("download:").substringBefore(' ')

    private fun read(fields: String): TransferDetails? {
        received.clear()
        assertTrue(progress.consume("$mark $fields"))
        return received.singleOrNull()
    }

    @Test fun readsSizeRateTimeAndItem() {
        assertEquals(
            TransferDetails(TransferPhase.DOWNLOADING, 512, 2048, false, 1181450, 7, 2, 3),
            read("D downloading 2 3 512 2048 NA 1181450.75 7"),
        )
        assertEquals(25, received.single().percent)
        assertEquals(TransferDetails(TransferPhase.PROCESSING, item = 2, itemCount = 3), read("P started 2 3 Merger"))
        assertNull(read("P finished 2 3 Merger"))
        assertNull("It runs before the download", read("P started 2 3 SnapTokPlan"))
    }

    @Test fun marksEstimatesAndLeavesUnknownValuesOut() {
        val estimate = requireNotNull(read("D downloading NA NA 500 NA 1000.4 NA NA"))
        assertTrue(estimate.totalIsEstimate)
        assertEquals(50, estimate.percent)
        assertNull(estimate.bytesPerSecond)
        assertNull(estimate.item)
        assertNull(requireNotNull(read("D downloading NA NA 500 NA NA NA NA")).percent)
        assertEquals(0, requireNotNull(read("D downloading NA NA 0 NA NA NA NA")).percent)
        assertEquals("A resumed file was complete already", 100, requireNotNull(read("D finished NA NA NA 900 NA NA NA")).percent)
        assertEquals("Fragments never state a size", 100, requireNotNull(read("D finished NA NA 900 NA NA NA NA")).percent)
        assertEquals("One chosen item is not a series", null, requireNotNull(read("D downloading 1 1 5 10 NA NA NA")).itemCount)
    }

    @Test fun brokenValuesNeverReachTheUser() {
        val broken = requireNotNull(read("D downloading 9 3 -5 inf nan -1 1e999"))
        assertEquals(TransferDetails(TransferPhase.DOWNLOADING), broken)
        assertEquals(100, requireNotNull(read("D downloading NA NA 300 200 NA NA NA")).percent)
        assertNull(read("Dx"))
        assertNull(read(""))
    }

    @Test fun textFromTheSourceCannotPassForProgress() {
        for (line in listOf("[download] 50% of 2MiB", "SNAPTOK- D finished NA NA 1 1 NA NA NA", "[download] Downloading playlist: $mark D")) {
            assertFalse(line, progress.consume(line))
        }
        assertTrue(received.isEmpty())
        assertFalse("Every run has its own mark", TransferProgress { }.consume("$mark D finished NA NA 1 1 NA NA NA"))
    }
}
