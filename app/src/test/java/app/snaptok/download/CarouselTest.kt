package app.snaptok.download

import android.app.Application
import app.snaptok.core.FailurePolicy
import app.snaptok.data.DownloadJob
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CarouselTest {
    @get:Rule val folder = TemporaryFolder()
    private val job = DownloadJob("fixture", "https://www.instagram.com/p/Fixture/")

    @Test fun photoFirstMixedPostKeepsEveryItemInOrder() {
        val post = collect("pvpv")
        assertEquals(listOf("photo-1.jpg", "video-002.mp4", "photo-3.jpg", "video-004.mp4"), post.files())
        assertEquals(listOf(true, false, true, false), post.all().map { it.photo })
        assertEquals("4 items · Post by fixture", post.title)
        assertEquals(listOf("2/4", "3/4", "4/4"), post.extraOutputs.map { it.title.substringBefore(" · ") })
        assertEquals(setOf("Instagram:Fixture"), post.all().map { it.sourceId }.toSet())
        assertNull(post.incomplete)
    }

    @Test fun videoFirstMixedPostKeepsEveryItemInOrder() {
        val post = collect("vpv")
        assertEquals(listOf("video-001.mp4", "photo-2.jpg", "video-003.mp4"), post.files())
        assertNull(post.incomplete)
    }

    @Test fun postOfVideosKeepsEveryVideo() {
        val post = collect("vvv")
        assertEquals(listOf("video-001.mp4", "video-002.mp4", "video-003.mp4"), post.files())
        assertTrue(post.all().none { it.photo })
        assertNull(post.incomplete)
    }

    @Test fun postOfPhotosIsLeftToThePhotoAlbumRoute() {
        val photos = assertThrows(PhotoOnlyPostException::class.java) { collect("ppp") }.post
        assertEquals("Fixture", photos.id)
        assertEquals("Fixture caption", photos.caption)
        assertEquals(listOf(1, 2, 3).map { "$CDN/$it-full.jpg" }, photos.images.map { it.first() })
    }

    @Test fun failedVideoIsNamedAndTheOthersAreKept() {
        val post = collect("pxv", stderr = "$NO_FORMATS\nERROR: unable to download video data: HTTP Error 503: Service Unavailable")
        assertEquals(listOf("photo-1.jpg", "video-003.mp4"), post.files())
        val incomplete = requireNotNull(post.incomplete)
        assertEquals("2 of 3 items were saved. Missing: item 2. The source is temporarily unavailable. Try again later.", incomplete.message)
        assertTrue(FailurePolicy.classify(incomplete.cause).retryable)
    }

    @Test fun failedPhotoIsNamedAndTheOthersAreKept() {
        val post = collect("vpp", savePhoto = { if (it.number == 2) throw PhotoHttpException(403, "Instagram") else photo(it) })
        assertEquals(listOf("video-001.mp4", "photo-3.jpg"), post.files())
        val incomplete = requireNotNull(post.incomplete)
        assertTrue(incomplete.message, incomplete.message.startsWith("2 of 3 items were saved. Missing: item 2. "))
        assertFalse(FailurePolicy.classify(incomplete.cause).retryable)
    }

    @Test fun videoOverTheSizeLimitIsReportedAsSuch() {
        val stdout = "[download] Downloading item 1 of 3\n[download] Downloading item 2 of 3\n" +
            "[download] File is larger than max-filesize (2 bytes > 1 bytes). Aborting.\n[download] Downloading item 3 of 3\n"
        val incomplete = requireNotNull(collect("vxx", stdout = stdout).incomplete)
        assertTrue(incomplete.message, incomplete.message.startsWith("1 of 3 items were saved. Missing: items 2, 3. "))
        assertTrue(incomplete.message, "exceeds your file size limit" in incomplete.message)
        assertTrue("Item 3 was not skipped for its size", "interrupted" in incomplete.message || "could not provide" in incomplete.message)
    }

    @Test fun coverOfAWithheldVideoIsNeverSavedAsAPhoto() {
        val photos = mutableListOf<Int>()
        val post = collect("pn", savePhoto = { photos += it.number; photo(it) })
        assertEquals(listOf(1), photos)
        assertEquals("1 of 2 items were saved. Missing: item 2. Instagram did not provide this video.", post.incomplete?.message)
    }

    @Test fun itemWithoutAnyMetadataStillCountsAsMissing() {
        val directory = write("vvv")
        assertTrue(File(directory, "video-003.info.json").delete() && File(directory, "video-003.mp4").delete())
        val incomplete = requireNotNull(collect(requireNotNull(readCarousel(directory))).incomplete)
        assertTrue(incomplete.message, incomplete.message.startsWith("2 of 3 items were saved. Missing: item 3. "))
    }

    @Test fun unreadableVideoIsMissingAndACompleteFailureIsAnError() {
        val unreadable = MediaVerificationException("Downloaded media failed verification: no video stream")
        val partial = collect("vv", verify = { if (it.name == "video-002.mp4") throw unreadable })
        assertSame(unreadable, partial.incomplete?.cause)
        assertSame(unreadable, assertThrows(MediaVerificationException::class.java) { collect("vv", verify = { throw unreadable }) })
    }

    @Test fun interruptionIsNeverMistakenForAMissingItem() {
        assertThrows(InterruptedIOException::class.java) { collect("vp", savePhoto = { throw InterruptedIOException() }) }
    }

    @Test fun photoUsesItsLargestUncroppedImageFromInstagramOnly() {
        val item = items("pv").first()
        assertEquals(listOf("$CDN/1-full.jpg", "$CDN/1-small.jpg"), item.photoUrls)
    }

    @Test fun singleVideoIsNotACarousel() {
        val directory = folder.newFolder()
        File(directory, "video.info.json").writeText("{}")
        File(directory, "video.mp4").writeText("video")
        assertNull(readCarousel(directory))
    }

    @Test fun onlyAnUnselectedInstagramPostIsRequestedWhole() {
        val directory = folder.newFolder()
        fun List<String>.value(flag: String) = this[lastIndexOf(flag) + 1]
        val whole = nativeDownloadOptions(job, directory)
        assertEquals("1:", whole.value("--playlist-items"))
        assertTrue("--ignore-no-formats-error" in whole && "--no-abort-on-error" in whole)
        assertEquals("video%(playlist_index&-{:03d}|)s.%(ext)s", File(whole.value("-o")).name)

        // Snapshots of queued jobs keep their meaning: a chosen later item, audio and every other source stay single.
        for (single in listOf(job.copy(itemIndex = 3), job.copy(audioOnly = true), job.copy(url = "https://www.tiktok.com/@fixture/video/1234567890"))) {
            val options = nativeDownloadOptions(single, directory)
            assertEquals(single.itemIndex.toString(), options.value("--playlist-items"))
            assertFalse("--ignore-no-formats-error" in options)
            assertEquals("video.%(ext)s", File(options.value("-o")).name)
        }
    }

    @Test fun retryClearsNumberedOutputsAndKeepsResumableParts() {
        val directory = write("vv")
        val parts = listOf("video-001.mp4.part", "video-002.f137.mp4", "video-only.mp4")
        parts.forEach { File(directory, it).writeText("partial") }
        clearPreviousNativeOutput(directory)
        assertEquals(parts.sorted(), directory.list().orEmpty().sorted())
    }

    private fun DownloadedVideo.all() = listOf(this) + extraOutputs
    private fun DownloadedVideo.files() = all().map { it.file.name }
    private fun photo(item: CarouselItem) = File("photo-${item.number}.jpg")
    private fun items(kinds: String) = requireNotNull(readCarousel(write(kinds)))

    private fun collect(
        kinds: String, stdout: String = "", stderr: String = "",
        savePhoto: (CarouselItem) -> File = ::photo, verify: (File) -> Unit = {},
    ) = collect(items(kinds), stdout, stderr, savePhoto, verify)

    private fun collect(
        items: List<CarouselItem>, stdout: String = "", stderr: String = "",
        savePhoto: (CarouselItem) -> File = ::photo, verify: (File) -> Unit = {},
    ) = collectCarousel(items, stdout, stderr, savePhoto) { file, _ -> verify(file) }

    /** p: photo, v: saved video, x: video whose download failed, n: video without any formats. */
    private fun write(kinds: String): File {
        val directory = folder.newFolder()
        kinds.forEachIndexed { index, kind ->
            val number = index + 1
            fun image(name: String, width: Int, height: Int, host: String = CDN) =
                JSONObject().put("url", "$host/$number-$name.jpg").put("width", width).put("height", height)
            val info = JSONObject().put("id", "item$number").put("title", "Post by fixture").put("uploader", "Fixture")
                .put("description", "Fixture caption").put("playlist_id", "Fixture").put("playlist_count", kinds.length)
                .put("duration", if (kind == 'p') JSONObject.NULL else 2.0)
                .put("formats", JSONArray().apply { if (kind == 'v' || kind == 'x') put(JSONObject().put("format_id", "0")) })
                .put("thumbnails", JSONArray().put(image("small", 640, 800)).put(image("crop", 1440, 1440))
                    .put(image("full", 1080, 1350)).put(image("foreign", 4000, 5000, "https://media.invalid/v")))
            File(directory, "video-00$number.info.json").writeText(info.toString())
            if (kind == 'v') File(directory, "video-00$number.mp4").writeText("video")
        }
        return directory
    }

    private companion object {
        const val CDN = "https://scontent.cdninstagram.com/v"
        const val NO_FORMATS = "ERROR: [Instagram] item1: No video formats found!"
    }
}
