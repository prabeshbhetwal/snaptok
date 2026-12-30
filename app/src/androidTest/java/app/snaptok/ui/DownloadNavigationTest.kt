package app.snaptok.ui

import android.app.NotificationManager
import android.content.Intent
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import app.snaptok.SnapTokApplication
import app.snaptok.data.DownloadJob
import app.snaptok.data.JobStatus
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class DownloadNavigationTest {
    @Test fun notificationOpensItsJobAndReturnsToTheExistingLibrarySearch(): Unit = runBlocking {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val context = instrument.targetContext
        val device = UiDevice.getInstance(instrument)
        assertEquals("1", device.executeShellCommand("getprop ro.kernel.qemu").trim())
        val container = (context.applicationContext as SnapTokApplication).container
        val manager = context.getSystemService(NotificationManager::class.java)
        val previous = container.preferences.snapshot()
        val progressJob = DownloadJob(UUID.randomUUID().toString(), "https://www.tiktok.com/@test/video/1234567891",
            title = "Progress navigation fixture", status = JobStatus.DOWNLOADING, progress = 42, charging = true)
        val failedJob = DownloadJob(UUID.randomUUID().toString(), "https://www.tiktok.com/@test/video/1234567892",
            title = "Failed navigation fixture", status = JobStatus.FAILED, error = "The source is temporarily unavailable.")

        try {
            device.executeShellCommand("dumpsys battery unplug")
            device.executeShellCommand("dumpsys battery set status 3")
            assertTrue(container.dao.insert(progressJob) != -1L)
            assertTrue(container.dao.insert(failedJob) != -1L)
            device.executeShellCommand("pm grant ${context.packageName} android.permission.POST_NOTIFICATIONS")
            container.preferences.update { it.copy(notificationsEnabled = true, showErrors = true) }
            val progress = container.notifications.foreground(progressJob.id).notification.contentIntent
            container.notifications.failed(failedJob.id, failedJob.error!!)
            val failed = withTimeout(10_000) {
                val tag = "failed-${failedJob.id}"
                while (manager.activeNotifications.none { it.tag == tag }) delay(50)
                manager.activeNotifications.single { it.tag == tag }.notification.contentIntent
            }

            context.startActivity(Intent(context, MainActivity::class.java).putExtra("showLibrary", true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            val search = By.pkg(context.packageName).clazz("android.widget.EditText")
            val query = "No matching downloads here"
            val searchField = requireNotNull(device.wait(Until.findObject(search), 10_000))
            searchField.text = query
            assertTrue("Search result did not settle", device.wait(Until.hasObject(By.text("No matching downloads")), 10_000))
            val filter = By.desc("Show library filters")
            val label = requireNotNull(device.wait(Until.findObject(filter), 10_000)) { "Filter label missing" }
            val filterButton = generateSequence(label) { it.parent }.first { it.isClickable }
            assertTrue(filterButton.isEnabled)
            filterButton.click()
            assertTrue("Filters did not open", device.wait(Until.hasObject(By.desc("Hide library filters")), 10_000))
            requireNotNull(device.wait(Until.findObject(By.text("Saved")), 10_000)).click()
            val activeStatus = By.textStartsWith("Active (")
            val attentionStatus = By.textStartsWith("Needs attention (")
            requireNotNull(device.wait(Until.findObject(activeStatus), 10_000)).click()
            assertTrue(device.wait(Until.hasObject(By.text("Active downloads")), 10_000))
            assertTrue(device.wait(Until.hasObject(By.text(progressJob.title)), 10_000))
            requireNotNull(device.wait(Until.findObject(By.text("View download")), 10_000)).click()
            assertTrue(device.wait(Until.hasObject(By.text("Cancel download")), 10_000))
            device.pressBack()
            assertTrue(device.wait(Until.hasObject(By.text("Active downloads")), 10_000))
            device.pressBack()
            requireNotNull(device.wait(Until.findObject(attentionStatus), 10_000)).click()
            assertTrue(device.wait(Until.hasObject(By.text(failedJob.title)), 10_000))
            device.pressBack()
            assertTrue(device.wait(Until.hasObject(By.text(query)), 10_000))

            progress.send()
            assertTrue(device.wait(Until.hasObject(By.text(progressJob.title)), 10_000))
            assertTrue(device.hasObject(By.text("Download details")))
            assertFalse(device.hasObject(By.text(failedJob.title)))

            failed.send()
            assertTrue(device.wait(Until.hasObject(By.text(failedJob.title)), 10_000))
            assertTrue(device.hasObject(By.text("Retry")))
            assertFalse(device.hasObject(By.text(progressJob.title)))
            device.pressBack()
            assertTrue(device.wait(Until.hasObject(By.text(query)), 10_000))
            assertEquals(query, device.findObject(search).text)

            assertEquals(1, container.dao.removeFinished(failedJob.id))
            failed.send()
            assertTrue(device.wait(Until.hasObject(By.text("This download is no longer in Library.")), 10_000))
            assertEquals(query, device.findObject(search).text)
            assertFalse(device.hasObject(By.text("Download details")))
            requireNotNull(device.wait(Until.findObject(By.desc("Clear search")), 10_000)).click()
            assertTrue(device.wait(Until.gone(By.desc("Clear search")), 10_000))
            assertFalse(device.hasObject(By.text(progressJob.title)))
        } finally {
            try {
                container.queue.cancel(progressJob.id)
                container.dao.removeFinished(progressJob.id)
                container.dao.removeFinished(failedJob.id)
                manager.cancel("failed-${failedJob.id}", 0)
            } finally {
                try { container.preferences.update { previous } }
                finally { device.executeShellCommand("dumpsys battery reset") }
            }
        }
    }
}
