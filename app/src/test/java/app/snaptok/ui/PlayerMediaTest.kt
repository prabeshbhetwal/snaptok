package app.snaptok.ui

import android.app.Application
import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.ui.DefaultTrackNameProvider
import androidx.test.core.app.ApplicationProvider
import app.snaptok.data.DownloadJob
import app.snaptok.data.ItemPlace
import app.snaptok.data.JobStatus
import app.snaptok.data.MediaOutput
import app.snaptok.data.encodeOutputs
import app.snaptok.data.outputs
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PlayerMediaTest {
    private val post = "Instagram:post"
    private fun video(number: Int, of: Int = 2, id: String = "Instagram:item$number") =
        MediaOutput("content://video/$number", "video/mp4", "$number/$of · Post", place = ItemPlace(post, id, number, of))
    private fun subtitle(video: MediaOutput, name: String, type: String = "application/x-subrip") = MediaOutput(
        "${video.uri}/$name", type, "${video.label} (${if (type == "text/vtt") "VTT" else "SRT"})",
        place = video.place!!.copy(id = "${video.place!!.id}/$name"),
    )
    private fun job(vararg outputs: MediaOutput, playing: MediaOutput = outputs.first()) = DownloadJob(
        "job", "https://www.instagram.com/p/post/", title = "Post", status = JobStatus.SAVED, sourceId = post,
        mediaUri = playing.uri, outputsJson = encodeOutputs(outputs.toList()),
    )
    private fun DownloadJob.subtitles() = playingOutput()!!.let { mediaItem(it, sidecarsOf(it)) }.localConfiguration!!.subtitleConfigurations

    @Test fun eachVideoOfAPostGetsOnlyItsOwnSubtitlesInOrder() {
        val first = video(1)
        val second = video(2)
        val firstSubtitle = subtitle(first, "en.srt")
        val original = subtitle(second, "en-orig.vtt", "text/vtt")
        val british = subtitle(second, "en-GB.srt")
        // Item 1 must not match item 10, whose id starts with the same characters.
        val tenth = video(10, id = "Instagram:item10")
        val all = arrayOf(first, firstSubtitle, second, original, british, tenth, subtitle(tenth, "en.srt"))
        assertEquals(listOf(firstSubtitle.uri), job(*all).subtitles().map { it.uri.toString() })
        val tracks = job(*all, playing = second).subtitles()
        assertEquals(listOf(original.uri, british.uri), tracks.map { it.uri.toString() })
        assertEquals(listOf("text/vtt", "application/x-subrip"), tracks.map { it.mimeType })
        assertEquals(listOf("English (original)", "English (United Kingdom)"), tracks.map { it.label })
        assertEquals(listOf(C.SELECTION_FLAG_DEFAULT, 0), tracks.map { it.selectionFlags })
    }

    @Test fun twoFormatsOfOneLanguageAreToldApart() {
        val video = video(1, 1)
        val tracks = job(video, subtitle(video, "en.srt"), subtitle(video, "en.vtt", "text/vtt")).subtitles()
        assertEquals(listOf("English · SRT", "English · VTT"), menuRows(tracks))
    }

    /** The rows of Media3's own menu, which names a track by its language first and by its label only without one. */
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun menuRows(tracks: List<MediaItem.SubtitleConfiguration>): List<String> {
        val names = DefaultTrackNameProvider(ApplicationProvider.getApplicationContext<Context>().resources)
        return tracks.map {
            names.getTrackName(Format.Builder().setSampleMimeType(it.mimeType).setLanguage(it.language).setLabel(it.label)
                .setSelectionFlags(it.selectionFlags).setRoleFlags(it.roleFlags).build())
        }
    }

    @Test fun onlyTheSubtitleThatFailedIsDropped() {
        val video = video(1, 1)
        val srt = subtitle(video, "en.srt")
        val vtt = subtitle(video, "en.vtt", "text/vtt")
        assertEquals(listOf(vtt), listOf(srt, vtt).withoutFailed(srt.uri))
        assertEquals(emptyList<MediaOutput>(), listOf(vtt).withoutFailed(vtt.uri))
        assertNull("A failing video says nothing about its subtitles", listOf(srt, vtt).withoutFailed(video.uri))
    }

    @Test fun olderEntriesMatchSubtitlesByTheirLabelsAndNeverGuess() {
        val first = MediaOutput("content://1", "video/mp4", "2 items · Post")
        val second = MediaOutput("content://2", "video/mp4", "2/2 · Post")
        val secondSubtitle = MediaOutput("content://2s", "application/x-subrip", "2/2 · Post (SRT)")
        assertTrue(job(first, second, secondSubtitle).subtitles().isEmpty())
        assertEquals(listOf(secondSubtitle.uri), job(first, second, secondSubtitle, playing = second).subtitles().map { it.uri.toString() })

        val single = MediaOutput("content://3", "video/mp4", "Clip")
        val plain = MediaOutput("content://3s", "text/vtt", "Clip (VTT)")
        assertEquals(listOf("Subtitles"), job(single, plain).subtitles().map { it.label })
        assertTrue("Two videos and no number", job(first, second, plain).subtitles().isEmpty())
    }

    @Test fun aSubtitleKeptFromAnEarlierSaveDoesNotReplaceTheCurrentOne() {
        val video = video(1, 1)
        val current = subtitle(video, "en.srt")
        val kept = current.copy(uri = "content://old", kept = true)
        assertEquals(listOf(current.uri), job(video, kept, current).subtitles().map { it.uri.toString() })
        assertTrue("A replaced video without new subtitles has none", job(video, kept).subtitles().isEmpty())
        val keptVideo = video.copy(uri = "content://old-video", kept = true)
        assertEquals(listOf(kept.uri), job(video, keptVideo, kept, playing = keptVideo).subtitles().map { it.uri.toString() })
    }

    @Test fun sharingTheOpenFileNeverAttachesTheRestOfThePost() {
        val kept = video(2).copy(kept = true)
        val entry = job(video(1), subtitle(video(1), "en.srt"), kept, playing = kept)
        val shared = entry.only(entry.playingOutput()!!)
        assertEquals(kept.uri, shared.mediaUri)
        assertEquals(listOf(kept.uri), shared.outputs().map { it.uri })
    }

    @Test fun videoWindowReopensOnlyTheRequestedSavedFile() {
        val first = video(1)
        val second = video(2)
        val unfinished = video(3, 3).copy(unfinished = true)
        val captions = subtitle(second, "en.srt")
        val audio = MediaOutput("content://audio", "audio/mp4", "Audio")
        val entry = job(first, second, unfinished, captions, audio)
        val selected = entry.forVideoPlayback(second.uri)!!
        assertEquals(second.uri, selected.playingOutput()?.uri)
        assertEquals(listOf(captions.uri), selected.subtitles().map { it.uri.toString() })
        for (invalid in listOf(unfinished, captions, audio, video(4, 4))) {
            assertNull(entry.forVideoPlayback(invalid.uri))
        }
        assertNull(entry.copy(status = JobStatus.FAILED).forVideoPlayback(first.uri))
        for (state in listOf(JobStatus.FAILED, JobStatus.CANCELLED)) {
            val interrupted = entry.copy(status = state, mediaUri = null)
            assertEquals(second.uri, interrupted.forVideoPlayback(second.uri)?.mediaUri)
            assertNull(interrupted.forVideoPlayback(unfinished.uri))
            assertNull(interrupted.forVideoPlayback("content://unrelated"))
        }
        assertNull(entry.copy(audioOnly = true).forVideoPlayback(first.uri))
    }

    @Test fun pictureInPictureUsesTheVideoAspectWithinAndroidBounds() {
        assertNull(pipAspectRatio(0, 480, 1f))
        assertNull(pipAspectRatio(640, 480, Float.NaN))
        assertEquals(1.5f, pipAspectRatio(600, 400, 1f)!!.toFloat(), .001f)
        assertEquals(.75f, pipAspectRatio(600, 400, .5f)!!.toFloat(), .001f)
        assertTrue(pipAspectRatio(100, 800, 1f)!!.toFloat() >= 1f / 2.39f)
        assertTrue(pipAspectRatio(800, 100, 1f)!!.toFloat() <= 2.39f)
    }

    @Test fun portraitVideoSwipesKeepTheirSideAndClampTheLevel() {
        val brightness = verticalPlayerSwipe(120f, 400, dx = 10f, dy = -50f)
        val volume = verticalPlayerSwipe(280f, 400, dx = -20f, dy = 100f)
        assertEquals(PlayerLevel.Brightness, brightness)
        assertEquals(PlayerLevel.Volume, volume)
        assertNull(verticalPlayerSwipe(120f, 400, dx = 70f, dy = 10f))
        assertEquals(.75f, brightness!!.swipedValue(.5f, 100f, 400), .001f)
        assertEquals(.05f, brightness.swipedValue(.5f, -600f, 400), .001f)
        assertEquals(0f, volume!!.swipedValue(.5f, -600f, 400), .001f)
        assertEquals(1f, volume.swipedValue(.5f, 600f, 400), .001f)
    }

    @Test fun aSubtitleIsNeverOpenedAsMedia() {
        val subtitle = subtitle(video(1), "en.srt")
        assertNull(job(subtitle).playingOutput())
        assertEquals(video(1), job(subtitle, video(1)).playingOutput())
        val legacy = DownloadJob("old", "https://www.tiktok.com/@a/video/1", title = "Old", status = JobStatus.SAVED, mediaUri = "content://old")
        assertEquals("content://old", legacy.playingOutput()!!.uri)
    }

    @Test fun positionsBelongToOneFileAndAnOldOneIsUsedOnlyWhereItIsClear() {
        val store = ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("positions-test", Context.MODE_PRIVATE)
        store.edit().clear().putLong("job", 9_000L).commit()
        val positions = PlaybackPositions(store)
        val album = job(video(1), video(2))
        assertEquals("The old value may belong to either video", 0L, positions.load(album, video(1)))
        val single = job(video(1), subtitle(video(1), "en.srt"))
        assertEquals(9_000L, positions.load(single, video(1)))

        positions.save(album, video(1), 5_000L)
        positions.save(album, video(2), 7_000L)
        assertEquals(5_000L, positions.load(album, video(1)))
        assertEquals(7_000L, positions.load(album, video(2)))
        positions.save(single, video(1), 0L)
        assertEquals("A finished video starts again, not at the old value", 0L, positions.load(single, video(1)))
    }

    @Test fun errorsSayWhatToDo() {
        assertTrue(playbackProblem(PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND).message.contains("folder"))
        assertTrue(playbackProblem(PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES).message.contains("format"))
        assertTrue(playbackProblem(PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED).message.contains("format"))
        assertTrue(playbackProblem(PlaybackException.ERROR_CODE_UNSPECIFIED).canRetry)
    }

    @Test fun speedsReadNaturally() = assertEquals(listOf("0.5×", "1×", "1.25×", "2×"), listOf(.5f, 1f, 1.25f, 2f).map(::speedLabel))
}
