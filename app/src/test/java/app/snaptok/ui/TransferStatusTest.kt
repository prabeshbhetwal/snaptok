package app.snaptok.ui

import app.snaptok.download.TransferDetails
import app.snaptok.download.TransferPhase
import org.junit.Assert.assertEquals
import org.junit.Test

class TransferStatusTest {
    @Test fun knownTransfersExposeRateTimeAndItemPositionWithoutFabricatingUnknowns() {
        val item = TransferDetails(TransferPhase.DOWNLOADING, 50, 200, true, 12, 61, 2, 5)
        assertEquals("2 of 5 · 25% · 50 B / ≈200 B · 12 B/s · 1:01 left", item.description(false) { "$it B" })
        assertEquals("2 of 5 · 25% · 12 B/s · 1:01 left", item.description(true) { "$it B" })
        assertEquals("Processing media", TransferDetails(TransferPhase.PROCESSING).description(false) { error("no bytes") })
        assertEquals("Downloading", TransferDetails(TransferPhase.DOWNLOADING).description(false) { error("no bytes") })
    }
}
