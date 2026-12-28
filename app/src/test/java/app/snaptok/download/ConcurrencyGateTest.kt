package app.snaptok.download

import app.snaptok.awaitOrFail
import app.snaptok.runBounded
import kotlinx.coroutines.*
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class ConcurrencyGateTest {
    @Test fun cancelledDownloadReturnsItsPermitWhileTheLockIsBusy() = runBounded {
        val holdLock = AtomicBoolean()
        val lockHeld = CountDownLatch(1)
        val releaseLock = CountDownLatch(1)
        // The gate reads the limit while it holds its lock.
        val gate = ConcurrencyGate {
            if (holdLock.compareAndSet(true, false)) {
                lockHeld.countDown()
                check(releaseLock.await(10, TimeUnit.SECONDS)) { "The test never released the gate's lock" }
            }
            1
        }
        val running = CompletableDeferred<Unit>()
        // Unconfined, cancel() runs this download's cleanup up to the busy lock before it returns.
        val first = launch(Dispatchers.Unconfined) { gate.withDownloadPermit<Unit> { running.complete(Unit); awaitCancellation() } }
        running.await()
        holdLock.set(true)
        val second = async { gate.withDownloadPermit { "second" } }
        lockHeld.awaitOrFail("the second download holds the gate's lock")
        first.cancel()
        releaseLock.countDown()
        assertEquals("second", second.await())
        assertEquals("exclusive", gate.withExclusiveLock { "exclusive" })
    }
}
