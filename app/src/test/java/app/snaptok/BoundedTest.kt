package app.snaptok

import kotlinx.coroutines.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Runs a test that waits for other coroutines or threads, and fails it after [seconds] whatever it is waiting for.
 * withTimeout is not a limit: it still waits for children that ignore cancellation, so a failed test would hang the run.
 */
internal fun <T> runBounded(seconds: Long = 30, block: suspend CoroutineScope.() -> T): T {
    val firstFailure = AtomicReference<Throwable>()
    val work = CoroutineScope(Dispatchers.Default).async {
        try {
            block()
        } catch (error: Throwable) {
            firstFailure.compareAndSet(null, error)
            throw error
        }
    }
    return runBlocking {
        if (withTimeoutOrNull(seconds * 1_000) { work.join() } == null) {
            val failure = firstFailure.get()
            work.cancel()
            throw AssertionError(
                if (failure == null) "The test was still waiting after $seconds seconds"
                else "The test failed, then its coroutines were still running after $seconds seconds: $failure",
                failure,
            )
        }
        work.await()
    }
}

/** Waits for a latch without holding a coroutine thread, and says what never happened. */
internal suspend fun CountDownLatch.awaitOrFail(event: String) {
    val latch = this
    withContext(Dispatchers.IO) {
        if (!latch.await(10, TimeUnit.SECONDS)) throw AssertionError("Timed out waiting until $event")
    }
}
