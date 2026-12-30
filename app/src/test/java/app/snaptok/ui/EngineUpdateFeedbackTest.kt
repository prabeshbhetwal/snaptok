package app.snaptok.ui

import app.snaptok.download.EnginePreparationException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Test
import java.io.IOException

class EngineUpdateFeedbackTest {
    @Test fun showsAStatusMessageWhenTheEngineUpdateTimesOut() = runTest {
        val message = engineUpdateFailure {
            withTimeout(100) { awaitCancellation() }
        }
        assertEquals("The engine update timed out. Check your connection and try again.", message)
    }

    @Test fun aPreparationFailureWithFullStorageAsksTheUserToFreeSpace() = runTest {
        val message = engineUpdateFailure {
            throw EnginePreparationException(IOException("Could not write engine", IOException("write failed: ENOSPC")))
        }
        assertEquals("Could not prepare the download engine. Free up device storage and try again.", message)
    }

    @Test fun aPreparationFailureReportsThatTheEngineCouldNotBePrepared() = runTest {
        val message = engineUpdateFailure {
            throw EnginePreparationException(IOException("Unable to read the bundled archive"))
        }
        assertEquals("Could not prepare the download engine. Restart SnapTok and try again.", message)
    }

    @Test fun propagatesCancellation() = runTest {
        val cancellation = CancellationException()
        try {
            engineUpdateFailure { throw cancellation }
            error("Expected cancellation")
        } catch (error: CancellationException) {
            assertSame(cancellation, error)
        }
    }

    @Test fun aTimeoutOfTheCallerDoesNotReturnAnEngineFailureMessage() = runTest {
        var returned = false
        try {
            withTimeout(100) {
                engineUpdateFailure { awaitCancellation() }
                returned = true
            }
        } catch (_: TimeoutCancellationException) {}
        assertFalse(returned)
    }
}
