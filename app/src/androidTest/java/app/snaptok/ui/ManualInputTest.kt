package app.snaptok.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiScrollable
import androidx.test.uiautomator.UiSelector
import androidx.test.uiautomator.Until
import app.snaptok.SnapTokApplication
import app.snaptok.data.DEFAULT_DESTINATION
import app.snaptok.data.DownloadJob
import app.snaptok.data.JobStatus
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class ManualInputTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val device get() = UiDevice.getInstance(instrumentation)
    private fun launchAndPaste(text: String) {
        context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        paste(text)
    }
    private fun paste(text: String) {
        val target = By.pkg(context.packageName).desc("Paste link")
        if (!device.wait(Until.hasObject(target), 2_000)) {
            for (attempt in 1..8) {
                if (device.hasObject(target)) break
                val list = device.wait(Until.findObject(By.pkg(context.packageName).scrollable(true)), 5_000)
                    ?: error("Save form is not visible")
                val bounds = list.visibleBounds
                val inset = bounds.height() / 6
                device.swipe(bounds.centerX(), bounds.top + inset, bounds.centerX(), bounds.bottom - inset, 50)
                device.waitForIdle()
            }
        }
        instrumentation.runOnMainSync {
            (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Test video link", text))
        }
        device.waitForIdle()
        val paste = device.wait(Until.findObject(target), 5_000) ?: error("Paste button missing")
        paste.click()
        // Android also shows the copied URL in its clipboard overlay. Only the app's editor proves Paste worked.
        val editor = By.pkg(context.packageName).clazz("android.widget.EditText").text(text)
        assertTrue("The Save editor did not receive the pasted link", device.wait(Until.hasObject(editor), 5_000))
    }
    @Test fun explicitPasteAndSuccessfulSubmissionClearTheField() = runBlocking {
        val container = (context.applicationContext as SnapTokApplication).container
        val options = container.preferences.snapshot().options
        val link = "https://www.tiktok.com/@snaptoktest/video/999999999999999999"
        container.dao.findUrl(link)?.let { old -> container.queue.cancel(old.id); container.dao.removeFinished(old.id) }
        val fixture = java.io.File(context.cacheDir, "manual-input-saved.mp4")
        instrumentation.context.assets.open("sample.mp4").use { input -> fixture.outputStream().use { input.copyTo(it) } }
        val job = DownloadJob(UUID.randomUUID().toString(), link, status = JobStatus.SAVED, mediaUri = android.net.Uri.fromFile(fixture).toString(),
            qualityHeight = options.qualityHeight, destinationTreeUri = options.destinationTreeUri, destinationLabel = options.destinationLabel)
        container.dao.insert(job)
        try {
            launchAndPaste(link)
            device.findObject(By.text("Download post")).click()
            assertTrue("Accepted input should clear", device.wait(Until.gone(By.text(link)), 5_000))
        } finally {
            container.queue.cancel(job.id)
            container.database.openHelper.writableDatabase.execSQL("DELETE FROM downloads WHERE id = ?", arrayOf(job.id))
            fixture.delete()
        }
    }
    @Test fun editingTheDisplayedPlatformFolderKeepsTheEnteredLink(): Unit = runBlocking {
        val preferences = (context.applicationContext as SnapTokApplication).container.preferences
        val previous = preferences.platformPresets.value["TikTok"]
        val link = "https://www.tiktok.com/@snaptoktest/video/999999999999999998"
        val folder = "Folder · Save flow fixture"
        try {
            preferences.updatePlatform("TikTok") { it.copy(destinationTreeUri = "content://test/tree/fixture", destinationLabel = folder) }
            launchAndPaste(link)
            requireNotNull(device.wait(Until.findObject(By.textContains(folder)), 5_000)).click()
            assertTrue(device.wait(Until.hasObject(By.text("TikTok defaults")), 5_000))
            requireNotNull(device.wait(Until.findObject(By.text("Done")), 5_000)).click()
            assertTrue(device.wait(Until.hasObject(By.text("Download settings")), 5_000))
            requireNotNull(device.wait(Until.findObject(By.text("Save")), 5_000)).click()
            assertTrue(device.wait(Until.hasObject(By.text(link)), 5_000))
        } finally {
            if (previous == null) preferences.savePlatform("TikTok", false)
            else preferences.updatePlatform("TikTok") { previous }
        }
    }
    @Test fun rejectedInputStaysAvailableForCorrection() {
        launchAndPaste("not a video link")
        device.findObject(By.text("Download post")).click()
        assertTrue(device.wait(Until.hasObject(By.textContains("Use a supported video-post link")), 5_000))
        assertNotNull(device.findObject(By.text("not a video link")))
    }

    @Test fun photoChoiceOnlyAppliesToTheManuallySelectedPost(): Unit = runBlocking {
        assertEquals("1", device.executeShellCommand("getprop ro.kernel.qemu").trim())
        val container = (context.applicationContext as SnapTokApplication).container
        val previous = container.preferences.snapshot()
        val id = kotlin.random.Random.nextLong(100_000_000_000_000_000L, 999_999_999_999_999_999L)
        val first = "https://www.tiktok.com/@snaptoktest/photo/$id"
        val second = "https://www.tiktok.com/@snaptoktest/photo/${id + 1}"

        fun chooseSlideshow() {
            UiScrollable(UiSelector().packageName(context.packageName).scrollable(true))
                .scrollIntoView(UiSelector().text("Slideshow"))
            requireNotNull(device.wait(Until.findObject(By.text("Slideshow")), 5_000)).click()
        }
        suspend fun submitPhoto(link: String): DownloadJob {
            requireNotNull(device.wait(Until.findObject(By.pkg(context.packageName).text("Download post")), 5_000)).click()
            return withTimeout(5_000) {
                var job = container.dao.findUrl(link)
                while (job == null) {
                    delay(50)
                    job = container.dao.findUrl(link)
                }
                job
            }
        }

        try {
            device.executeShellCommand("dumpsys battery unplug")
            device.executeShellCommand("dumpsys battery set status 3")
            container.preferences.update {
                it.copy(options = it.options.copy(
                    charging = true, photoMode = "images", destinationTreeUri = null, destinationLabel = DEFAULT_DESTINATION
                ))
            }

            launchAndPaste(first)
            assertTrue(device.wait(Until.hasObject(By.textContains("Gallery · Pictures/SnapTok")), 5_000))
            requireNotNull(device.wait(Until.findObject(By.text("Options")), 5_000)).click()
            chooseSlideshow()
            assertEquals("images", container.preferences.snapshot().options.photoMode)

            paste(second)
            assertEquals("images", submitPhoto(second).photoMode)

            paste(first)
            chooseSlideshow()
            val customised = submitPhoto(first)
            assertEquals("slideshow", customised.photoMode)
            assertTrue(customised.charging)
            assertEquals("images", container.preferences.snapshot().options.photoMode)
        } finally {
            try {
                listOf(first, second).forEach { link ->
                    container.dao.findUrl(link)?.let { job ->
                        container.queue.cancel(job.id)
                        container.dao.removeFinished(job.id)
                    }
                }
            } finally {
                try { container.preferences.update { previous } }
                finally { device.executeShellCommand("dumpsys battery reset") }
            }
        }
    }
}
