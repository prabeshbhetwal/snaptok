package app.snaptok.ui

import app.snaptok.download.EngineUpdateException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException

internal suspend fun engineUpdateFailure(update: suspend () -> Unit): String? = try {
    update()
    null
} catch (_: TimeoutCancellationException) {
    "The engine update timed out. Your current engine is still available."
} catch (error: CancellationException) {
    throw error
} catch (error: EngineUpdateException) {
    error.message + " Your current engine is still available."
} catch (_: Exception) {
    "Engine update failed. Your current engine is still available."
}
