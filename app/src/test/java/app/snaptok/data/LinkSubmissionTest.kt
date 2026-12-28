package app.snaptok.data

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.snaptok.overlay.badge
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LinkSubmissionTest {
    private lateinit var db: DownloadDatabase
    private lateinit var dao: DownloadDao
    private lateinit var submission: LinkSubmission
    private var settings = DownloadSettings()
    private var playlist = (1..80).map(::video)
    private var unreadable = false
    private var schedulingFails = false
    private val requestedCaps = mutableListOf<Int>()

    @Before fun setup() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), DownloadDatabase::class.java).build()
        dao = db.downloads()
        val scheduler = object : DownloadScheduler {
            override suspend fun schedule(id: String, replace: Boolean) { check(!schedulingFails) }
            override suspend fun cancel(id: String) = Unit
        }
        submission = LinkSubmission(
            queue = DownloadQueue(dao, scheduler, skipDuplicates = { settings.skipDuplicates }),
            dao = dao,
            settings = { settings },
            optionsFor = { DownloadOptions() },
            playlistItems = { _, cap, _ -> requestedCaps += cap; check(!unreadable); playlist },
            playlistFailure = { "Could not read the playlist queue." },
        )
    }

    @After fun teardown() { db.close() }

    // The floating button once searched messages for "queue" and showed failures as queued.
    @Test fun failureMentioningTheQueueGetsAFailureBadge() = runBlocking {
        schedulingFails = true
        val result = submission.submit(video(1))
        assertTrue(result.message.contains("queue"))
        assertEquals(SaveOutcome.FAILED, result.outcome)
        assertEquals("!", result.outcome.badge())
    }

    @Test fun queuedAndAlreadySavedAreTypedFromTheJob() = runBlocking {
        val queued = submission.submit(video(1))
        assertEquals(SaveOutcome.QUEUED, queued.outcome)
        assertEquals("+", queued.outcome.badge())
        dao.saved(dao.incomplete().single().id, "Video", "content://media/1")
        val saved = submission.submit(video(1))
        assertEquals(SaveOutcome.SAVED, saved.outcome)
        assertEquals("✓", saved.outcome.badge())
    }

    @Test fun wholePlaylistSettingQueuesNoMoreThanTheLimit() = runBlocking {
        settings = DownloadSettings(playlistMode = "whole", playlistCap = 25)
        var announced = false
        val result = submission.submit(PLAYLIST) { announced = true }
        assertTrue(announced)
        assertEquals(listOf(25), requestedCaps)
        assertEquals((1..25).map(::video).toSet(), dao.incomplete().map { it.url }.toSet())
        assertEquals(SaveOutcome.QUEUED, result.outcome)
        assertEquals("Queued 25 playlist items (playlist limit 25)", result.message)
    }

    @Test fun askSettingQueuesNothingUntilTheUserChooses() = runBlocking {
        val result = submission.submit(PLAYLIST)
        assertEquals(SaveOutcome.NEEDS_ACTION, result.outcome)
        assertTrue(dao.incomplete().isEmpty())
        assertTrue(requestedCaps.isEmpty())
    }

    @Test fun singleSettingAndVideoOpenedFromAPlaylistQueueOneJob() = runBlocking {
        settings = DownloadSettings(playlistMode = "single")
        submission.submit(PLAYLIST)
        assertEquals(1, dao.incomplete().size)
        settings = DownloadSettings(playlistMode = "ask")
        submission.submit("https://www.youtube.com/watch?v=dQw4w9WgXcQ&list=PLrAXtmErZgOeiKm4sgNOknGvNjby9efdf")
        assertEquals(2, dao.incomplete().size)
        assertTrue(requestedCaps.isEmpty())
    }

    @Test fun unreadablePlaylistFailsWithoutAJob() = runBlocking {
        settings = DownloadSettings(playlistMode = "whole")
        unreadable = true
        val result = submission.submit(PLAYLIST)
        assertEquals(SaveOutcome.FAILED, result.outcome)
        assertTrue(dao.incomplete().isEmpty())
    }

    @Test fun batchExpandsPlaylistsWhenWholeIsChosen() = runBlocking {
        settings = DownloadSettings(playlistMode = "whole", playlistCap = 3)
        playlist = (10..20).map(::video)
        val result = submission.saveBatch(listOf(video(1), PLAYLIST)) { DownloadOptions() }
        assertEquals((listOf(1, 10, 11, 12)).map(::video).toSet(), dao.incomplete().map { it.url }.toSet())
        assertTrue(result.leftover.isEmpty())
        assertTrue(result.message.contains("playlist limit 3"))
    }

    @Test fun batchKeepsPlaylistsThatNeedAChoice() = runBlocking {
        val result = submission.saveBatch(listOf(video(1), PLAYLIST)) { DownloadOptions() }
        assertEquals(listOf(video(1)), dao.incomplete().map { it.url })
        assertEquals(listOf(PLAYLIST), result.leftover)
        assertTrue(result.message.contains("needs a choice"))
    }

    private companion object {
        const val PLAYLIST = "https://www.youtube.com/playlist?list=PLrAXtmErZgOeiKm4sgNOknGvNjby9efdf"
        fun video(number: Int) = "https://www.tiktok.com/@author/video/${1_234_567_000 + number}"
    }
}
