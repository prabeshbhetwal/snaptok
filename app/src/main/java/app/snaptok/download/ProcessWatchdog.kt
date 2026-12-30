package app.snaptok.download

import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Another attempt can help, and it resumes the partial files that this one left. */
internal class StalledEngineException : IOException("The download engine stopped responding.")

/** Ends an engine process that no longer does anything, and never waits for one without a limit. */
internal object ProcessWatchdog {
    /** Longer than several connection attempts at the longest socket timeout that the user can set. */
    const val STALL_MS = 5 * 60_000L
    const val SHUTDOWN_MS = 5_000L
    private const val POLL_MS = 1_000L

    /**
     * Returns the exit code. The process counts as stuck once [activity] has stayed equal for [stallMs].
     * It counts checks instead of time, so a phone that froze the whole app does not make the process look stuck.
     */
    fun await(process: Process, stallMs: Long = STALL_MS, pollMs: Long = POLL_MS, activity: () -> Any): Int {
        var seen = activity()
        var idleChecks = 0L
        while (!process.waitFor(pollMs, TimeUnit.MILLISECONDS)) {
            val current = activity()
            if (current != seen) {
                seen = current
                idleChecks = 0
            } else if (++idleChecks * pollMs >= stallMs) {
                throw StalledEngineException()
            }
        }
        return process.exitValue()
    }

    /** FFmpeg prints nothing while it merges or converts, but its output file grows. */
    fun stagedFiles(directory: File?): Any =
        directory?.listFiles().orEmpty().map { Triple(it.name, it.length(), it.lastModified()) }.toSet()

    /** Also safe in a cancelled thread: it waits for at most twice [graceMs] and keeps the interrupt for the caller. */
    fun stop(process: Process, graceMs: Long = SHUTDOWN_MS) {
        if (!process.isAlive) return
        // On SIGTERM the native launcher kills its whole process group, including FFmpeg and QuickJS.
        // SIGKILL would reach the launcher alone, so it is only the last resort.
        process.destroy()
        if (exitsWithin(process, graceMs)) return
        process.destroyForcibly()
        exitsWithin(process, graceMs)
    }

    private fun exitsWithin(process: Process, limitMs: Long): Boolean {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(limitMs)
        var interrupted = false
        var exited: Boolean? = null
        while (exited == null) {
            try {
                exited = process.waitFor(deadline - System.nanoTime(), TimeUnit.NANOSECONDS)
            } catch (_: InterruptedException) {
                interrupted = true
            }
        }
        if (interrupted) Thread.currentThread().interrupt()
        return exited == true
    }
}
