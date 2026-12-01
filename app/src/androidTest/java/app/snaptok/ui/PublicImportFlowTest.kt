package app.snaptok.ui

import android.content.ClipData
import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import app.snaptok.BuildConfig
import app.snaptok.SnapTokApplication
import app.snaptok.data.DEFAULT_DESTINATION
import app.snaptok.data.JobStatus
import app.snaptok.data.StorageManager
import app.snaptok.data.outputs
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.UUID

class PublicImportFlowTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val device get() = UiDevice.getInstance(instrumentation)
    private val container get() = (context.applicationContext as SnapTokApplication).container

    @Test fun publicSavePutsTheCopiedLinkFirstAndStillOffersTheAndroidFilePicker() {
        assumeTrue(BuildConfig.PUBLIC_PREVIEW)
        val link = "https://www.tiktok.com/@example/video/1234567890123456789"
        context.startActivity(Intent(context, MainActivity::class.java)
            .putExtra(EXTRA_COPIED_POST_LINK, link)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        assertTrue(device.wait(Until.hasObject(By.text("Save a post")), 15_000))
        assertTrue(device.hasObject(By.text(link)))
        assertTrue(device.hasObject(By.desc("Paste link")))
        assertTrue(device.hasObject(By.text("Open original post").enabled(true)))
        assertFalse(device.hasObject(By.text("Import media")))
        requireNotNull(device.wait(Until.findObject(By.text("Import files")), 6_000)).click()
        try {
            val documents = device.wait(Until.hasObject(By.pkg("com.android.documentsui")), 10_000) ||
                device.hasObject(By.pkg("com.google.android.documentsui"))
            assertTrue("Android’s file picker should open", documents)
        } finally {
            device.pressBack()
        }
    }

    @Test fun aSharedPostOpensManualGuidanceWithoutQueuingADownload() = runBlocking {
        assumeTrue(BuildConfig.PUBLIC_PREVIEW)
        val before = container.dao.all().map { it.id }.toSet()
        startShare(
            Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, "https://www.tiktok.com/@example/video/1234567890123456789")
        )
        try {
            assertTrue(device.wait(Until.hasObject(By.text("Open original post")), 15_000))
            assertTrue(device.hasObject(By.textContains("download or export tools")))
            assertFalse(device.hasObject(By.text("Download post")))
            assertEquals(before, container.dao.all().map { it.id }.toSet())
        } finally {
            device.pressBack()
        }
    }

    @Test fun sharedMediaMakesAnIndependentSavedCopy() = runBlocking {
        assertEquals("1", device.executeShellCommand("getprop ro.kernel.qemu").trim())
        val original = instrumentation.context.assets.open("sample.mp4").use { it.readBytes() }
        val before = container.dao.all().map { it.id }.toSet()
        val settings = container.preferences.snapshot()
        val fixtureName = "SnapTok public import ${UUID.randomUUID()}"
        val source = makeSource(fixtureName, original)
        try {
            container.preferences.update {
                it.copy(options = it.options.copy(destinationTreeUri = null, destinationLabel = DEFAULT_DESTINATION))
            }
            val share = Intent(Intent.ACTION_SEND).setType("video/mp4").setPackage(context.packageName)
                .putExtra(Intent.EXTRA_STREAM, source)
                .apply { clipData = ClipData.newRawUri("Public media test", source) }
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            assertEquals(ShareActivity::class.java.name, share.resolveActivity(context.packageManager)?.className)
            context.startActivity(share)
            requireNotNull(device.wait(Until.findObject(By.text("Import selected files").enabled(true)), 15_000)).click()
            assertTrue(device.wait(Until.hasObject(By.text("Added 1 item to Library.")), 30_000))
            val saved = container.dao.all().single { it.id !in before && it.requestKey.startsWith("import:") }
            assertEquals(JobStatus.SAVED, saved.status)
            val copy = Uri.parse(saved.outputs().single().uri)
            assertNotEquals(source, copy)
            assertArrayEquals(original, context.contentResolver.openInputStream(source)!!.use { it.readBytes() })
            assertArrayEquals(original, context.contentResolver.openInputStream(copy)!!.use { it.readBytes() })
            requireNotNull(device.wait(Until.findObject(By.text("View Library")), 6_000)).click()
            assertTrue(device.wait(Until.hasObject(By.textContains(fixtureName)), 15_000))
            requireNotNull(device.wait(Until.findObject(By.text("Save")), 6_000)).click()
            assertTrue(device.wait(Until.hasObject(By.text("Recent saves")), 6_000))
            requireNotNull(device.wait(Until.findObject(By.textContains(fixtureName)), 6_000)).click()
            assertTrue(device.wait(Until.hasObject(By.text("Now playing")), 6_000))
        } finally {
            device.pressBack()
            container.dao.all().filter { it.id !in before && it.requestKey.startsWith("import:") }.forEach {
                runCatching { StorageManager(context, container.dao).delete(it) }
            }
            context.contentResolver.delete(source, null, null)
            container.preferences.update { settings }
        }
    }

    private fun startShare(intent: Intent) {
        context.startActivity(intent.setClass(context, ShareActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun makeSource(title: String, bytes: ByteArray): Uri {
        val resolver = context.contentResolver
        val collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val uri = requireNotNull(resolver.insert(collection, ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "$title.mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/SnapTok/")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }))
        try {
            requireNotNull(resolver.openOutputStream(uri)).use { it.write(bytes) }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
            return uri
        } catch (error: Throwable) {
            resolver.delete(uri, null, null)
            throw error
        }
    }
}
