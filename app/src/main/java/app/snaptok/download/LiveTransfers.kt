package app.snaptok.download

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Live details by job id. Only the latest attempt of a job can change its entry, and only until that attempt ends. */
internal class LiveTransfers {
    private val current = HashMap<String, Attempt>()
    private val state = MutableStateFlow<Map<String, TransferDetails>>(emptyMap())
    val details: StateFlow<Map<String, TransferDetails>> = state.asStateFlow()

    fun begin(jobId: String, progress: (Int) -> Unit): Attempt = synchronized(current) {
        state.value -= jobId
        Attempt(jobId, progress).also { current[jobId] = it }
    }

    inner class Attempt internal constructor(private val jobId: String, private val progress: (Int) -> Unit) {
        fun reportPercent(value: Int) = report(TransferDetails(TransferPhase.DOWNLOADING, reportedPercent = value.coerceIn(0, 100)))

        /** Runs under the lock, so once [end] has returned nothing arrives any more, not even a line that was being read. */
        fun report(details: TransferDetails) {
            synchronized(current) {
                if (current[jobId] !== this) return
                state.value += jobId to details
                details.percent?.let(progress)
            }
        }

        /** Leaves the entry alone when a newer attempt owns it. */
        fun end() {
            synchronized(current) {
                if (current[jobId] !== this) return
                current.remove(jobId)
                state.value -= jobId
            }
        }
    }
}
