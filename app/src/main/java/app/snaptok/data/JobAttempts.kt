package app.snaptok.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Tracks the worker attempts running in this process. A stopping attempt can outlive the user's
 * Cancel and Retry, so queueing a job again supersedes it and its later writes are ignored.
 * Attempts cannot outlive the process, so nothing needs to be stored.
 */
class JobAttempts {
    class Attempt internal constructor(internal val jobId: String) {
        @Volatile var current = true
            internal set
        internal val finished = CompletableDeferred<Unit>()
    }

    private val lock = Mutex()
    private val running = mutableMapOf<String, MutableSet<Attempt>>()

    /** Registers an attempt. Waits for one that WorkManager stopped but the user did not replace. */
    suspend fun begin(jobId: String): Attempt {
        while (true) {
            var started: Attempt? = null
            val earlier = lock.withLock {
                // Work cancelled before it registered must not run beside its replacement.
                currentCoroutineContext().ensureActive()
                running[jobId]?.firstOrNull { it.current } ?: run {
                    started = Attempt(jobId).also { running.getOrPut(jobId) { mutableSetOf() }.add(it) }
                    null
                }
            }
            started?.let { return it }
            earlier?.finished?.await()
        }
    }

    suspend fun end(attempt: Attempt) = withContext(NonCancellable) {
        lock.withLock {
            running[attempt.jobId]?.let { attempts ->
                attempts.remove(attempt)
                if (attempts.isEmpty()) running.remove(attempt.jobId)
            }
        }
        attempt.finished.complete(Unit)
        Unit
    }

    /** Runs [write] unless the job was queued again since [attempt] began; returns null if it was. */
    suspend fun <T : Any> ifCurrent(attempt: Attempt, write: suspend () -> T?): T? = withContext(NonCancellable) {
        lock.withLock { if (attempt.current) write() else null }
    }

    /** Runs [reset] and, only if it queued the job again, detaches every attempt that is still stopping. */
    suspend fun supersede(jobId: String, reset: suspend () -> Int): Int = withContext(NonCancellable) {
        lock.withLock {
            reset().also { changed -> if (changed > 0) running[jobId]?.forEach { it.current = false } }
        }
    }
}
