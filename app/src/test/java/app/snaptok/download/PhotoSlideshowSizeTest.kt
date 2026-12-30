package app.snaptok.download

import android.app.Application
import android.media.ExifInterface
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PhotoSlideshowSizeTest {
    private val any = { _: Int, _: Int -> true }

    @Test fun qualityNamesTheShortEdgeInBothOrientations() {
        // Build 25 made 606×1080 from a 1080×1920 slide at 1080.
        assertEquals(1080 to 1920, PhotoSlideshow.frameSize(1080, 1920, 1080, any))
        assertEquals(1920 to 1080, PhotoSlideshow.frameSize(1920, 1080, 1080, any))
        assertEquals(1080 to 1920, PhotoSlideshow.frameSize(1440, 2560, 0, any))
        assertEquals(1080 to 1440, PhotoSlideshow.frameSize(3024, 4032, 1080, any))
        assertEquals(720 to 1280, PhotoSlideshow.frameSize(1080, 1920, 720, any))
        assertEquals("Small slides are not enlarged", 400 to 300, PhotoSlideshow.frameSize(400, 300, 1080, any))
    }

    @Test fun extremeShapesStayWithinTheLongEdgeAndEvenSizes() {
        assertEquals(1920 to 240, PhotoSlideshow.frameSize(8000, 1000, 1080, any))
        assertEquals(64 to 1280, PhotoSlideshow.frameSize(500, 10_000, 720, any))
        val (width, height) = PhotoSlideshow.frameSize(1081, 1921, 0, any)
        assertEquals(0, width % 2)
        assertEquals(0, height % 2)
        assertEquals(2 to 1920, PhotoSlideshow.frameSize(1, 20_000, 1080, any))
    }

    @Test fun aSizeTheEncoderRejectsStepsDownAndKeepsTheShape() {
        val landscapeOnly = { width: Int, height: Int -> width <= 1920 && height <= 1088 }
        assertEquals(608 to 1080, PhotoSlideshow.frameSize(1080, 1920, 1080, landscapeOnly))
        assertEquals("No reported support leaves the choice to the encoder fallback", 1080 to 1920,
            PhotoSlideshow.frameSize(1080, 1920, 1080) { _, _ -> false })
    }

    @Test fun rotatedExifImagesUseTheirDisplayedShape() {
        assertEquals(1080 to 1920, PhotoSlideshow.displaySize(1920, 1080, ExifInterface.ORIENTATION_ROTATE_90))
        assertEquals(1080 to 1920, PhotoSlideshow.displaySize(1920, 1080, ExifInterface.ORIENTATION_ROTATE_270))
        assertEquals(1080 to 1920, PhotoSlideshow.displaySize(1920, 1080, ExifInterface.ORIENTATION_TRANSPOSE))
        assertEquals(1920 to 1080, PhotoSlideshow.displaySize(1920, 1080, ExifInterface.ORIENTATION_ROTATE_180))
        assertEquals(1920 to 1080, PhotoSlideshow.displaySize(1920, 1080, ExifInterface.ORIENTATION_NORMAL))
        // A sideways-stored portrait photo now gets a portrait frame at the requested quality.
        val (shown, tall) = PhotoSlideshow.displaySize(4032, 3024, ExifInterface.ORIENTATION_ROTATE_90)
        assertEquals(1080 to 1440, PhotoSlideshow.frameSize(shown, tall, 1080, any))
    }
}
