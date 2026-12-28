package app.snaptok.download

import kotlinx.coroutines.*
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class ConcurrencyGateTest {
    @Test fun cancelledDownloadReturnsItsPermitWhileTheLockIsBusy() = runBlocking(Dispatchers.Default) {
        val holdLock = AtomicBoolean()
        val lockHeld = CountDownLatch(1)
        val releaseLock = CountDownLatch(1)
        // The gate reads the limit while it holds its lock.
        val gate = ConcurrencyGate {
            if (holdLock.compareAndSet(true, false)) {
                lockHeld.countDown()
                releaseLock.await(10, TimeUnit.SECONDS)
            }
            1
        }
        withTimeout(20_000) {
            val running = CompletableDeferred<Unit>()
            val first = launch { gate.withDownloadPermit<Unit> { running.complete(Unit); awaitCancellation() } }
            running.await()
            holdLock.set(true)
            val second = async { gate.withDownloadPermit { "second" } }
            withContext(Dispatchers.IO) { lockHeld.await() }
            first.cancel()
            withTimeoutOrNull(500) { first.join() }
            releaseLock.countDown()
            assertEquals("second", second.await())
            assertEquals("exclusive", gate.withExclusiveLock { "exclusive" })
        }
    }
}
