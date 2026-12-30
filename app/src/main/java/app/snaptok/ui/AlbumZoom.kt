package app.snaptok.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize

internal const val MAX_ALBUM_ZOOM = 4f

/** [offset] moves the photo from the centre of the screen, in screen pixels, after it is scaled about that centre. */
internal data class AlbumZoom(val scale: Float = 1f, val offset: Offset = Offset.Zero) {
    val active get() = scale > 1.05f

    /** Scales by [factor] so that the point of the photo under [from] ends under [to], as far as its edges allow. */
    fun transformed(viewport: IntSize, photo: IntSize, from: Offset, to: Offset, factor: Float): AlbumZoom {
        val next = (scale * factor).coerceIn(1f, MAX_ALBUM_ZOOM)
        val centre = Offset(viewport.width / 2f, viewport.height / 2f)
        val moved = (to - centre) - (from - centre - offset) * (next / scale)
        val limit = panLimit(viewport, photo, next)
        return AlbumZoom(next, Offset(moved.x.coerceIn(-limit.x, limit.x), moved.y.coerceIn(-limit.y, limit.y)))
    }

    /** A photo smaller than the screen in one direction stays centred in it, so it can never be dragged out of view. */
    private fun panLimit(viewport: IntSize, photo: IntSize, scale: Float): Offset {
        if (viewport.width <= 0 || viewport.height <= 0 || photo.width <= 0 || photo.height <= 0) return Offset.Zero
        val fit = minOf(viewport.width / photo.width.toFloat(), viewport.height / photo.height.toFloat())
        return Offset(
            ((photo.width * fit * scale - viewport.width) / 2f).coerceAtLeast(0f),
            ((photo.height * fit * scale - viewport.height) / 2f).coerceAtLeast(0f),
        )
    }
}
