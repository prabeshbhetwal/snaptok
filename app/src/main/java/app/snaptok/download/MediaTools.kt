package app.snaptok.download

import android.content.Context
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.*
import kotlinx.coroutines.*
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

@androidx.annotation.OptIn(UnstableApi::class)
object MediaTools {
    suspend fun export(
        context: Context,
        uri: Uri,
        output: File,
        startMs: Long,
        endMs: Long?,
        audio: Boolean,
        onProgress: (Int) -> Unit = {},
    ) {
        require(startMs >= 0 && (endMs == null || endMs > startMs)) { "Choose an end time after the start." }
        val item = MediaItem.Builder().setUri(uri).setClippingConfiguration(
            MediaItem.ClippingConfiguration.Builder()
                .setStartPositionMs(startMs)
                .apply { endMs?.let { setEndPositionMs(it) } }
                .build()
        ).build()
        val edited = EditedMediaItem.Builder(item).setRemoveVideo(audio).build()
        try {
            // Prefer transmuxing & trim optimization (preserves H.264/H.265/AV1 without full re-encoding).
            runExport(context, edited, output, audio = audio, forceH264 = false, onProgress = onProgress)
        } catch (error: ExportException) {
            if (audio) throw error
            // Fallback for inputs whose video codec (e.g. VP9) cannot be transmuxed directly into MP4.
            withContext(Dispatchers.IO) { output.delete() }
            runExport(context, edited, output, audio = false, forceH264 = true, onProgress = onProgress)
        }
    }

    private suspend fun runExport(
        context: Context,
        edited: EditedMediaItem,
        output: File,
        audio: Boolean,
        forceH264: Boolean,
        onProgress: (Int) -> Unit,
    ) = withContext(Dispatchers.Main) {
        coroutineScope {
            var activeTransformer: Transformer? = null
            val poller = launch(Dispatchers.Main) {
                val holder = ProgressHolder()
                var last = -1
                while (isActive) {
                    val current = activeTransformer
                    if (current != null && current.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) {
                        val percent = holder.progress.coerceIn(0, 100)
                        if (percent != last) {
                            last = percent
                            onProgress(percent)
                        }
                    }
                    delay(150L)
                }
            }
            try {
                suspendCancellableCoroutine<Unit> { continuation ->
                    val builder = Transformer.Builder(context)
                        .setAudioMimeType(MimeTypes.AUDIO_AAC)
                    if (forceH264) {
                        builder.setVideoMimeType(MimeTypes.VIDEO_H264)
                    } else if (!audio) {
                        builder.experimentalSetTrimOptimizationEnabled(true)
                    }
                    val transformer = builder.addListener(object : Transformer.Listener {
                        override fun onCompleted(composition: Composition, result: ExportResult) {
                            onProgress(100)
                            if (continuation.isActive) continuation.resume(Unit)
                        }
                        override fun onError(composition: Composition, result: ExportResult, exception: ExportException) {
                            if (continuation.isActive) continuation.resumeWithException(exception)
                        }
                    }).build()
                    activeTransformer = transformer
                    continuation.invokeOnCancellation {
                        android.os.Handler(android.os.Looper.getMainLooper()).post { transformer.cancel() }
                    }
                    transformer.start(edited, output.absolutePath)
                }
            } finally {
                poller.cancel()
            }
        }
    }
}
