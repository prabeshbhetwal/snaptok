package app.snaptok.download

import app.snaptok.core.FailurePolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class ProcessWatchdogTest {
    private val started = mutableListOf<Process>()
    private fun shell(script: String) = ProcessBuilder("/bin/sh", "-c", script).start().also(started::add)

    @After fun tearDown() = started.forEach { it.destroyForcibly() }

    @Test fun returnsTheExitCodeOfAProcessThatEnds() {
        assertEquals(3, ProcessWatchdog.await(shell("exit 3"), stallMs = 10_000, pollMs = 10) { 0 })
    }

    @Test fun aProcessWithoutActivityIsStuckAndCanBeRetried() {
        val process = shell("exec sleep 60")
        val error = assertThrows(StalledEngineException::class.java) { ProcessWatchdog.await(process, stallMs = 60, pollMs = 10) { 0 } }
        assertTrue(FailurePolicy.classify(error).retryable)
        ProcessWatchdog.stop(process)
        assertFalse(process.isAlive)
    }

    @Test fun activityKeepsASilentProcessRunning() {
        val process = shell("exec sleep 60")
        val checks = AtomicInteger()
        // Active for 20 checks, which is far beyond the limit of 3 idle ones, and then stuck.
        assertThrows(StalledEngineException::class.java) {
            ProcessWatchdog.await(process, stallMs = 30, pollMs = 10) { checks.incrementAndGet().coerceAtMost(20) }
        }
        assertEquals(23, checks.get())
    }

    @Test fun aGrowingFileCountsAsActivity() {
        val directory = File.createTempFile("staged-", "").apply { delete(); mkdirs() }
        try {
            val file = File(directory, "video.temp.mp4").apply { writeText("a") }
            val before = ProcessWatchdog.stagedFiles(directory)
            assertEquals(before, ProcessWatchdog.stagedFiles(directory))
            file.appendText("b")
            assertFalse(before == ProcessWatchdog.stagedFiles(directory))
            assertEquals(ProcessWatchdog.stagedFiles(null), ProcessWatchdog.stagedFiles(File(directory, "missing")))
        } finally { directory.deleteRecursively() }
    }

    @Test fun stoppingAsksFirstSoThatTheLauncherCanEndItsGroup() {
        val process = shell("trap 'exit 42' TERM; echo ready; while :; do sleep 0.05; done")
        assertEquals("ready", process.inputStream.bufferedReader().readLine())
        ProcessWatchdog.stop(process, graceMs = 10_000)
        assertEquals("SIGKILL would skip the handler", 42, process.exitValue())
    }

    @Test fun stoppingIsBoundedWhenTheProcessIgnoresTheRequest() {
        val process = shell("trap '' TERM; echo ready; while :; do sleep 0.05; done")
        assertEquals("ready", process.inputStream.bufferedReader().readLine())
        ProcessWatchdog.stop(process, graceMs = 200)
        assertTrue(process.waitFor(10, TimeUnit.SECONDS))
    }

    @Test fun aCancelledThreadStillStopsItsProcessAndStaysInterrupted() {
        val process = shell("exec sleep 60")
        var interrupted = false
        val worker = thread {
            try {
                ProcessWatchdog.await(process, stallMs = 60_000, pollMs = 1_000) { 0 }
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                ProcessWatchdog.stop(process)
                interrupted = Thread.currentThread().isInterrupted
            }
        }
        worker.interrupt()
        worker.join(20_000)
        assertFalse(worker.isAlive)
        assertFalse(process.isAlive)
        assertTrue(interrupted)
    }

    @Test fun closingAnOutputThatNeverEndsDoesNotWaitForIt() {
        val process = shell("exec sleep 60")
        val log = NativeExtractor.ProcessLog(process.inputStream)
        assertFalse(log.join(50))
        val closer = thread { log.close() }
        closer.join(10_000)
        assertFalse(closer.isAlive)
    }
}
