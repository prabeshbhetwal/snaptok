package app.snaptok.ui

import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
import androidx.core.view.WindowCompat
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import app.snaptok.SnapTokApplication
import app.snaptok.data.DownloadJob
import app.snaptok.data.JobStatus
import app.snaptok.data.MediaOutput
import app.snaptok.data.encodeOutputs
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

class LibraryTrustTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val container get() = (context.applicationContext as SnapTokApplication).container

    private fun launch(configure: Intent.() -> Unit) = context.startActivity(
        Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK).apply(configure),
    )

    private fun find(selector: BySelector): UiObject2 =
        requireNotNull(device.wait(Until.findObject(selector), 10_000)) { "Missing $selector" }

    private fun assertShown(selector: BySelector) {
        assertTrue("Missing $selector", device.wait(Until.hasObject(selector), 10_000))
    }

    /** Compose may put a control's label on a child, so its disabled state can be on a parent. */
    private fun disabled(selector: BySelector) = generateSequence(find(selector)) { it.parent }.any { !it.isEnabled }

    private fun rotate(landscape: Boolean) {
        if (landscape) device.setOrientationLeft() else device.setOrientationNatural()
        val deadline = SystemClock.uptimeMillis() + 10_000
        while ((device.displayWidth > device.displayHeight) != landscape) {
            check(SystemClock.uptimeMillis() < deadline) { "The display did not rotate" }
            SystemClock.sleep(100)
        }
        device.waitForIdle()
    }

    private fun photo(name: String): File = File(context.cacheDir, name).also { file ->
        val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }
    }

    private fun outputs(files: List<File>) =
        encodeOutputs(files.map { MediaOutput(Uri.fromFile(it).toString(), "image/jpeg", it.name) })

    private fun deleteRow(id: String) =
        container.database.openHelper.writableDatabase.execSQL("DELETE FROM downloads WHERE id = ?", arrayOf(id))

    private val collectionField get() = By.pkg(context.packageName).clazz("android.widget.EditText").focusable(true)
        .hasDescendant(By.desc("Collection name"))

    @Test fun selectionStartsEmptyAndBulkCollectionNeedsAnExplicitChoice(): Unit = runBlocking {
        val previous = container.preferences.snapshot()
        val id = UUID.randomUUID().toString()
        val file = photo("selection-$id.jpg")
        val title = "Selection fixture"
        try {
            container.preferences.update { it.copy(grid = false) }
            container.dao.insert(DownloadJob(id, "https://www.tiktok.com/@trusttest/photo/999999999999999991",
                title = title, status = JobStatus.SAVED, collection = "Keep me", requestKey = "trust-$id",
                mediaUri = Uri.fromFile(file).toString(), outputsJson = outputs(listOf(file))))
            launch { putExtra("showLibrary", true) }
            assertShown(By.text(title))
            find(By.desc("Select items")).click()
            assertShown(By.text("0 selected"))
            val actions = listOf("Move selected to collection", "Favourite selected", "Share selected", "Delete selected")
            actions.forEach { assertTrue("$it is enabled with nothing selected", disabled(By.desc(it))) }

            find(By.text(title)).click()
            assertShown(By.text("1 selected"))
            actions.forEach { assertFalse("$it is disabled with an item selected", disabled(By.desc(it))) }
            find(By.text(title)).click()
            assertShown(By.text("0 selected"))
            find(By.text(title)).click()
            assertShown(By.text("1 selected"))

            find(By.desc("Move selected to collection")).click()
            assertShown(By.text("Move 1 item to collection"))
            assertTrue("An untouched dialog can be applied", disabled(By.text("Apply collection")))
            find(collectionField).text = "Shared"
            assertShown(By.text("Shared"))
            assertFalse(disabled(By.text("Apply collection")))

            rotate(landscape = true)
            assertShown(By.text("Move 1 item to collection"))
            assertShown(By.text("Shared"))
            rotate(landscape = false)
            assertShown(By.text("Move 1 item to collection"))
            assertShown(By.text("Shared"))
            assertEquals("Keep me", container.dao.get(id)!!.collection)

            find(By.text("Remove from collection")).click()
            assertTrue(device.wait(Until.gone(By.text("Shared")), 10_000))
            find(By.text("Apply collection")).click()
            withTimeout(10_000) { while (container.dao.get(id)!!.collection.isNotEmpty()) delay(50) }
        } finally {
            device.setOrientationNatural()
            device.unfreezeRotation()
            deleteRow(id)
            file.delete()
            container.preferences.update { previous }
        }
    }

    @Test fun failedResaveKeepsPhotosViewableAndOffersRetry(): Unit = runBlocking {
        assertEquals("1", device.executeShellCommand("getprop ro.kernel.qemu").trim())
        val id = UUID.randomUUID().toString()
        val files = listOf(photo("kept-$id-1.jpg"), photo("kept-$id-2.jpg"))
        val title = "Kept album fixture"
        val saved = outputs(files)
        try {
            device.executeShellCommand("dumpsys battery unplug")
            device.executeShellCommand("dumpsys battery set status 3")
            container.dao.insert(DownloadJob(id, "https://www.tiktok.com/@trusttest/photo/999999999999999992",
                title = title, status = JobStatus.FAILED, charging = true, requestKey = "trust-$id",
                error = "The source is temporarily unavailable. Try again later.", outputsJson = saved))
            launch { putExtra(EXTRA_DOWNLOAD_DETAILS_ID, id) }
            assertShown(By.text("Download details"))
            find(By.desc("Open photos $title")).click()
            assertShown(By.text("1 of 2"))
            find(By.text("Done")).click()
            assertTrue(device.wait(Until.gone(By.text("1 of 2")), 10_000))

            find(By.desc("Photo album actions · $title")).click()
            assertShown(By.text("Delete existing files…"))
            assertFalse(device.hasObject(By.text("Delete partial files…")))
            find(By.text("Delete existing files…")).click()
            assertShown(By.text("Delete existing files?"))
            rotate(landscape = true)
            assertShown(By.text("Delete existing files?"))
            rotate(landscape = false)
            assertShown(By.text("Delete existing files?"))
            find(By.text("Cancel")).click()
            assertTrue(device.wait(Until.gone(By.text("Delete existing files?")), 10_000))

            find(By.text("Retry")).click()
            withTimeout(10_000) { while (container.dao.get(id)!!.status != JobStatus.QUEUED) delay(50) }
            assertEquals(saved, container.dao.get(id)!!.outputsJson)
            assertTrue(files.all { it.isFile })
        } finally {
            device.setOrientationNatural()
            device.unfreezeRotation()
            container.queue.cancel(id)
            deleteRow(id)
            files.forEach { it.delete() }
            device.executeShellCommand("dumpsys battery reset")
        }
    }

    @Test fun backOnSaveLeavesTheAppWhenASettingsPageWasLeftOpen() {
        val link = "https://www.tiktok.com/@trusttest/video/999999999999999993"
        launch { putExtra(EXTRA_OPEN_FLOATING_SETTINGS, true) }
        assertShown(By.textStartsWith("Customise the Floating Save button"))
        context.startActivity(Intent(context, MainActivity::class.java).putExtra(EXTRA_COPIED_POST_LINK, link)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        assertShown(By.text(link))
        assertTrue(device.wait(Until.gone(By.textStartsWith("Customise the Floating Save button")), 10_000))
        device.pressBack()
        assertTrue("Back on Save did nothing", device.wait(Until.gone(By.pkg(context.packageName)), 10_000))
    }

    @Test fun closingThePlayerRestoresStatusBarIconsForLightAndDark(): Unit = runBlocking {
        val previous = container.preferences.snapshot()
        val id = UUID.randomUUID().toString()
        val file = File(context.cacheDir, "bars-$id.mp4")
        try {
            instrumentation.context.assets.open("sample.mp4").use { input -> file.outputStream().use { input.copyTo(it) } }
            container.dao.insert(DownloadJob(id, "https://www.tiktok.com/@trusttest/video/999999999999999994",
                title = "Bars fixture", status = JobStatus.SAVED, requestKey = "trust-$id",
                mediaUri = Uri.fromFile(file).toString()))
            for (theme in listOf("light", "dark")) {
                container.preferences.update { it.copy(theme = theme) }
                launch { putExtra(EXTRA_PLAY_DOWNLOAD_ID, id) }
                assertShown(By.text("Now playing"))
                awaitDarkBarIcons(false, "$theme theme, player open")
                find(By.text("Done")).click()
                assertTrue(device.wait(Until.gone(By.text("Now playing")), 10_000))
                awaitDarkBarIcons(theme == "light", "$theme theme, player closed")
            }
        } finally {
            deleteRow(id)
            file.delete()
            container.preferences.update { previous }
        }
    }

    private suspend fun awaitDarkBarIcons(expected: Boolean, state: String) {
        fun current(): Pair<Boolean, Boolean>? {
            var bars: Pair<Boolean, Boolean>? = null
            instrumentation.runOnMainSync {
                ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                    .filterIsInstance<MainActivity>().firstOrNull()?.window?.let { window ->
                        val controller = WindowCompat.getInsetsController(window, window.decorView)
                        bars = controller.isAppearanceLightStatusBars to controller.isAppearanceLightNavigationBars
                    }
            }
            return bars
        }
        val deadline = SystemClock.uptimeMillis() + 10_000
        while (current() != (expected to expected) && SystemClock.uptimeMillis() < deadline) delay(100)
        assertEquals("Dark system bar icons: $state", expected to expected, current())
    }
}
