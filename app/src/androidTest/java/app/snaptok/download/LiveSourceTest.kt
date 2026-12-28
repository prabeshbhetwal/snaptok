package app.snaptok.download

import android.app.Instrumentation
import android.content.Context
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import androidx.work.WorkManager
import app.snaptok.AppContainer
import app.snaptok.SnapTokApplication
import app.snaptok.core.VideoLink
import app.snaptok.core.videoPlatform
import app.snaptok.data.DownloadJob
import app.snaptok.data.DownloadOptions
import app.snaptok.data.JobStatus
import app.snaptok.data.StorageManager
import app.snaptok.data.downloadRequestKey
import app.snaptok.data.outputs
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.UUID

/** Opt-in checks against public posts using the actual queue, worker and MediaStore publisher. */
class LiveSourceTest {
    @Test fun optionalLiveDownload(): Unit = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        val raw = args.getString("mediaUrl")
        assumeTrue("Explicit live source URL required", raw != null)
        verifyLiveDownload(
            requireNotNull(raw), args.getString("expectedPlatform"),
            DownloadOptions(qualityHeight = 360, maxSizeMb = 100),
            requireAudio = args.getString("requireAudio") == "true", expectedImages = 0
        )
    }

    @Test fun optionalLiveAlbum(): Unit = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        val raw = args.getString("photoUrl")
        assumeTrue("Explicit public photo post URL required", raw != null)
        val count = args.getString("expectedImages")?.let { it.toIntOrNull() ?: fail("invalid_album_expectations") } ?: 10
        val seconds = args.getString("slideSeconds")?.let { it.toIntOrNull() ?: fail("invalid_album_expectations") } ?: 3
        val slideshowOnly = args.getString("slideshowOnly") == "true"
        val requireAudio = args.getString("requireAudio")?.toBooleanStrict() ?: !slideshowOnly
        checkFixture(count in 1..50 && seconds in 2..10, "invalid_album_expectations")
        verifyLiveDownload(
            requireNotNull(raw), args.getString("expectedPlatform") ?: "TikTok",
            DownloadOptions(
                qualityHeight = 480, maxSizeMb = 100,
                photoMode = if (slideshowOnly) "slideshow" else "both",
                slideSeconds = seconds, slideMusic = requireAudio
            ),
            requireAudio = requireAudio, expectedImages = count
        )
    }

    private suspend fun verifyLiveDownload(
        raw: String,
        expectedPlatform: String?,
        options: DownloadOptions,
        requireAudio: Boolean,
        expectedImages: Int
    ) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val container = (context.applicationContext as SnapTokApplication).container
        val timeoutSeconds = InstrumentationRegistry.getArguments().getString("timeoutSeconds")
            ?.let { it.toLongOrNull() ?: fail("invalid_fixture_deadline") }
            ?: if (expectedImages == 0) 180L else 240L
        checkFixture(timeoutSeconds in 30L..900L, "invalid_fixture_deadline")
        val link = try { VideoLink.parse(raw) } catch (_: IllegalArgumentException) { fail("invalid_fixture_url") }
        checkFixture(expectedPlatform == null || videoPlatform(link.url) == expectedPlatform, "wrong_fixture_platform")
        val key = downloadRequestKey(link.url, options)
        checkFixture(container.dao.findRequest(key) == null, "fixture_already_in_library")
        val device = UiDevice.getInstance(instrumentation)
        device.wakeUp()
        device.executeShellCommand("wm dismiss-keyguard")
        val launch = device.executeShellCommand("am start -W -n ${context.packageName}/.ui.MainActivity")
        checkFixture(launch.lineSequence().any { it.trim() == "Status: ok" }, "app_launch_unconfirmed")

        // Mark the test's queue row through the normal option snapshot. This does not change the
        // request key or MediaStore location, and prevents cancelling a job queued by another caller.
        val ownershipLabel = "Live smoke ${UUID.randomUUID()}"
        var ownedId: String? = null
        var testFailure: Throwable? = null
        val measurement: String
        try {
            val terminal = try {
                withTimeout(timeoutSeconds * 1000) {
                    container.queue.enqueue(link.url, options.copy(destinationLabel = ownershipLabel))
                    val queued = container.dao.findRequest(key) ?: fail("job_not_queued")
                    checkFixture(queued.destinationLabel == ownershipLabel, "fixture_job_not_owned")
                    ownedId = queued.id
                    container.dao.observe(queued.id).first { it != null && it.status in finished } ?: fail("job_missing")
                }
            } catch (_: TimeoutCancellationException) {
                runCatching {
                    withTimeoutOrNull(2_000L) { container.dao.findRequest(key) }
                        ?.takeIf { it.id == ownedId || it.destinationLabel == ownershipLabel }
                        ?.let { instrumentation.reportJob(it) }
                }
                fail("download_timeout")
            }
            instrumentation.reportJob(terminal)
            checkFixture(terminal.status == JobStatus.SAVED, downloadFailure(terminal))
            measurement = verifyOutputs(context, terminal, requireAudio, expectedImages)
        } catch (error: Throwable) {
            testFailure = error
            runCatching {
                instrumentation.sendStatus(2, Bundle().apply {
                    putString("snaptokLiveFailure", (error as? LiveProbeFailure)?.reason ?: "instrumentation_test_failed")
                })
            }
            throw error
        } finally {
            val cleaned = withContext(NonCancellable) {
                withTimeoutOrNull(20_000L) {
                    runCatching {
                        val knownId = ownedId
                        if (knownId != null) {
                            removeFixture(context, container, knownId)
                        } else {
                            val queued = container.dao.findRequest(key)
                            queued == null || (queued.destinationLabel == ownershipLabel &&
                                removeFixture(context, container, queued.id))
                        }
                    }.getOrDefault(false)
                } ?: false
            }
            runCatching {
                instrumentation.sendStatus(2, Bundle().apply {
                    putString("snaptokLiveCleanup", if (cleaned) "confirmed" else "unconfirmed")
                })
            }
            if (!cleaned && testFailure == null) {
                fail("fixture_cleanup_unconfirmed")
            }
        }
        instrumentation.sendStatus(2, Bundle().apply { putString("snaptokLiveMedia", measurement) })
    }

    private fun verifyOutputs(context: Context, job: DownloadJob, requireAudio: Boolean, expectedImages: Int): String {
        val outputs = job.outputs()
        val images = outputs.filter { it.mimeType.startsWith("image/") }
        val expectedPublishedImages = if (job.photoMode == "slideshow") 0 else expectedImages
        val video = outputs.singleOrNull { it.mimeType == "video/mp4" } ?: fail("missing_mp4_receipt")
        checkFixture(images.size == expectedPublishedImages && outputs.size == expectedPublishedImages + 1, "unexpected_output_count")
        checkFixture(outputs.map { it.uri }.distinct().size == outputs.size && job.mediaUri == outputs.first().uri, "invalid_media_receipts")
        if (expectedImages > 0) {
            checkFixture(video.label.startsWith("$expectedImages photos · Slideshow · "), "missing_photo_slideshow_receipt")
        }
        images.forEach { image ->
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(Uri.parse(image.uri))?.use { BitmapFactory.decodeStream(it, null, bounds) }
            checkFixture(bounds.outWidth > 0 && bounds.outHeight > 0, "unreadable_image")
        }
        val uri = Uri.parse(video.uri)
        val bytes = context.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize } ?: -1L
        checkFixture(bytes > 1024, "empty_video")
        return MediaMetadataRetriever().use { probe ->
            probe.setDataSource(context, uri)
            checkFixture(probe.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE) == "video/mp4", "unexpected_video_format")
            checkFixture(probe.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) == "yes", "missing_video_track")
            val audio = probe.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes"
            checkFixture(!requireAudio || audio, "missing_audio_track")
            checkFixture(expectedImages == 0 || requireAudio || !audio, "unexpected_audio_track")
            val duration = probe.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            checkFixture(duration > 0, "invalid_video_duration")
            if (expectedImages > 0) {
                val expectedMs = expectedImages.toLong() * job.slideSeconds * 1000
                checkFixture(duration in (expectedMs - 300)..(expectedMs + 700), "unexpected_slideshow_duration")
            }
            val mode = when {
                expectedImages == 0 -> "video"
                job.photoMode == "slideshow" -> "slideshow"
                else -> "album"
            }
            "video=1 audio=${if (audio) 1 else 0} duration_ms=$duration mode=$mode slides=$expectedImages published_images=${images.size} attempts=${job.attempts}"
        }
    }

    private suspend fun removeFixture(context: Context, container: AppContainer, id: String): Boolean {
        container.queue.cancel(id)
        // Saving cannot be cancelled. Wait outside the publication lock so the worker can finish.
        container.dao.observe(id).first { it == null || it.status in finished }
        WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow("download-$id")
            .first { work -> work.all { it.state.isFinished } }
        return container.publication.withLock {
            val job = container.dao.get(id) ?: return@withLock true
            if (job.status !in finished) return@withLock false
            val uris = job.outputs().map { it.uri }.toSet()
            val aliased = container.dao.all().any { other -> other.id != id && other.outputs().any { it.uri in uris } }
            if (uris.isNotEmpty() && !aliased) StorageManager(context, container.dao, container.queue).delete(job)
            else container.dao.removeFinished(id)
            container.dao.get(id) == null
        }
    }

    private fun Instrumentation.reportJob(job: DownloadJob) {
        sendStatus(2, Bundle().apply {
            putString("snaptokLiveJob", "state=${job.status.lowercase()} attempts=${job.attempts}")
        })
    }

    private fun downloadFailure(job: DownloadJob): String {
        val error = job.error.orEmpty().lowercase()
        return when {
            job.status == JobStatus.CANCELLED -> "job_cancelled"
            "limiting" in error -> "provider_rate_limited"
            "blocked" in error -> "provider_blocked_request"
            "login" in error || "publicly accessible" in error -> "provider_login_required"
            "could not be verified" in error || "did not pass validation" in error -> "media_verification_failed"
            "no supported media" in error || "no supported video or photo album" in error -> "unsupported_or_unavailable_post"
            "size limit" in error -> "size_limit_exceeded"
            "soundtrack" in error || "music" in error || "audio" in error -> "audio_unavailable"
            "storage" in error || "folder" in error || "published files" in error -> "storage_or_publication_error"
            "complete photo" in error || "no public images" in error -> "incomplete_album"
            "did not return this photo post" in error || "photo post is not publicly available" in error -> "album_unavailable_or_restricted"
            "unavailable" in error || "removed" in error -> "source_unavailable"
            "interrupted" in error -> "download_interrupted"
            "could not provide" in error -> "extractor_failure"
            else -> "job_failed"
        }
    }

    private fun checkFixture(condition: Boolean, reason: String) {
        if (!condition) fail(reason)
    }

    private fun fail(reason: String): Nothing = throw LiveProbeFailure(reason)

    private class LiveProbeFailure(val reason: String) : AssertionError("SNAPTOK_LIVE_FAILURE $reason")

    private companion object {
        val finished = setOf(JobStatus.SAVED, JobStatus.FAILED, JobStatus.CANCELLED)
    }
}
