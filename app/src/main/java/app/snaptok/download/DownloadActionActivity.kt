package app.snaptok.download

import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import app.snaptok.SnapTokApplication
import app.snaptok.data.JobStatus
import app.snaptok.ui.shareSaved
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Only immutable, app-created notification intents can reach this private activity. */
class DownloadActionActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val jobId = intent.data?.lastPathSegment
        val action = intent.action
        if (savedInstanceState != null || jobId.isNullOrEmpty()) {
            finish()
            return
        }
        val container = (application as SnapTokApplication).container
        lifecycleScope.launch {
            try {
                val applied = when (action) {
                    "share" -> {
                        val item = container.dao.get(jobId)
                        if (item?.status == JobStatus.SAVED && item.mediaUri != null && item.mediaUri == intent.getStringExtra("uri")) {
                            shareSaved(this@DownloadActionActivity, item)
                            true
                        } else false
                    }
                    "cancel", "retry" -> container.queue.notificationAction(jobId,
                        requireNotNull(intent.getStringExtra("workId")), retry = action == "retry")
                    else -> false
                }
                if (applied && action == "retry") container.notifications.clearFailure(jobId)
                if (!applied) toast("This download changed. Check it in Library.")
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                toast("Could not finish that action. Check the download in Library.")
            } finally {
                finish()
            }
        }
    }

    private fun toast(message: String) = Toast.makeText(applicationContext, message, Toast.LENGTH_SHORT).show()
}
