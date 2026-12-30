package app.snaptok.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class AlbumZoomTest {
    private val screen = IntSize(1000, 2000)
    private val centre = Offset(500f, 1000f)
    private fun AlbumZoom.photoPointAt(point: Offset) = (point - centre - offset) / scale
    private fun assertNear(expected: Offset, actual: Offset) {
        assertEquals(expected.x, actual.x, .01f)
        assertEquals(expected.y, actual.y, .01f)
    }

    @Test fun thePointUnderTheFingersStaysUnderThem() {
        val tap = Offset(200f, 500f)
        val tapped = AlbumZoom().transformed(screen, screen, tap, tap, 2.5f)
        assertEquals(2.5f, tapped.scale, 0f)
        assertNear(AlbumZoom().photoPointAt(tap), tapped.photoPointAt(tap))

        val from = Offset(600f, 900f)
        val to = Offset(620f, 930f)
        val pinched = tapped.transformed(screen, screen, from, to, 1.2f)
        assertNear(tapped.photoPointAt(from), pinched.photoPointAt(to))
    }

    @Test fun thePhotoStaysOnScreen() {
        val far = Offset(5000f, 5000f)
        val filled = AlbumZoom(2f).transformed(screen, screen, Offset.Zero, far, 1f)
        assertNear(Offset(500f, 1000f), filled.offset)
        val wide = AlbumZoom(2f).transformed(screen, IntSize(1000, 500), Offset.Zero, far, 1f)
        // A wide photo has no hidden height to pan to.
        assertNear(Offset(500f, 0f), wide.offset)
    }

    @Test fun zoomHasLimitsAndEndsCentred() {
        val corner = Offset(0f, 0f)
        assertEquals(MAX_ALBUM_ZOOM, AlbumZoom().transformed(screen, screen, corner, corner, 50f).scale, 0f)
        val back = AlbumZoom(3f, Offset(400f, 400f)).transformed(screen, screen, corner, corner, .01f)
        assertEquals(1f, back.scale, 0f)
        assertNear(Offset.Zero, back.offset)
        assertFalse(back.active)
        assertNear(Offset.Zero, AlbumZoom().transformed(IntSize.Zero, screen, corner, corner, 2f).offset)
    }
}
