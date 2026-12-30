package app.snaptok.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.media.ExifInterface
import android.net.Uri
import android.util.LruCache
import androidx.test.core.app.ApplicationProvider
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SavedMediaThumbnailTest {
    /** Red on the left and blue on the right, before the turn that [orientation] asks for. */
    private fun photo(orientation: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(64, 32, Bitmap.Config.ARGB_8888)
        for (x in 0 until 64) for (y in 0 until 32) bitmap.setPixel(x, y, if (x < 32) Color.RED else Color.BLUE)
        val jpeg = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 100, it) }.toByteArray()
        val exif = byteArrayOf(0xFF.toByte(), 0xE1.toByte(), 0, 34) + "Exif".toByteArray() + byteArrayOf(0, 0) +
            "MM".toByteArray() + byteArrayOf(0, 42, 0, 0, 0, 8, 0, 1, 1, 0x12, 0, 3, 0, 0, 0, 1, 0, orientation.toByte(), 0, 0, 0, 0, 0, 0)
        return jpeg.copyOfRange(0, 2) + exif + jpeg.copyOfRange(2, jpeg.size)
    }

    private fun decode(bytes: ByteArray, maxEdge: Int, decodeEdge: Int = maxEdge): Still? {
        val resolver = ApplicationProvider.getApplicationContext<Application>().contentResolver
        val uri = Uri.parse("content://fixture/photo")
        shadowOf(resolver).registerInputStreamSupplier(uri) { ByteArrayInputStream(bytes) }
        return decodeStill(resolver, uri, maxEdge, decodeEdge)
    }

    @Test fun aTurnedPhotoIsShownUprightAtTheAskedSize() {
        val still = decode(photo(ExifInterface.ORIENTATION_ROTATE_90), maxEdge = 32, decodeEdge = 64)!!
        assertEquals("Size as seen", 32 to 64, still.width to still.height)
        assertEquals(16 to 32, still.bitmap.width to still.bitmap.height)
        val top = still.bitmap.getPixel(8, 4)
        val bottom = still.bitmap.getPixel(8, 28)
        assertTrue("The left side turns to the top", Color.red(top) > 200 && Color.blue(top) < 60)
        assertTrue(Color.blue(bottom) > 200 && Color.red(bottom) < 60)
    }

    @Test fun anUprightPhotoKeepsItsShapeAndADamagedOneIsReported() {
        val still = decode(photo(ExifInterface.ORIENTATION_NORMAL), maxEdge = 2048)!!
        assertEquals(64 to 32, still.bitmap.width to still.bitmap.height)
        assertNull(decode("not a photo".toByteArray(), maxEdge = 2048))
    }

    @Test fun hugePhotosAreDecodedWithinTheLimit() {
        assertEquals(1, sampleSize(2048, 1000, 2048))
        assertEquals(2, sampleSize(2050, 1000, 2048))
        assertEquals(8, sampleSize(3000, 12_000, 2048))
    }

    @Test fun sizesAndLengthsSurviveTheirThumbnails() {
        @Suppress("UNCHECKED_CAST")
        val cache = SavedMediaCache.javaClass.getDeclaredField("cache").let {
            it.isAccessible = true
            it.get(SavedMediaCache) as LruCache<String, SavedMediaDetails>
        }
        val uris = (1..30).map { "content://fixture/$it" }
        try {
            uris.forEachIndexed { index, uri ->
                val thumbnail = Bitmap.createBitmap(640, 640, Bitmap.Config.ARGB_8888)
                cache.put(uri, SavedMediaDetails(640, 640, 4_000L - index, 4_000L - index, false, thumbnail))
            }
            assertNull("The first thumbnail no longer fits", SavedMediaCache.loaded(uris.first()))
            assertEquals(uris, uris.sortedByDescending { SavedMediaCache.peek(it)?.bytes ?: -1L })
            assertNull(SavedMediaCache.peek(uris.first())!!.thumbnail)
            SavedMediaCache.evict(uris.first())
            assertNull(SavedMediaCache.peek(uris.first()))
        } finally {
            SavedMediaCache.evictAll()
        }
    }
}
