package app.snaptok.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class LiveTransfersTest {
    private val live = LiveTransfers()
    private fun at(bytes: Long) = TransferDetails(TransferPhase.DOWNLOADING, downloadedBytes = bytes, totalBytes = 100)

    @Test fun photoProgressDoesNotInventAFileSize() {
        val values = mutableListOf<Int>()
        val active = live.begin("photo", values::add)
        active.reportPercent(35)
        val details = requireNotNull(live.details.value["photo"])
        assertEquals(35, details.percent)
        assertEquals(null, details.downloadedBytes)
        active.end()
        active.reportPercent(50)
        assertEquals(listOf(35), values)
    }

    @Test fun aLateLineCannotBringAnEndedAttemptBack() {
        val percents = mutableListOf<Int>()
        val attempt = live.begin("job", percents::add)
        attempt.report(at(10))
        assertEquals(at(10), live.details.value["job"])
        attempt.end()
        attempt.report(at(20))
        assertTrue(live.details.value.isEmpty())
        assertEquals(listOf(10), percents)
    }

    @Test fun anOldAttemptCannotTouchItsRetry() {
        val old = mutableListOf<Int>()
        val new = mutableListOf<Int>()
        val first = live.begin("job", old::add)
        first.report(at(90))
        val retry = live.begin("job", new::add)
        assertTrue("A retry starts without old numbers", live.details.value.isEmpty())
        retry.report(at(5))
        first.report(at(95))
        first.end()
        assertEquals(at(5), live.details.value["job"])
        assertEquals(listOf(90), old)
        assertEquals(listOf(5), new)
        retry.end()
        assertTrue(live.details.value.isEmpty())
    }

    @Test fun jobsAreIndependent() {
        val one = live.begin("one") {}
        val two = live.begin("two") {}
        one.report(at(1))
        two.report(at(2))
        one.end()
        assertEquals(mapOf("two" to at(2)), live.details.value)
    }

    @Test fun endingWaitsForALineThatIsBeingDelivered() {
        val delivering = CountDownLatch(1)
        val release = CountDownLatch(1)
        val attempt = live.begin("job") { delivering.countDown(); release.await(10, TimeUnit.SECONDS) }
        val reader = thread { attempt.report(at(50)) }
        assertTrue(delivering.await(10, TimeUnit.SECONDS))
        val ended = CountDownLatch(1)
        val ender = thread { attempt.end(); ended.countDown() }
        assertFalse("The callback is still running", ended.await(100, TimeUnit.MILLISECONDS))
        release.countDown()
        reader.join(10_000)
        ender.join(10_000)
        assertTrue(ended.await(0, TimeUnit.SECONDS))
        assertTrue(live.details.value.isEmpty())
    }
}
