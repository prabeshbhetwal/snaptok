package app.snaptok.download

import android.content.Context
import android.graphics.BitmapFactory
import android.media.MediaExtractor
import android.media.MediaFormat
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Presentation
import androidx.media3.transformer.*
import kotlinx.coroutines.*
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

@androidx.annotation.OptIn(UnstableApi::class)
object PhotoSlideshow {
    suspend fun render(context: Context, images: List<File>, music: File?, output: File, seconds: Int, quality: Int, progress: (Int) -> Unit): Unit = withContext(Dispatchers.IO) {
        require(images.isNotEmpty() && seconds in 2..10)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(images.first().absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw IOException("Could not read the first slideshow image.")
        if (music != null) verifySourceSoundtrack(music)
        val scale = minOf(1.0, (if (quality == 0) 1080 else quality).toDouble() / maxOf(bounds.outWidth, bounds.outHeight))
        val width = maxOf(2, (bounds.outWidth * scale).toInt() / 2 * 2)
        val height = maxOf(2, (bounds.outHeight * scale).toInt() / 2 * 2)
        val frames = images.map { file ->
            EditedMediaItem.Builder(MediaItem.Builder().setUri(android.net.Uri.fromFile(file)).setImageDurationMs(seconds * 1000L).build())
                .setDurationUs(seconds * 1_000_000L).setFrameRate(24)
                .setEffects(Effects(emptyList(), listOf(Presentation.createForWidthAndHeight(width, height, Presentation.LAYOUT_SCALE_TO_FIT)))).build()
        }
        val sequences = mutableListOf(EditedMediaItemSequence.Builder(frames).build())
        music?.let { sequences += EditedMediaItemSequence.Builder(EditedMediaItem.Builder(MediaItem.fromUri(android.net.Uri.fromFile(it))).setRemoveVideo(true).build()).setIsLooping(true).build() }
        val composition = Composition.Builder(sequences).build()
        // Give every attempt a clean export path and publish only the validated output within staging.
        val staged = File(output.parentFile, "slideshow-${UUID.randomUUID()}.mp4")
        try {
            export(context, composition, staged, progress)
            verifySlideshow(staged, images.size * seconds * 1_000_000L, music != null)
            currentCoroutineContext().ensureActive()
            if (!staged.renameTo(output)) throw IOException("Could not stage the verified slideshow.")
        } finally { staged.delete() }
    }

    private suspend fun export(context: Context, composition: Composition, output: File, progress: (Int) -> Unit): Unit = withContext(Dispatchers.Main) {
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        var ticker: Runnable? = null
        var transformer: Transformer? = null
        try {
            suspendCancellableCoroutine<Unit> { continuation ->
                val exporter = Transformer.Builder(context).setVideoMimeType(MimeTypes.VIDEO_H264).setAudioMimeType(MimeTypes.AUDIO_AAC)
                    .addListener(object : Transformer.Listener {
                        override fun onCompleted(composition: Composition, result: ExportResult) {
                            if (continuation.isActive) continuation.resume(Unit)
                        }
                        override fun onError(composition: Composition, result: ExportResult, exception: ExportException) {
                            if (continuation.isActive) continuation.resumeWithException(exception)
                        }
                    }).build()
                transformer = exporter
                ticker = Runnable {
                    if (continuation.isActive) {
                        val holder = ProgressHolder()
                        if (exporter.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) progress(70 + holder.progress * 29 / 100)
                        ticker?.let { handler.postDelayed(it, 600) }
                    }
                }
                continuation.invokeOnCancellation {
                    handler.post {
                        ticker?.let(handler::removeCallbacks)
                        exporter.cancel()
                    }
                }
                exporter.start(composition, output.absolutePath)
                ticker?.let(handler::post)
            }
        } finally {
            ticker?.let(handler::removeCallbacks)
            if (!currentCoroutineContext().isActive) transformer?.cancel()
        }
    }

    internal fun verifySourceSoundtrack(file: File) {
        val audio = try { readTracks(file).second }
        catch (_: IOException) { emptyList() }
        catch (_: IllegalArgumentException) { emptyList() }
        catch (_: RuntimeException) { emptyList() }
        if (audio.none { it.hasSamples }) {
            throw PhotoSoundtrackException("The downloaded soundtrack has no playable audio.")
        }
    }

    internal fun verifySlideshow(file: File, expectedDurationUs: Long, withMusic: Boolean) {
        // Encoders round the video duration to a frame and AAC can add a few priming/padding samples.
        val allowed = (expectedDurationUs - 250_000)..(expectedDurationUs + 250_000)
        val (video, audio) = readTracks(file)
        fun complete(track: Track?) = track?.hasSamples == true && track.durationUs in allowed
        if (!complete(video.singleOrNull())) throw IOException("The slideshow video did not match the requested duration.")
        if (withMusic && !complete(audio.singleOrNull())) {
            throw PhotoSoundtrackException("The slideshow could not retain the full soundtrack.", retryable = true)
        }
        if (!withMusic && audio.isNotEmpty()) throw IOException("The slideshow unexpectedly contained a soundtrack.")
    }

    private data class Track(val durationUs: Long, val hasSamples: Boolean)

    private fun readTracks(file: File): Pair<List<Track>, List<Track>> {
        val extractor = MediaExtractor()
        try {
            // The media process may not be able to open an app-private cache path itself.
            file.inputStream().use { extractor.setDataSource(it.fd) }
            val video = mutableListOf<Track>()
            val audio = mutableListOf<Track>()
            for (index in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(index)
                val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
                val tracks = when {
                    mime.startsWith("video/") -> video
                    mime.startsWith("audio/") -> audio
                    else -> continue
                }
                val duration = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else -1L
                extractor.selectTrack(index)
                try {
                    extractor.seekTo(0, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                    tracks += Track(duration, extractor.sampleTrackIndex == index && extractor.sampleSize > 0)
                } finally { extractor.unselectTrack(index) }
            }
            return video to audio
        } finally { extractor.release() }
    }
}
