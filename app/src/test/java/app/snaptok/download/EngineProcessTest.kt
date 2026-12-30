package app.snaptok.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import kotlin.concurrent.thread

class EngineProcessTest {
    @Test fun keepsTheExitStatusAndSeparatesBothStreams() {
        val result = runEngineProcess(ProcessBuilder("/bin/sh", "-c", "echo fixture; echo message >&2; exit 7")) { status, out, err ->
            Triple(status, out.collect(), err.collect())
        }
        assertEquals(Triple(7, "fixture\n", "message\n"), result)
    }

    @Test fun aHelperThatOutlivesItsLauncherCannotBlockTheRun() {
        val worker = thread {
            runCatching {
                runEngineProcess(ProcessBuilder("/bin/sh", "-c", "sleep 2 & exit 7"), drainMs = 200) { exitCode, _, _ -> exitCode }
            }
        }
        worker.join(15_000)
        assertFalse(worker.isAlive)
    }

}
