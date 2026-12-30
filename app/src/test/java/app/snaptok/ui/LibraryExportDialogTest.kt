package app.snaptok.ui

import org.junit.Assert.*
import org.junit.Test

class LibraryExportDialogTest {
    @Test fun trimTimesRoundTripToTheMillisecond() {
        assertEquals(125L, parseTrimTime("0.125"))
        assertEquals(30_000L, parseTrimTime("30"))
        assertEquals(90_000L, parseTrimTime("1:30"))
        assertEquals(3_723_004L, parseTrimTime("1:02:03.004"))
        for (ms in listOf(0L, 1L, 705L, 60_051L, 3_665_000L, 367_743_005L)) {
            assertEquals(ms, parseTrimTime(formatTrimTime(ms)))
        }
    }

    @Test fun rejectsMalformedAndUnrepresentableTimes() {
        for (invalid in listOf("", "-0.1", "0:60", "1:60:00", "0.1234", "5e2", "9223372036854775807:00")) {
            assertNull(invalid, parseTrimTime(invalid))
        }
        assertNull(parseTrimTime((Long.MAX_VALUE / 1_000L).toString()))
    }

    @Test fun subSecondMediaSupportsNaturalEndAndExactTrim() {
        val duration = 420L
        assertNull(trimRangeError(0L, null, explicitEnd = false, durationMs = duration))
        assertNull(trimRangeError(60L, duration, explicitEnd = true, durationMs = duration))
        assertNull(trimRangeError(60L, 361L, explicitEnd = true, durationMs = duration))
        assertNotNull(trimRangeError(duration, null, explicitEnd = false, durationMs = duration))
        assertNotNull(trimRangeError(0L, duration + 1L, explicitEnd = true, durationMs = duration))
    }

    @Test fun previewRequestsAreBoundedAndLandInsideTheirTimelineCells() {
        assertEquals(listOf(100_000L, 300_000L, 500_000L, 700_000L, 900_000L), trimPreviewTimesUs(1_000L))
        val longest = Long.MAX_VALUE / 1_000L
        for (duration in listOf(1L, 421L, longest)) {
            val timestamps = trimPreviewTimesUs(duration)
            assertEquals(5, timestamps.size)
            assertEquals(timestamps.sorted(), timestamps)
            assertTrue(timestamps.all { it in 0L until duration * 1_000L })
        }
    }

    @Test fun unknownDurationStillRequiresAnOrderedRange() {
        assertNull(trimRangeError(3L, null, explicitEnd = false, durationMs = null))
        assertNotNull(trimRangeError(null, 4L, explicitEnd = true, durationMs = null))
        assertNotNull(trimRangeError(3L, null, explicitEnd = true, durationMs = null))
        assertNotNull(trimRangeError(3L, 3L, explicitEnd = true, durationMs = null))
        assertNotNull(trimRangeError(3L, 2L, explicitEnd = true, durationMs = null))
    }

    @Test fun endDragSurvivesRoundingOfStationaryStart() {
        val progress = Math.nextUp(0.25f)..0.75f
        assertEquals(2_500L..7_500L, draggedTrimRange(2_500L..10_000L, progress, 10_000L))
        // A float step already represents several milliseconds on this timeline.
        assertEquals(45_000_000L..135_000_000L, draggedTrimRange(45_000_000L..180_000_000L, progress, 180_000_000L))
    }

    @Test fun startDragSurvivesRoundingOfStationaryEnd() {
        val progress = 0.5f..Math.nextDown(0.75f)
        assertEquals(90_000_000L..135_000_000L, draggedTrimRange(45_000_000L..135_000_000L, progress, 180_000_000L))
    }

    @Test fun draggingHandlesTogetherPreservesOneMillisecond() {
        assertEquals(99L..100L, draggedTrimRange(0L..100L, 0.25f..0.25f, 400L))
        assertEquals(100L..101L, draggedTrimRange(100L..400L, 0.25f..0.25f, 400L))
    }
}
