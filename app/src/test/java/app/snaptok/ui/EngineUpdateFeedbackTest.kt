package app.snaptok.ui

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class EngineUpdateFeedbackTest {
    @Test fun showsAStatusMessageWhenTheEngineUpdateTimesOut() = runTest {
        val message = engineUpdateFailure {
            withTimeout(100) { awaitCancellation() }
        }
        assertEquals("The engine update timed out. Your current engine is still available.", message)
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
}
