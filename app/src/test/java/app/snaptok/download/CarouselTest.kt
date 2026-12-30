package app.snaptok.download

import android.app.Application
import app.snaptok.core.FailurePolicy
import app.snaptok.data.DownloadJob
import app.snaptok.data.FIRST_ITEM_ONLY
import app.snaptok.data.ItemPlace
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
        val photos = requireNotNull(assertThrows(PhotoOnlyPostException::class.java) { collect("ppp") }.post)
        assertEquals("Fixture", photos.id)
        assertEquals("Fixture caption", photos.caption)
        assertEquals(listOf(1, 2, 3).map { "$CDN/$it-full.jpg" }, photos.images.map { it.first() })
    }

    @Test fun everyItemCarriesItsPlaceInThePost() {
        fun place(number: Int, of: Int, id: String = "Instagram:item$number") = ItemPlace("Instagram:Fixture", id, number, of)
        val directory = write("p0v")
        File(directory, "video-003.en.srt").writeText("Hello")
        assertEquals(listOf(place(1, 3), place(3, 3), place(3, 3, "Instagram:item3/en.srt")),
            collect(requireNotNull(readCarousel(directory))).all().map { it.place })
        val photos = requireNotNull(assertThrows(PhotoOnlyPostException::class.java) { collect("pp") }.post)
        assertEquals(listOf("Instagram:item1", "Instagram:item2"), photos.itemIds)
        assertNull("Subtitles of an unknown item replace nothing", subtitlePlace(place(1, 1, ""), File("video.en.srt")))
    }

    @Test fun failedVideoIsNamedAndTheOthersAreKept() {
        val post = collect("pxv", stderr = "$NO_FORMATS\nERROR: unable to download video data: HTTP Error 503: Service Unavailable")
        assertEquals(listOf("photo-1.jpg", "video-003.mp4"), post.files())
        val incomplete = requireNotNull(post.incomplete)
        assertEquals("2 of 3 items were saved. Missing: item 2. The source is temporarily unavailable. Try again later.", incomplete.message)
        assertTrue(FailurePolicy.classify(incomplete.cause).retryable)
    }

    @Test fun failedPhotoIsNamedAndTheOthersAreKept() {
        val post = collect("vpp", savePhoto = { item, _ -> if (item.number == 2) throw PhotoHttpException(403, "Instagram") else photo(item) })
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
        val post = collect("pn", savePhoto = { item, _ -> photos += item.number; photo(item) })
        assertEquals(listOf(1), photos)
        assertEquals("1 of 2 items were saved. Missing: item 2. Instagram did not provide this video.", post.incomplete?.message)
    }

    @Test fun videoWithNeitherFormatsNorDurationIsNotAPhoto() {
        val post = collect("vw")
        assertEquals(listOf("video-001.mp4"), post.files())
        assertEquals("1 of 2 items were saved. Missing: item 2. Instagram did not provide this video.", post.incomplete?.message)
        val unknown = requireNotNull(collect("vu").incomplete)
        assertTrue(unknown.message, unknown.message.endsWith("Instagram did not say whether this item is a photo or a video."))
    }

    @Test fun itemThatTheSourceLeftOutKeepsItsPlaceAndIsMissing() {
        val post = collect("p0v")
        assertEquals(listOf("photo-1.jpg", "video-003.mp4"), post.files())
        assertEquals(listOf(1, 3), post.all().map { it.position })
        assertEquals("2 of 3 items were saved. Missing: item 2. Instagram did not provide this item.", post.incomplete?.message)
    }

    @Test fun postWithAnUnknownNumberOfItemsIsNeverComplete() {
        val post = collect("vv", counted = false)
        assertEquals(2, post.all().size)
        assertEquals("2 items were saved. Instagram did not say how many items this post has. Open the original post to check.", post.incomplete?.message)
        val declared = collect("vv", count = 3)
        assertTrue(declared.incomplete!!.message, declared.incomplete!!.message.startsWith("2 of 3 items were saved. Missing: item 3. "))
    }

    @Test fun secondSourceCanConfirmTheNumberOfItems() {
        val confirmed = collect("vv", counted = false, confirmTotal = { 2 })
        assertEquals(2, confirmed.all().size)
        assertNull(confirmed.incomplete)

        val shortened = collect("vv", counted = false, confirmTotal = { 4 })
        assertEquals(2, shortened.all().size)
        assertEquals("2 of 4 items were saved. Missing: items 3, 4. Instagram did not provide this item.", shortened.incomplete?.message)

        for (unproven in listOf(null, 1)) {
            assertTrue(collect("vv", counted = false, confirmTotal = { unproven }).incomplete!!.message.startsWith("2 items were saved. "))
        }
        val unreachable = requireNotNull(collect("vv", counted = false, confirmTotal = { throw IOException("Connection reset") }).incomplete)
        assertTrue("Asking again can still confirm it", FailurePolicy.classify(unreachable.cause).retryable)
        assertNull(collect("vv", confirmTotal = { error("The first source stated the total") }).incomplete)
    }

    @Test fun engineCheckReadsOnlyItsOwnLines() {
        fun line(index: Int, kind: String, count: String, height: String = "null") =
            "SNAPTOK-CHECK {\"playlist_index\": $index, \"snaptok_kind\": \"$kind\", \"snaptok_count\": $count, \"height\": $height}"
        val good = listOf(line(1, "photo", "3"), line(2, "unavailable", "3"), line(3, "video", "3", "1080"),
            """SNAPTOK-CHECK {"snaptok_kind": "inside", "height": 360}""")
        assertTrue(PluginCheck.passed(good.joinToString("\n")))
        assertTrue(PluginCheck.passed((listOf("Deprecated Feature: fixture") + good + "[debug] done").joinToString("\r\n")))
        val wrong = listOf(
            emptyList(), good.take(2), good + good.last(), good.reversed(),
            good.take(3), good.take(2) + line(3, "video", "3", "720") + good.last(),
            good.map { it.replace("inside", "outside") },
            good.map { it.replace("\"snaptok_count\": 3", "\"snaptok_count\": null") },
            good.take(3) + "SNAPTOK-CHECK {",
        )
        for (lines in wrong) assertFalse(lines.toString(), PluginCheck.passed(lines.joinToString("\n")))
    }

    @Test fun photoAlbumNeedsProofThatEveryItemIsAPhoto() {
        val embedded = PhotoPost("1", "Embed", "", "", List(3) { listOf("$CDN/$it.jpg") })
        fun photos(kinds: String, counted: Boolean = true) =
            assertThrows(PhotoOnlyPostException::class.java) { collect(kinds, counted = counted) }
        assertNotNull(photos("ppp").album(null))
        assertEquals("Fixture caption", photos("ppp").album(embedded)?.title)
        for (unproven in listOf(photos("p0p"), photos("puu"), photos("ppp", counted = false))) {
            assertNull(unproven.album(null))
            assertEquals("The embed lists only photos", embedded.copy(title = "Fixture caption"), unproven.album(embedded))
            assertNull("A shorter embed proves nothing", unproven.album(embedded.copy(images = embedded.images.take(2))))
        }
        val partial = photos("p0p").savePartly()
        assertEquals(listOf("photo-1.jpg", "photo-3.jpg"), partial.files())
        assertTrue(partial.incomplete!!.message.startsWith("2 of 3 items were saved. Missing: item 2. "))
    }

    @Test fun pausedCookiesExplainAWithheldItemButNotAFailedTransfer() {
        val reason = "Cookies Vault is paused"
        assertTrue(reason in collect("vw", cookiesPaused = true).incomplete!!.message)
        assertTrue(reason in collect("vx", stderr = "ERROR: [Instagram] item2: You need to log in", cookiesPaused = true).incomplete!!.message)
        assertFalse(reason in collect("vw").incomplete!!.message)
        assertFalse(reason in collect("vx", stderr = "ERROR: HTTP Error 503: Service Unavailable", cookiesPaused = true).incomplete!!.message)
    }

    @Test fun subtitlesStayWithTheirItem() {
        val directory = write("pvv")
        for (name in listOf("video-002.en.srt", "video-003.en.vtt", "video-003.en-US.vtt", "video-003.en-GB.vtt")) File(directory, name).writeText("subtitle")
        File(directory, "video-002.en-GB.srt").createNewFile()
        val post = collect(requireNotNull(readCarousel(directory)))
        assertEquals(listOf("photo-1.jpg", "video-002.mp4", "video-002.en.srt", "video-003.mp4", "video-003.en-GB.vtt", "video-003.en-US.vtt"), post.files())
        assertEquals(listOf(1, 2, 102, 3, 103, 203), post.all().map { it.position })
        assertEquals(listOf("video-002.en.srt", "video-003.en-GB.vtt", "video-003.en-US.vtt"), post.all().filter { it.subtitle }.map { it.file.name })
        assertTrue(post.extraOutputs[1].title.startsWith("2/3 · ") && post.extraOutputs[1].title.endsWith("(SRT)"))
        assertNull(post.incomplete)
    }

    @Test fun oneSizeLimitCoversTheWholePost() {
        val directory = write("pvvp")
        File(directory, "video-002.mp4").writeText("x".repeat(60))
        File(directory, "video-003.mp4").writeText("x".repeat(50))
        val limits = mutableListOf<Long>()
        val post = collect(requireNotNull(readCarousel(directory)), maxBytes = 100, savePhoto = { item, limit ->
            limits += limit
            File(directory, "photo-${item.number}.jpg").apply { writeText("x".repeat(30)) }
        })
        assertEquals(listOf(40L, 10L), limits)
        assertEquals(listOf("photo-1.jpg", "video-002.mp4", "photo-4.jpg"), post.files())
        assertFalse("A file over the limit must not stay in staging", File(directory, "video-003.mp4").exists())
        assertTrue(post.incomplete!!.message, "Missing: item 3. The media exceeds your file size limit." in post.incomplete!!.message)
    }

    @Test fun subtitlesCountTowardTheSizeLimit() {
        val directory = write("vvv")
        for (number in 1..3) File(directory, "video-00$number.mp4").writeText("x".repeat(40))
        File(directory, "video-002.en.srt").writeText("x".repeat(30))
        val post = collect(requireNotNull(readCarousel(directory)), maxBytes = 100)
        // Item 2 fits only without its subtitles, and leaving them out makes room for item 3.
        assertEquals(listOf("video-001.mp4", "video-003.mp4"), post.files())
        assertFalse(File(directory, "video-002.en.srt").exists())
        assertTrue(post.incomplete!!.message, "Missing: item 2. The media exceeds your file size limit." in post.incomplete!!.message)
        assertTrue(post.all().sumOf { it.file.length() } <= 100)
    }

    @Test fun pickerOffersTheWholePostFirstAndKeepsSourcePositions() {
        fun entries(vararg formats: Int) = JSONArray(formats.map { count ->
            JSONObject().put("title", "Item").put("formats", JSONArray(List(count) { JSONObject() }))
        })
        val choices = wholePostChoices(entries(1, 0, 2), job.url)
        assertEquals(listOf("Whole post", "Item", "Item"), choices.map { it.title })
        assertEquals(listOf(null, 1, 3), choices.map { it.position })
        assertEquals(listOf(1, FIRST_ITEM_ONLY, 3), choices.map { it.index })
        assertEquals(1, wholePostChoices(entries(1), job.url).size)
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
        assertThrows(InterruptedIOException::class.java) { collect("vp", savePhoto = { _, _ -> throw InterruptedIOException() }) }
    }

    @Test fun photoUsesItsLargestUncroppedImageFromInstagramOnly() {
        val item = post("pv").items.first()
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
        assertEquals("video%(playlist_index&-{:03d}|)s%(snaptok_item|)s.%(ext)s", File(whole.value("-o")).name)

        val first = nativeDownloadOptions(job.copy(itemIndex = FIRST_ITEM_ONLY), directory)
        assertEquals("1", first.value("--playlist-items"))
        assertEquals("video%(snaptok_item|)s.%(ext)s", File(first.value("-o")).name)

        // Snapshots of queued jobs keep their meaning: a chosen later item, audio and every other source stay single.
        for (single in listOf(job.copy(itemIndex = 3), job.copy(audioOnly = true),
            job.copy(url = "https://www.instagram.com/reel/Reel_123/"),
            job.copy(url = "https://www.instagram.com/stories/author/1234567890/"),
            job.copy(url = "https://www.tiktok.com/@fixture/video/1234567890"))) {
            val options = nativeDownloadOptions(single, directory)
            assertTrue("--no-playlist" in options)
            assertEquals(single.itemIndex.toString(), options.value("--playlist-items"))
            assertFalse("--ignore-no-formats-error" in options)
            assertEquals("video%(snaptok_item|)s.%(ext)s", File(options.value("-o")).name)
        }
    }

    @Test fun retryClearsNumberedOutputsAndKeepsResumableParts() {
        val directory = write("vv")
        val parts = listOf("video-001.mp4.part", "video-002.f137.mp4", "video-only.mp4")
        parts.forEach { File(directory, it).writeText("partial") }
        clearPreviousNativeOutput(directory)
        assertEquals(parts.sorted(), directory.list().orEmpty().sorted())
    }

    @Test fun filesNamedAfterTheirItemAreFoundWithoutThoseOfAnotherItem() {
        val directory = folder.newFolder()
        val leftovers = listOf("video-001=Item_A.fv.mp4", "video-001=Item_A.fv.mp4.part", "video=Item_A.fv.mp4")
        leftovers.forEach { File(directory, it).writeText("of an earlier attempt") }
        fun info(name: String) = File(directory, "$name.info.json").writeText("{\"id\": \"$name\", \"snaptok_kind\": \"video\", \"snaptok_count\": 2}")
        info("video-001=-Item-B"); info("video-002=Item_A")
        for (name in listOf("video-001=-Item-B.webm", "video-002=Item_A.mp4", "video-002=Item_A.en.srt")) File(directory, name).writeText("new")
        val items = requireNotNull(readCarousel(directory)).items
        assertEquals(listOf("video-001=-Item-B.webm", "video-002=Item_A.mp4"), items.map { it.media?.name })
        assertEquals(listOf("video-002=Item_A.en.srt"), items[1].subtitles.map { it.name })
        clearPreviousNativeOutput(directory)
        assertEquals("Only what the same item could resume stays", leftovers.sorted(), directory.list().orEmpty().sorted())

        // One chosen item of a post.
        info("video=Item_B")
        val chosen = job.copy(itemIndex = 2)
        assertEquals("video=Item_B.mp4", resolveDownloadedMediaFile(directory, chosen).name)
        assertEquals("video=Item_B.m4a", resolveDownloadedMediaFile(directory, chosen.copy(audioOnly = true)).name)
        File(directory, "video=Item_B.opus").writeText("sound")
        assertEquals("video=Item_B.opus", resolveDownloadedMediaFile(directory, chosen.copy(audioOnly = true, audioFormat = "original")).name)
    }

    private fun DownloadedVideo.all() = listOf(this) + extraOutputs
    private fun DownloadedVideo.files() = all().map { it.file.name }
    private fun photo(item: CarouselItem) = File("photo-${item.number}.jpg")
    private fun post(kinds: String) = requireNotNull(readCarousel(write(kinds)))

    private fun collect(
        kinds: String, stdout: String = "", stderr: String = "",
        savePhoto: (CarouselItem, Long) -> File = { item, _ -> photo(item) }, verify: (File) -> Unit = {},
        counted: Boolean = true, count: Int = kinds.length, cookiesPaused: Boolean = false, confirmTotal: () -> Int? = { null },
    ) = collect(requireNotNull(readCarousel(write(kinds, if (counted) count else 0))), stdout, stderr, savePhoto, verify,
        cookiesPaused = cookiesPaused, confirmTotal = confirmTotal)

    private fun collect(
        post: SourcePost, stdout: String = "", stderr: String = "",
        savePhoto: (CarouselItem, Long) -> File = { item, _ -> photo(item) }, verify: (File) -> Unit = {},
        maxBytes: Long = 1_000_000, cookiesPaused: Boolean = false, confirmTotal: () -> Int? = { null },
    ) = collectCarousel(post, stdout, stderr, maxBytes, savePhoto, { file, _ -> verify(file) }, cookiesPaused, confirmTotal)

    /**
     * p: photo, v: saved video, x: video whose download failed, n: video without any formats, w: the same without a duration,
     * u: item of an unknown kind, 0: item that the source left out. A [count] of 0 stands for a source that gave none.
     */
    private fun write(kinds: String, count: Int = kinds.length): File {
        val directory = folder.newFolder()
        kinds.forEachIndexed { index, kind ->
            val number = index + 1
            fun image(name: String, width: Int, height: Int, host: String = CDN) =
                JSONObject().put("url", "$host/$number-$name.jpg").put("width", width).put("height", height)
            val info = JSONObject().put("id", "item$number").put("title", "Post by fixture").put("uploader", "Fixture")
                .put("description", "Fixture caption").put("playlist_id", "Fixture").put("playlist_count", kinds.length)
                .put("duration", if (kind in "pwu0") JSONObject.NULL else 2.0)
                .put("formats", JSONArray().apply { if (kind == 'v' || kind == 'x') put(JSONObject().put("format_id", "0")) })
                .put("thumbnails", JSONArray().put(image("small", 640, 800)).put(image("crop", 1440, 1440))
                    .put(image("full", 1080, 1350)).put(image("foreign", 4000, 5000, "https://media.invalid/v")))
            if (count > 0) {
                val name = when (kind) { 'p' -> "photo"; 'u' -> "unknown"; '0' -> "unavailable"; else -> "video" }
                info.put("snaptok_kind", name).put("snaptok_count", count)
            }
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
