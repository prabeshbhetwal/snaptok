package app.snaptok.ui

import app.snaptok.download.EnginePreparationException
import app.snaptok.download.EngineUpdateException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal suspend fun engineUpdateFailure(
    onSuccess: suspend () -> Unit = {},
    update: suspend () -> Unit,
): String? = try {
    update()
    onSuccess()
    null
} catch (_: TimeoutCancellationException) {
    currentCoroutineContext().ensureActive()
    "The engine update timed out. Check your connection and try again."
} catch (error: CancellationException) {
    throw error
} catch (error: EnginePreparationException) {
    error.message
} catch (error: EngineUpdateException) {
    error.message + " Your current engine is still available."
} catch (_: Exception) {
    "Engine update failed. Try again."
}
