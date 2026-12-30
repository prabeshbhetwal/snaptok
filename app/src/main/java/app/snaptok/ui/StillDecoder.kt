package app.snaptok.ui

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import android.media.MediaMetadataRetriever
import android.net.Uri

/** [width] and [height] are those of the whole photo as it is seen, after any turn that its EXIF data asks for. */
internal class Still(val width: Int, val height: Int, val bitmap: Bitmap)

internal fun sampleSize(width: Int, height: Int, maxEdge: Int): Int {
    var sample = 1
    while (maxOf(width, height) / sample > maxEdge) sample *= 2
    return sample
}

/**
 * A photo the right way up, no longer than [maxEdge]. It is first decoded at up to [decodeEdge], which bounds the memory
 * for a photo of any size. Null when the file is not a readable image.
 */
internal fun decodeStill(resolver: ContentResolver, uri: Uri, maxEdge: Int, decodeEdge: Int = maxEdge): Still? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    val options = BitmapFactory.Options().apply { inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight, decodeEdge) }
    val decoded = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) } ?: return null
    val orientation = exifOrientation(resolver, uri)
    val matrix = exifMatrix(orientation)
    val scale = maxEdge / maxOf(decoded.width, decoded.height).toFloat()
    if (scale < 1f) matrix.postScale(scale, scale)
    val upright = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
    if (upright !== decoded) decoded.recycle()
    val turned = orientation in ExifInterface.ORIENTATION_TRANSPOSE..ExifInterface.ORIENTATION_ROTATE_270
    return if (turned) Still(bounds.outHeight, bounds.outWidth, upright) else Still(bounds.outWidth, bounds.outHeight, upright)
}

private fun exifOrientation(resolver: ContentResolver, uri: Uri): Int = runCatching {
    resolver.openInputStream(uri)?.use {
        ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
    }
}.getOrNull() ?: ExifInterface.ORIENTATION_NORMAL

internal fun exifMatrix(orientation: Int) = Matrix().apply {
    when (orientation) {
        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> setScale(-1f, 1f)
        ExifInterface.ORIENTATION_ROTATE_180 -> setRotate(180f)
        ExifInterface.ORIENTATION_FLIP_VERTICAL -> setScale(1f, -1f)
        ExifInterface.ORIENTATION_TRANSPOSE -> { setRotate(90f); postScale(-1f, 1f) }
        ExifInterface.ORIENTATION_ROTATE_90 -> setRotate(90f)
        ExifInterface.ORIENTATION_TRANSVERSE -> { setRotate(-90f); postScale(-1f, 1f) }
        ExifInterface.ORIENTATION_ROTATE_270 -> setRotate(-90f)
    }
}

/** The first frame within [maxEdge], never enlarged. */
internal fun MediaMetadataRetriever.posterFrame(maxEdge: Int): Bitmap? = runCatching {
    fun number(key: Int) = extractMetadata(key)?.toIntOrNull() ?: 0
    val longest = maxOf(number(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH), number(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT))
    val edge = if (longest > 0) minOf(maxEdge, longest) else maxEdge
    getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, edge, edge)
}.getOrNull()
