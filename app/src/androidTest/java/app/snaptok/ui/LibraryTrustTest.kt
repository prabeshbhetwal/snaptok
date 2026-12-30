package app.snaptok.ui

import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Point
import android.graphics.Rect
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.view.WindowCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.allViews
import androidx.media3.ui.PlayerView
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
import app.snaptok.download.DownloadedVideo
import app.snaptok.download.GalleryPublisher
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID
import kotlin.math.roundToLong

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

    private fun outputs(files: List<File>, unfinished: Boolean = false) =
        encodeOutputs(files.map { MediaOutput(Uri.fromFile(it).toString(), "image/jpeg", it.name, unfinished) })

    /** Deletion only works on files the app published, so tests that confirm one need a real gallery file. */
    private suspend fun publishPhoto(id: String): String {
        val file = photo("publish-$id.jpg")
        return try {
            GalleryPublisher(context).publish(DownloadJob(id, "https://www.tiktok.com/@trusttest/photo/999999999999999980"),
                DownloadedVideo(file, "Fixture", photo = true))
        } finally {
            file.delete()
        }
    }

    private fun published(uri: String, label: String = "Fixture") = encodeOutputs(listOf(MediaOutput(uri, "image/jpeg", label)))

    private fun opens(uri: String) =
        runCatching { context.contentResolver.openFileDescriptor(Uri.parse(uri), "r")?.use { true } }.getOrNull() == true

    private fun removePublished(uri: String?) {
        if (uri != null) runCatching { context.contentResolver.delete(Uri.parse(uri), null, null) }
    }

    private fun dismissNotice(text: String) {
        assertShown(By.text(text))
        find(By.text("OK")).click()
        assertTrue(device.wait(Until.gone(By.text(text)), 10_000))
    }

    private fun startSelecting() {
        find(By.desc("Select items")).click()
        // The selection bar replaces the header, so wait for it before looking up items to tap.
        assertShown(By.text("0 selected"))
    }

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
            startSelecting()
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

    @Test fun albumOfVideosIsNotShownAsItsFirstVideo(): Unit = runBlocking {
        val id = UUID.randomUUID().toString()
        val title = "Video album fixture"
        val files = (1..2).map { File(context.cacheDir, "video-album-$id-$it.mp4") }
        try {
            for (file in files) {
                instrumentation.context.assets.open("sample.mp4").use { input -> file.outputStream().use { input.copyTo(it) } }
            }
            container.dao.insert(DownloadJob(id, "https://www.instagram.com/p/SnapTokVideoAlbum/", title = title,
                status = JobStatus.SAVED, requestKey = "trust-$id", mediaUri = Uri.fromFile(files[0]).toString(),
                outputsJson = encodeOutputs(files.mapIndexed { index, file ->
                    MediaOutput(Uri.fromFile(file).toString(), "video/mp4", if (index == 0) "2 items · $title" else "2/2 · $title")
                })))
            launch { putExtra(EXTRA_DOWNLOAD_DETAILS_ID, id) }
            assertShown(By.text("Download details"))
            assertShown(By.text("Saved · 2 videos"))
            assertShown(By.text("Share album"))
            find(By.desc("Open album $title")).click()
            assertShown(By.desc("Play video 1 of 2"))
            find(By.text("Next")).click()
            assertShown(By.desc("Play video 2 of 2"))
            find(By.text("Done")).click()
            assertTrue(device.wait(Until.gone(By.text("2 of 2")), 10_000))

            find(By.desc("Album actions · $title")).click()
            assertShown(By.text("Delete file…"))
            assertFalse("Trimming would only reach the first video", device.hasObject(By.text("Trim / export audio")))
        } finally {
            deleteRow(id)
            files.forEach { it.delete() }
        }
    }

    @Test fun trimHandlesExposeExactAccessibleTimesAndCanBeAdjusted(): Unit = runBlocking {
        val id = UUID.randomUUID().toString()
        val title = "Trim fixture"
        val file = File(context.cacheDir, "trim-$id.mp4")
        val setProgress = AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id
        fun findHandle(label: String, node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (node == null || node.contentDescription?.toString() == label) return node
            return (0 until node.childCount).firstNotNullOfOrNull { findHandle(label, node.getChild(it)) }
        }
        fun handle(label: String): AccessibilityNodeInfo {
            assertShown(By.desc(label))
            return requireNotNull(findHandle(label, instrumentation.uiAutomation.rootInActiveWindow))
        }
        suspend fun assertTime(label: String, expected: String) {
            val deadline = SystemClock.elapsedRealtime() + 10_000
            while (true) {
                val actual = AccessibilityNodeInfoCompat.wrap(handle(label)).stateDescription?.toString()
                if (actual == expected) return
                if (SystemClock.elapsedRealtime() >= deadline) fail("$label expected $expected, reported $actual")
                delay(50)
            }
        }
        fun adjust(label: String, fraction: Float) {
            val node = handle(label)
            assertTrue(node.actionList.any { it.id == setProgress })
            assertTrue(node.performAction(setProgress, Bundle().apply {
                putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, fraction)
            }))
        }

        try {
            instrumentation.context.assets.open("sample.mp4").use { input -> file.outputStream().use { input.copyTo(it) } }
            val duration = readSavedMedia(context, Uri.fromFile(file)).durationMs
            assertTrue("Expected a one-second fixture, found $duration ms", duration in 950L..1100L)
            val quarter = formatTrimTime((duration * 0.25).roundToLong())
            val threeQuarters = formatTrimTime((duration * 0.75).roundToLong())
            container.dao.insert(DownloadJob(id, "https://www.tiktok.com/@trusttest/video/999999999999999976",
                title = title, status = JobStatus.SAVED, requestKey = "trust-$id", mediaUri = Uri.fromFile(file).toString()))
            launch { putExtra(EXTRA_DOWNLOAD_DETAILS_ID, id) }
            find(By.desc("Video actions · $title")).click()
            find(By.text("Trim / export audio")).click()
            assertTime("Trim start", "0:00")
            adjust("Trim start", 0.25f)
            assertTime("Trim start", quarter)
            adjust("Trim end", 0.75f)
            assertTime("Trim end", threeQuarters)
            assertTime("Trim start", quarter)
        } finally {
            deleteRow(id)
            file.delete()
        }
    }

    @Test fun failedExportDescribesUnflaggedOutputAsPartial(): Unit = runBlocking {
        val id = UUID.randomUUID().toString()
        try {
            container.dao.insert(DownloadJob(id, "https://www.tiktok.com/@trusttest/video/999999999999999975",
                title = "Export fixture", status = JobStatus.FAILED, requestKey = "export:$id",
                mediaUri = "content://snaptok.fixture/$id", audioOnly = true))
            launch { putExtra(EXTRA_DOWNLOAD_DETAILS_ID, id) }
            assertShown(By.text("1 partial file"))
            assertShown(By.text("Delete partial files…"))
        } finally {
            deleteRow(id)
        }
    }

    @Test fun savedEntryLeftWithoutMediaIsNotPlayableButCanBeDeleted(): Unit = runBlocking {
        val id = UUID.randomUUID().toString()
        val title = "Subtitle only fixture"
        val file = File(context.cacheDir, "subtitle-$id.srt").apply { writeText("1\n00:00:00,000 --> 00:00:01,000\nHello\n") }
        var uri: String? = null
        try {
            uri = GalleryPublisher(context).publish(DownloadJob(id, "https://www.tiktok.com/@trusttest/video/999999999999999977"),
                DownloadedVideo(file, "Fixture", subtitle = true))
            container.dao.insert(DownloadJob(id, "https://www.tiktok.com/@trusttest/video/999999999999999977", title = title,
                status = JobStatus.SAVED, requestKey = "trust-$id", mediaUri = null,
                outputsJson = encodeOutputs(listOf(MediaOutput(uri, "application/x-subrip", "$title (SRT)")))))
            launch { putExtra(EXTRA_DOWNLOAD_DETAILS_ID, id) }
            assertShown(By.text("Download details"))
            assertShown(By.text(title))
            assertFalse(device.hasObject(By.desc("Play $title")))
            find(By.desc("Video actions · $title")).click()
            assertShown(By.text("Delete file…"))
            assertFalse(device.hasObject(By.text("Trim / export audio")))
            find(By.text("Delete file…")).click()
            assertShown(By.text("Delete saved file?"))
            find(By.text("Delete file")).click()
            withTimeout(10_000) { while (container.dao.get(id) != null) delay(50) }
            assertFalse("The subtitle was not deleted", opens(uri))
        } finally {
            deleteRow(id)
            removePublished(uri)
            file.delete()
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
            // The image description only exists once its bitmap has decoded.
            assertShown(By.desc("Photo 1 of 2"))
            find(By.text("Next")).click()
            assertShown(By.text("2 of 2"))
            assertShown(By.desc("Photo 2 of 2"))
            assertFalse(device.hasObject(By.textStartsWith("Image unavailable")))
            find(By.text("Previous")).click()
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

    @Test fun itemsThatLeaveTheListAreNoLongerSelectedOrDeletable(): Unit = runBlocking {
        val previous = container.preferences.snapshot()
        val saved = UUID.randomUUID().toString()
        val failed = UUID.randomUUID().toString()
        val file = photo("hidden-$saved.jpg")
        try {
            container.preferences.update { it.copy(grid = false) }
            container.dao.insert(DownloadJob(failed, "https://www.tiktok.com/@trusttest/video/999999999999999995",
                title = "Attention fixture", status = JobStatus.FAILED, favourite = true, requestKey = "trust-$failed",
                error = "The source is temporarily unavailable. Try again later."))
            container.dao.insert(DownloadJob(saved, "https://www.tiktok.com/@trusttest/photo/999999999999999996",
                title = "Favourite fixture", status = JobStatus.SAVED, favourite = true, requestKey = "trust-$saved",
                createdAt = System.currentTimeMillis() + 1_000,
                mediaUri = Uri.fromFile(file).toString(), outputsJson = outputs(listOf(file))))
            launch { putExtra("showLibrary", true) }
            find(By.desc("Show library filters")).click()
            find(By.text("Favourites")).click()
            startSelecting()
            find(By.text("Favourite fixture")).click()
            assertShown(By.text("1 selected"))
            find(By.desc("Delete selected")).click()
            assertShown(By.text("Delete 1 selected item?"))

            container.dao.favourite(saved, false)
            assertTrue("The prompt outlived its target", device.wait(Until.gone(By.text("Delete 1 selected item?")), 10_000))
            dismissNotice("The downloads to delete changed, so nothing was deleted. Check them and try again.")
            assertShown(By.text("0 selected"))
            assertTrue(disabled(By.desc("Delete selected")))
            assertNotNull(container.dao.get(saved))
            find(By.text("Done")).click()
            assertShown(By.desc("Select items"))

            find(By.textStartsWith("Needs attention (")).click()
            // Both lists show this item, so wait until the queue has replaced the Library.
            assertShown(By.text("Back to Library"))
            find(By.text("Attention fixture")).longClick()
            assertShown(By.desc("Selected"))
            device.pressBack()
            assertTrue(device.wait(Until.gone(By.text("Back to Library")), 10_000))
            assertShown(By.desc("Select items"))
            assertFalse(device.hasObject(By.desc("Selected")))
        } finally {
            deleteRow(saved)
            deleteRow(failed)
            file.delete()
            container.preferences.update { previous }
        }
    }

    @Test fun downloadFinishingBehindTheDeletePromptIsKept(): Unit = runBlocking {
        val previous = container.preferences.snapshot()
        val saved = UUID.randomUUID().toString()
        val finishing = UUID.randomUUID().toString()
        var savedUri: String? = null
        var finishedUri: String? = null
        try {
            container.preferences.update { it.copy(grid = true) }
            val confirmed = publishPhoto(saved).also { savedUri = it }
            val finished = publishPhoto(finishing).also { finishedUri = it }
            container.dao.insert(DownloadJob(saved, "https://www.tiktok.com/@trusttest/photo/999999999999999997",
                title = "Prompt fixture", status = JobStatus.SAVED, requestKey = "trust-$saved",
                mediaUri = confirmed, outputsJson = published(confirmed)))
            container.dao.insert(DownloadJob(finishing, "https://www.tiktok.com/@trusttest/photo/999999999999999998",
                title = "Finishing fixture", status = JobStatus.SAVING, charging = true, requestKey = "trust-$finishing"))
            launch { putExtra("showLibrary", true) }
            startSelecting()
            find(By.text("Prompt fixture")).click()
            assertShown(By.text("1 selected"))
            find(By.text("Finishing fixture")).click()
            assertShown(By.text("2 selected"))
            find(By.desc("Delete selected")).click()
            assertShown(By.text("Delete 1 selected item?"))

            assertEquals(1, container.dao.savedOutputs(finishing, "Finishing fixture", finished, published(finished), "Gallery"))
            rotate(landscape = true)
            assertShown(By.text("Delete 1 selected item?"))
            rotate(landscape = false)
            assertShown(By.text("Delete 1 selected item?"))
            find(By.text("Delete 1")).click()
            withTimeout(10_000) { while (container.dao.get(saved) != null) delay(50) }
            assertShown(By.desc("Select items"))
            assertFalse("The confirmed file was not deleted", opens(confirmed))
            assertEquals(JobStatus.SAVED, container.dao.get(finishing)?.status)
            assertTrue("A file that was not confirmed was deleted", opens(finished))
        } finally {
            device.setOrientationNatural()
            device.unfreezeRotation()
            deleteRow(saved)
            deleteRow(finishing)
            removePublished(savedUri)
            removePublished(finishedUri)
            container.preferences.update { previous }
        }
    }

    @Test fun gridShowsTheMainRecoveryActionForItemsWithFiles(): Unit = runBlocking {
        assertEquals("1", device.executeShellCommand("getprop ro.kernel.qemu").trim())
        val previous = container.preferences.snapshot()
        val kept = UUID.randomUUID().toString()
        val incomplete = UUID.randomUUID().toString()
        val unrelated = UUID.randomUUID().toString()
        val keptTitle = "Kept grid fixture"
        val partialTitle = "Partial grid fixture"
        val files = listOf(photo("grid-$kept.jpg"), photo("grid-$kept-new.jpg"), photo("grid-$incomplete.jpg"))
        val soon = System.currentTimeMillis() + 1_000
        try {
            device.executeShellCommand("dumpsys battery unplug")
            device.executeShellCommand("dumpsys battery set status 3")
            container.preferences.update { it.copy(grid = true) }
            container.dao.insert(DownloadJob(kept, "https://www.tiktok.com/@trusttest/photo/999999999999999981",
                title = keptTitle, status = JobStatus.FAILED,
                error = "The download failed and some new files could not be removed. Your earlier files were kept. Restore folder access, then retry.",
                charging = true, requestKey = "trust-$kept",
                createdAt = soon, outputsJson = encodeOutputs(files.take(2).mapIndexed { index, file ->
                    MediaOutput(Uri.fromFile(file).toString(), "image/jpeg", file.name, unfinished = index == 1)
                })))
            // Another visible download can legitimately have its own Retry button.
            container.dao.insert(DownloadJob(unrelated, "https://www.tiktok.com/@trusttest/photo/999999999999999972",
                title = "Other grid fixture", status = JobStatus.FAILED, charging = true, requestKey = "trust-$unrelated",
                createdAt = soon - 1, error = "The source is temporarily unavailable."))
            container.dao.insert(DownloadJob(incomplete, "https://www.tiktok.com/@trusttest/photo/999999999999999982",
                title = partialTitle, status = JobStatus.FAILED, charging = true, requestKey = "trust-$incomplete",
                createdAt = soon - 2, outputsJson = outputs(files.drop(2), unfinished = true),
                error = "The download failed and some published files could not be removed. Restore folder access, then choose Delete partial files."))
            launch { putExtra("showLibrary", true) }
            assertShown(By.text(keptTitle))
            // A clipped button is already in the accessibility tree. Bring its whole touch
            // target into the grid before tapping, including on shorter displays.
            fun action(title: String, label: String, down: Boolean = true): UiObject2 {
                // The overflow label stays beside the action even when the title scrolls offscreen.
                val row = By.clickable(true).hasDescendant(By.descEndsWith("actions · $title"))
                    .hasDescendant(By.text(label))
                val minimum = 36 * context.resources.displayMetrics.density
                var previous: Rect? = null
                repeat(16) {
                    device.waitForIdle()
                    val card = device.findObject(row)
                    val button = generateSequence(card?.findObject(By.text(label))) { it.parent }
                        .firstOrNull { it.isClickable }
                    val bounds = button?.visibleBounds
                    if (card != null && button != null && bounds != null && bounds.height() >= minimum) {
                        // Accessibility can go idle before the grid stops moving. Re-find the same button at rest.
                        if (bounds != previous) {
                            previous = bounds
                            SystemClock.sleep(150)
                            return@repeat
                        }
                        assertTrue(button.isEnabled)
                        assertEquals("Retry actions on $title", if (label == "Retry") 1 else 0,
                            card.findObjects(By.text("Retry")).size)
                        return button
                    }
                    val x = device.displayWidth / 2
                    val y = device.displayHeight / 2
                    previous = null
                    val end = Point(x, y + (if (down) -1 else 1) * y / 3)
                    // Hold at the end of the drag so lifting does not fling the list past the next card.
                    device.swipe(arrayOf(Point(x, y), end, end), 60)
                }
                error("Could not bring $label on $title into view")
            }
            action(keptTitle, "Retry")
            action(partialTitle, "Delete partial files…").click()
            assertShown(By.text("Delete partial files?"))
            find(By.text("Cancel")).click()
            assertTrue(device.wait(Until.gone(By.text("Delete partial files?")), 10_000))

            // An entry with no files offers the action its error needs, as it does in the list.
            container.dao.outputs(incomplete, "[]")
            container.dao.failed(incomplete, JobStatus.FAILED, "Folder access was revoked. Choose the folder again in Settings, then retry.")
            assertShown(By.text("Change folder"))
            action(partialTitle, "Change folder").click()
            assertShown(By.text("Change save location"))
            find(By.text("Cancel")).click()
            assertTrue(device.wait(Until.gone(By.text("Change save location")), 10_000))

            action(keptTitle, "Retry", down = false).click()
            withTimeout(10_000) { while (container.dao.get(kept)!!.status != JobStatus.QUEUED) delay(50) }
            assertEquals(JobStatus.FAILED, container.dao.get(incomplete)!!.status)
            assertEquals(JobStatus.FAILED, container.dao.get(unrelated)!!.status)
            assertTrue(files.all { it.isFile })
        } finally {
            container.queue.cancel(kept)
            container.queue.cancel(unrelated)
            deleteRow(kept)
            deleteRow(incomplete)
            deleteRow(unrelated)
            files.forEach { it.delete() }
            container.preferences.update { previous }
            device.executeShellCommand("dumpsys battery reset")
        }
    }

    @Test fun singleDeletePromptOnlyCoversWhatItShowed(): Unit = runBlocking {
        val previous = container.preferences.snapshot()
        val id = UUID.randomUUID().toString()
        val uris = mutableListOf<String>()
        val prompt = By.text("Delete saved file?")
        fun openPrompt() {
            find(By.desc("Photo album actions · Single fixture")).click()
            assertShown(By.text("Share saved file"))
            find(By.text("Delete file…")).click()
            assertShown(prompt)
        }
        try {
            repeat(2) { uris += publishPhoto("$id-$it") }
            container.preferences.update { it.copy(grid = false) }
            container.dao.insert(DownloadJob(id, "https://www.tiktok.com/@trusttest/photo/999999999999999983",
                title = "Single fixture", status = JobStatus.SAVED, requestKey = "trust-$id",
                createdAt = System.currentTimeMillis() + 1_000,
                mediaUri = uris[0], outputsJson = published(uris[0])))
            launch { putExtra("showLibrary", true) }
            openPrompt()
            rotate(landscape = true)
            assertShown(prompt)
            container.dao.outputs(id, published(uris[1]))
            assertTrue("The prompt outlived its files", device.wait(Until.gone(prompt), 10_000))
            val promptChanged = "The downloads to delete changed, so nothing was deleted. Check them and try again."
            assertShown(By.text(promptChanged))
            rotate(landscape = false)
            dismissNotice(promptChanged)
            assertShown(By.text("Single fixture"))
            assertFalse(device.hasObject(prompt))

            openPrompt()
            container.publication.lock()
            try {
                find(By.text("Delete file")).click()
                assertTrue(device.wait(Until.gone(prompt), 10_000))
                container.dao.failed(id, JobStatus.FAILED, "Interrupted")
            } finally {
                container.publication.unlock()
            }
            // The delete takes the lock before this does, so the lock is free again only once it has finished.
            container.publication.withLock { }
            assertEquals(JobStatus.FAILED, container.dao.get(id)?.status)
            assertEquals(published(uris[1]), container.dao.get(id)?.outputsJson)
            assertTrue("A file was deleted after its download changed", uris.all(::opens))
            // Checked on its own; the notice stays until it is dismissed.
            dismissNotice("This download changed, so nothing was deleted. Check it and try again.")

            // Without a change the same confirmation does delete, so the checks above are not vacuous.
            find(By.desc("Photo album actions · Single fixture")).click()
            find(By.text("Delete existing files…")).click()
            find(By.text("Delete file")).click()
            withTimeout(10_000) { while (container.dao.get(id) != null) delay(50) }
            assertFalse(opens(uris[1]))
            assertTrue(opens(uris[0]))
        } finally {
            device.setOrientationNatural()
            device.unfreezeRotation()
            deleteRow(id)
            uris.forEach(::removePublished)
            container.preferences.update { previous }
        }
    }

    @Test fun deletingPartialFilesKeepsOriginalsAndFilesOtherEntriesUse(): Unit = runBlocking {
        val previous = container.preferences.snapshot()
        val id = UUID.randomUUID().toString()
        val sharing = UUID.randomUUID().toString()
        val uris = mutableListOf<String>()
        val title = "Mixed fixture"
        val prompt = By.text("Delete partial files?")
        fun openMenu() = find(By.desc("Photo album actions · $title")).click()
        try {
            repeat(3) { uris += publishPhoto("$id-$it") }
            val (kept, partial, shared) = uris
            container.preferences.update { it.copy(grid = false) }
            container.dao.insert(DownloadJob(sharing, "https://www.tiktok.com/@trusttest/photo/999999999999999978",
                title = "Sharing fixture", status = JobStatus.SAVED, requestKey = "trust-$sharing",
                mediaUri = shared, outputsJson = published(shared)))
            container.dao.insert(DownloadJob(id, "https://www.tiktok.com/@trusttest/photo/999999999999999979",
                title = title, status = JobStatus.FAILED, requestKey = "trust-$id",
                error = "The download failed and some new files could not be removed. Your earlier files were kept. Restore folder access, then retry.",
                outputsJson = encodeOutputs(listOf(MediaOutput(kept, "image/jpeg", "Kept"),
                    MediaOutput(partial, "image/jpeg", "Partial", unfinished = true), MediaOutput(shared, "image/jpeg", "Shared", unfinished = true)))))
            launch { putExtra(EXTRA_DOWNLOAD_DETAILS_ID, id) }
            assertShown(By.text("Download details"))
            assertShown(By.text("Retry"))
            assertFalse("Kept files lead with deletion", device.hasObject(By.text("Delete partial files…")))
            openMenu()
            find(By.text("Delete partial files…")).click()
            assertShown(prompt)
            assertShown(By.textStartsWith("This deletes only 2 files left by the unfinished download."))
            find(By.text("Delete files")).click()
            assertTrue(device.wait(Until.gone(prompt), 10_000))

            withTimeout(10_000) { while (container.dao.get(id)?.outputsJson != published(kept, "Kept")) delay(50) }
            assertFalse("The partial file was not deleted", opens(partial))
            assertTrue("A kept original was deleted", opens(kept))
            assertTrue("A file another entry uses was deleted", opens(shared))
            assertEquals(JobStatus.FAILED, container.dao.get(id)?.status)
            assertEquals(published(shared), container.dao.get(sharing)?.outputsJson)
            assertShown(By.text("The download failed. Your earlier files were kept. Retry to download it again."))
            assertShown(By.text("Retry"))
            openMenu()
            assertShown(By.text("Delete existing files…"))
            assertFalse(device.hasObject(By.text("Delete partial files…")))
        } finally {
            deleteRow(id)
            deleteRow(sharing)
            uris.forEach(::removePublished)
            container.preferences.update { previous }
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
            for ((theme, systemBack) in listOf("light" to false, "light" to true, "dark" to false, "dark" to true)) {
                container.preferences.update { it.copy(theme = theme) }
                launch { putExtra(EXTRA_PLAY_DOWNLOAD_ID, id) }
                assertShown(By.text("Now playing"))
                awaitDarkBarIcons(false, "$theme theme, player open", playerOpen = true)
                if (systemBack) device.pressBack() else find(By.text("Done")).click()
                assertTrue(device.wait(Until.gone(By.text("Now playing")), 10_000))
                assertShown(By.pkg(context.packageName))
                awaitDarkBarIcons(theme == "light", "$theme theme, player closed")
            }
        } finally {
            deleteRow(id)
            file.delete()
            container.preferences.update { previous }
        }
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    @Test fun videoOnlyEntersPictureInPictureFromItsExplicitControl(): Unit = runBlocking {
        val id = UUID.randomUUID().toString()
        val file = File(context.cacheDir, "pip-$id.mp4")
        var activity: PlayerActivity? = null
        fun <T> onMain(read: () -> T): T {
            var value: Result<T>? = null
            instrumentation.runOnMainSync { value = runCatching(read) }
            return checkNotNull(value).getOrThrow()
        }
        fun resumedPlayer() = onMain {
            ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                .filterIsInstance<PlayerActivity>().single()
        }
        fun playbackView(player: PlayerActivity) = player.window.decorView.allViews.filterIsInstance<PlayerView>().single()

        try {
            instrumentation.context.assets.open("sample-av.mp4").use { input -> file.outputStream().use { input.copyTo(it) } }
            container.dao.insert(DownloadJob(id, "https://www.tiktok.com/@trusttest/video/999999999999999995",
                title = "PiP fixture", status = JobStatus.SAVED, requestKey = "trust-$id",
                mediaUri = Uri.fromFile(file).toString()))
            launch { putExtra(EXTRA_PLAY_DOWNLOAD_ID, id) }
            assertShown(By.desc("Video controls"))
            assertShown(By.desc("Playback speed and audio tracks"))
            assertFalse(device.hasObject(By.desc("Playback speed")))
            val backgrounded = resumedPlayer().also { activity = it }
            device.pressHome()
            withTimeout(10_000) {
                while (onMain { playbackView(backgrounded).player?.playWhenReady != false }) delay(50)
            }
            assertFalse(onMain { backgrounded.isInPictureInPictureMode })

            launch { putExtra(EXTRA_PLAY_DOWNLOAD_ID, id) }
            find(By.desc("Video controls")).click()
            val playing = resumedPlayer().also { activity = it }
            fun volume(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
                if (node == null || node.contentDescription?.toString() == "Video volume") return node
                return (0 until node.childCount).firstNotNullOfOrNull { volume(node.getChild(it)) }
            }
            assertShown(By.desc("Video volume"))
            val slider = requireNotNull(volume(instrumentation.uiAutomation.rootInActiveWindow))
            assertTrue(slider.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id,
                Bundle().apply { putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, 0.4f) }))
            withTimeout(10_000) {
                while (onMain { playbackView(playing).player?.volume != 0.4f }) delay(50)
            }
            val pip = By.text("Picture-in-picture")
            if (context.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) {
                withTimeout(10_000) { while (disabled(pip)) delay(50) }
                find(pip).click()
                withTimeout(10_000) { while (onMain { !playing.isInPictureInPictureMode }) delay(50) }
                assertFalse(onMain { playbackView(playing).useController })
                assertFalse(device.hasObject(By.text("Now playing")))
            } else {
                assertFalse(device.hasObject(pip))
            }
        } finally {
            onMain { activity?.finish() }
            deleteRow(id)
            file.delete()
        }
    }

    private suspend fun awaitDarkBarIcons(expected: Boolean, state: String, playerOpen: Boolean = false) {
        fun current(): Pair<Boolean, Boolean>? {
            var bars: Pair<Boolean, Boolean>? = null
            instrumentation.runOnMainSync {
                ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                    .firstOrNull { if (playerOpen) it is PlayerActivity else it is MainActivity }?.window?.let { window ->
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
