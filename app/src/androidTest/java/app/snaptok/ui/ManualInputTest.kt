package app.snaptok.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.view.accessibility.AccessibilityNodeInfo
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
    private val device = UiDevice.getInstance(instrumentation)
    private fun launchAndPaste(text: String) {
        context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        paste(text)
    }
    private val editor get() = By.pkg(context.packageName).clazz("android.widget.EditText")

    @Test fun launcherOpensLibraryAndProvidesAnExplicitSaveFlow() {
        context.startActivity(Intent(context, MainActivity::class.java)
            .setAction(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        val first = By.text("Save your first post")
        val filters = By.desc("Show library filters")
        assertTrue("Expected the Library home screen", device.wait(Until.hasObject(first), 4_000) || device.hasObject(filters))
        val empty = device.hasObject(first)
        (device.findObject(first) ?: device.findObject(By.text("Save"))).click()
        assertTrue(device.wait(Until.hasObject(By.desc("Paste & Save")), 10_000))
        assertTrue(device.hasObject(By.desc("Paste link")))
        assertTrue(device.hasObject(editor))
        if (empty) assertFalse(device.hasObject(By.text("Enable notifications")))
        device.pressBack()
        assertTrue(device.wait(Until.hasObject(if (empty) first else filters), 10_000))
    }

    private fun showEditor() {
        val list = UiSelector().packageName(context.packageName).scrollable(true)
        assertTrue(
            "Save form is not visible",
            device.wait(Until.hasObject(editor), 10_000) || UiScrollable(list).waitForExists(5_000)
        )
        if (UiScrollable(list).exists()) {
            UiScrollable(list).scrollToBeginning(8)
            device.waitForIdle()
        }
        assertTrue("Save editor is not visible", device.wait(Until.hasObject(editor), 5_000))
    }

    private fun setLink(text: String) {
        showEditor()
        requireNotNull(device.findObject(editor)).text = text
        assertTrue("The Save editor did not accept the edit", device.wait(Until.hasObject(editor.text(text)), 5_000))
    }

    private fun paste(text: String) {
        showEditor()
        val app = requireNotNull(instrumentation.uiAutomation.rootInActiveWindow)
        check(app.packageName.toString() == context.packageName)
        val label = requireNotNull(app.firstNode { it.contentDescription?.toString() == "Paste link" && it.isVisibleToUser })
        val canClick: (AccessibilityNodeInfo) -> Boolean = { it.isEnabled && it.isVisibleToUser && it.isClickable }
        val button = label.firstNode(canClick) ?: generateSequence(label.parent) { it.parent }.first(canClick)
        instrumentation.runOnMainSync {
            (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Test video link", text))
        }
        // Activate the real Paste button while System UI is displaying the test-generated clipboard preview.
        assertTrue("Paste action was rejected", button.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        assertTrue("The Save editor did not receive the pasted link", device.wait(Until.hasObject(editor.text(text)), 5_000))
    }

    private fun AccessibilityNodeInfo.firstNode(predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        if (predicate(this)) return this
        for (index in 0 until childCount) {
            getChild(index)?.firstNode(predicate)?.let { return it }
        }
        return null
    }
    @Test fun explicitPasteAndSuccessfulSubmissionClearTheField() = runBlocking {
        val container = (context.applicationContext as SnapTokApplication).container
        val options = container.preferences.snapshot().options
        val link = "https://www.tiktok.com/@snaptoktest/video/999999999999999999"
        container.dao.findUrl(link)?.let { old -> container.queue.cancel(old.id); container.dao.removeFinished(old.id) }
        val fixture = java.io.File(context.cacheDir, "manual-input-saved.mp4")
        instrumentation.context.assets.open("sample.mp4").use { input -> fixture.outputStream().use { input.copyTo(it) } }
        val job = DownloadJob(UUID.randomUUID().toString(), link, status = JobStatus.SAVED, mediaUri = android.net.Uri.fromFile(fixture).toString(),
            qualityHeight = options.qualityHeight, destinationTreeUri = options.destinationTreeUri, destinationLabel = options.destinationLabel,
            container = options.container, requestKey = app.snaptok.data.downloadRequestKey(link, options))
        container.dao.insert(job)
        try {
            launchAndPaste("https://www.tiktok.com/@snaptoktest/video/123456789")
            paste(link)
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
            assertTrue(device.wait(Until.hasObject(By.text("Save location")), 5_000))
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
        assertTrue(device.wait(Until.hasObject(By.textContains("Use a supported video")), 5_000))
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

            setLink(second)
            assertEquals("images", submitPhoto(second).photoMode)

            assertTrue(device.wait(Until.hasObject(By.pkg(context.packageName).text("Download post")), 5_000))
            setLink(first)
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
