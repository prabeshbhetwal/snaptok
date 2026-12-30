package app.snaptok.data

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.snaptok.awaitOrFail
import app.snaptok.overlay.badge
import app.snaptok.runBounded
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LinkSubmissionTest {
    private lateinit var db: DownloadDatabase
    private lateinit var dao: DownloadDao
    private lateinit var submission: LinkSubmission
    private var settings = DownloadSettings()
    private var playlist = (1..80).map(::video)
    private var capReached = false
    private var unavailable = 0
    private var unreadable = false
    private var cancelWhileReading = false
    private var schedulingFails: (Int) -> Boolean = { false }
    private var onSchedule: suspend () -> Unit = {}
    private var onLookedUp: () -> Unit = {}
    private var onOptions: () -> Unit = {}
    private var scheduleCalls = 0
    private var scheduled = 0
    private val requestedCaps = mutableListOf<Int>()

    @Before fun setup() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), DownloadDatabase::class.java).build()
        dao = db.downloads()
        val scheduler = object : DownloadScheduler {
            override suspend fun schedule(id: String, replace: Boolean) {
                check(!schedulingFails(++scheduleCalls))
                onSchedule()
                scheduled++
            }
            override suspend fun cancel(id: String) = Unit
        }
        val stored = dao
        val watched = object : DownloadDao by stored {
            override suspend fun findRequest(key: String) = stored.findRequest(key).also { onLookedUp() }
            override suspend fun requestOptions(id: String, options: DownloadOptions) {
                onOptions()
                stored.requestOptions(id, options)
            }
        }
        submission = LinkSubmission(
            queue = DownloadQueue(watched, scheduler, skipDuplicates = { settings.skipDuplicates }),
            settings = { settings },
            optionsFor = { DownloadOptions() },
            playlistItems = { _, cap, _ ->
                requestedCaps += cap
                check(!unreadable)
                if (cancelWhileReading) currentCoroutineContext()[Job]?.cancel()
                PlaylistItems(playlist, capReached, unavailable)
            },
            playlistFailure = { "Could not read the playlist queue." },
        )
    }

    @After fun teardown() { db.close() }

    @Test fun audioBatchLeavesExplicitPhotoPostsForReview() = runBlocking {
        val photo = "https://www.tiktok.com/@sample/photo/1234567890"
        val result = submission.saveBatch(listOf(photo, video(1))) { DownloadOptions(audioOnly = true) }
        assertEquals(listOf(photo), result.leftover)
        assertTrue(result.message.contains("Audio only"))
        val queued = dao.incomplete().single()
        assertEquals(video(1), queued.url)
        assertTrue(queued.audioOnly)
    }

    private fun whole(cap: Int = 50) { settings = DownloadSettings(playlistMode = "whole", playlistCap = cap) }
    private suspend fun tap(url: String) = submission.submit(url, mayExpand = true)

    // The floating button once searched messages for "queue" and showed failures as queued.
    @Test fun failureMentioningTheQueueGetsAFailureBadge() = runBlocking {
        schedulingFails = { true }
        val result = tap(video(1))
        assertTrue(result.message.contains("queue"))
        assertEquals(SaveOutcome.FAILED, result.outcome)
        assertEquals("!", result.outcome.badge())
    }

    @Test fun queuedAndAlreadySavedAreTypedByTheQueue() = runBlocking {
        val queued = tap(video(1))
        assertEquals(SaveOutcome.QUEUED, queued.outcome)
        assertEquals("+", queued.outcome.badge())
        dao.saved(dao.incomplete().single().id, "Video", "content://media/1")
        val saved = tap(video(1))
        assertEquals(SaveOutcome.SAVED, saved.outcome)
        assertEquals("✓", saved.outcome.badge())
    }

    // The row is inserted before scheduling fails, so reading rows back looked like success.
    @Test fun playlistThatCannotBeScheduledIsNotReportedAsQueued() = runBlocking {
        whole()
        schedulingFails = { true }
        val result = tap(PLAYLIST)
        assertEquals(SaveOutcome.FAILED, result.outcome)
        assertTrue(dao.incomplete().isNotEmpty())
    }

    @Test fun partlyScheduledPlaylistSaysHowManyFailed() = runBlocking {
        whole()
        playlist = (1..3).map(::video)
        schedulingFails = { it == 2 }
        val result = tap(PLAYLIST)
        assertEquals(SaveOutcome.FAILED, result.outcome)
        assertEquals("Queued 2 playlist items. 1 could not be queued.", result.message)
    }

    @Test fun wholePlaylistSettingQueuesNoMoreThanTheLimit() = runBlocking {
        whole(25)
        var announced = false
        val result = submission.submit(PLAYLIST, mayExpand = true) { announced = true }
        assertTrue(announced)
        assertEquals(listOf(25), requestedCaps)
        assertEquals((1..25).map(::video).toSet(), dao.incomplete().map { it.url }.toSet())
        assertEquals("Queued 25 playlist items (playlist limit 25)", result.message)
    }

    // The engine read up to the limit, then entries without a link were dropped.
    @Test fun limitIsReportedWhenTheReadStoppedThereWithFewerUsableItems() = runBlocking {
        whole(10)
        playlist = (1..7).map(::video)
        capReached = true
        assertEquals("Queued 7 playlist items (playlist limit 10)", tap(PLAYLIST).message)
    }

    @Test fun limitIsReportedWhenNothingReadWasUsable() = runBlocking {
        whole(10)
        playlist = emptyList()
        capReached = true
        val result = tap(PLAYLIST)
        assertEquals(SaveOutcome.FAILED, result.outcome)
        assertEquals("No downloadable items found in this playlist (playlist limit 10)", result.message)
        assertTrue(submission.saveBatch(listOf(PLAYLIST)) { DownloadOptions() }.message.contains("Playlist limit 10 reached"))
    }

    @Test fun unavailablePlaylistEntriesRemainVisibleWhenNoneCanBeSaved() = runBlocking {
        whole()
        playlist = emptyList()
        unavailable = 3
        val result = tap(PLAYLIST)
        assertEquals(SaveOutcome.FAILED, result.outcome)
        assertTrue(result.message.contains("could not read 3"))
        assertTrue(dao.all().isEmpty())
    }

    @Test fun emptyPlaylistIsNotSavedAsASingleLink() = runBlocking {
        whole()
        playlist = emptyList()
        val result = tap(PLAYLIST)
        assertEquals(SaveOutcome.FAILED, result.outcome)
        assertEquals(LinkSubmission.EMPTY_PLAYLIST, result.message)
        assertTrue(dao.all().isEmpty())
    }

    @Test fun playlistIsNotExpandedUnlessTheCallerMay() = runBlocking {
        whole()
        val result = submission.submit(PLAYLIST)
        assertEquals(SaveOutcome.NEEDS_ACTION, result.outcome)
        assertTrue(requestedCaps.isEmpty())
        assertTrue(dao.all().isEmpty())
    }

    @Test fun askSettingQueuesNothingUntilTheUserChooses() = runBlocking {
        val result = tap(PLAYLIST)
        assertEquals(SaveOutcome.NEEDS_ACTION, result.outcome)
        assertTrue(dao.all().isEmpty())
        assertTrue(requestedCaps.isEmpty())
    }

    @Test fun aPlaylistLinkAsksInSingleModeToo() = runBlocking {
        settings = DownloadSettings(playlistMode = "single")
        listOf(true, false).forEach { mayExpand ->
            assertEquals(SaveOutcome.NEEDS_ACTION, submission.submit(PLAYLIST, mayExpand).outcome)
        }
        assertTrue(dao.all().isEmpty())
        assertTrue(requestedCaps.isEmpty())
    }

    @Test fun aVideoOpenedFromAPlaylistIsOneJobUnlessWholePlaylistsAreChosen() = runBlocking {
        listOf("single" to "dQw4w9WgXcQ", "ask" to "aQw4w9WgXcQ").forEach { (mode, id) ->
            settings = DownloadSettings(playlistMode = mode)
            assertEquals(SaveOutcome.QUEUED, tap("https://www.youtube.com/watch?v=$id&list=PLrAXtmErZgOeiKm4sgNOknGvNjby9efdf").outcome)
        }
        assertEquals(2, dao.incomplete().size)
        assertTrue(requestedCaps.isEmpty())
    }

    @Test fun unreadablePlaylistFailsWithoutAJob() = runBlocking {
        whole()
        unreadable = true
        assertEquals(SaveOutcome.FAILED, tap(PLAYLIST).outcome)
        assertTrue(dao.all().isEmpty())
    }

    @Test fun cancellingDuringTheReadQueuesNothing() = runBlocking {
        whole()
        cancelWhileReading = true
        launch { tap(PLAYLIST) }.join()
        assertTrue(dao.all().isEmpty())
    }

    @Test fun cancellingStopsBeforeTheNextItemAndKeepsTheStartedOne() = runBlocking {
        whole()
        lateinit var running: Job
        onSchedule = { running.cancel(); yield() }
        running = launch(start = CoroutineStart.LAZY) { tap(PLAYLIST) }
        running.join()
        assertEquals(1, dao.all().size)
        assertEquals(1, scheduled)
    }

    @Test fun aSingleLinkIsScheduledEvenWhenItsCallerIsCancelled() = runBlocking {
        lateinit var running: Job
        onSchedule = { running.cancel(); yield() }
        running = launch(start = CoroutineStart.LAZY) { tap(video(1)) }
        running.join()
        assertEquals(1, dao.all().size)
        assertEquals(1, scheduled)
    }

    /** Runs [save] until it waits behind another save that holds the queue, cancels it, then lets the other one finish. */
    private suspend fun CoroutineScope.cancelBehindAnotherSave(save: suspend () -> Unit) {
        val holding = CountDownLatch(1)
        val release = CompletableDeferred<Unit>()
        onSchedule = { holding.countDown(); release.await() }
        val holder = launch { submission.save(video(90), DownloadOptions()) }
        holding.awaitOrFail("the first save held the queue")
        // Unconfined runs up to the first suspension, which is the wait for the queue.
        val waiting = launch(Dispatchers.Unconfined) { save() }
        assertTrue(waiting.isActive)
        waiting.cancel()
        release.complete(Unit)
        holder.join()
        waiting.join()
    }

    @Test fun cancellingAPlaylistBehindAnotherSaveQueuesNoneOfIt() = runBounded {
        whole()
        cancelBehindAnotherSave { tap(PLAYLIST) }
        assertEquals(listOf(50), requestedCaps)
        assertEquals(listOf(video(90)), dao.all().map { it.url })
        assertEquals(1, scheduled)
    }

    @Test fun aSingleLinkCancelledBehindAnotherSaveIsStillScheduled() = runBounded {
        cancelBehindAnotherSave { tap(video(1)) }
        assertEquals(setOf(video(90), video(1)), dao.all().map { it.url }.toSet())
        assertEquals(2, scheduled)
    }

    @Test fun cancellingAPlaylistJustBeforeTheWriteChangesNothing() = runBounded {
        whole()
        playlist = listOf(video(1))
        lateinit var running: Job
        var lookups = 0
        suspend fun cancelledAfterLookup(number: Int) {
            lookups = 0
            running = launch(start = CoroutineStart.LAZY) { tap(PLAYLIST) }
            onLookedUp = { if (++lookups == number) running.cancel() }
            running.join()
            // A cancelled save may still finish a fast lookup. What matters is that it writes nothing, checked below.
            assertTrue("The save was cancelled after lookup $number", lookups >= number)
        }
        for (number in 1..3) cancelledAfterLookup(number)
        assertTrue(dao.all().isEmpty())
        lookups = 0
        onLookedUp = { lookups++ }
        tap(PLAYLIST)
        assertEquals("The last lookup before the write is the third", 3, lookups)
        dao.failed(dao.all().single().id, JobStatus.FAILED, "Fixture")
        val failed = dao.all().single()
        for (number in 1..3) cancelledAfterLookup(number)
        assertEquals(failed, dao.all().single())
        assertEquals(1, scheduled)
    }

    @Test fun aPlaylistItemWhoseWriteHasStartedIsQueuedAgainWhenCancelled() = runBounded {
        whole()
        playlist = listOf(video(1))
        tap(PLAYLIST)
        dao.failed(dao.all().single().id, JobStatus.FAILED, "Fixture")
        lateinit var running: Job
        onOptions = { running.cancel() }
        running = launch(start = CoroutineStart.LAZY) { tap(PLAYLIST) }
        running.join()
        assertEquals(JobStatus.QUEUED, dao.all().single().status)
        assertEquals(2, scheduled)
    }

    @Test fun batchLimitCoversEveryPlaylistAndPastedLinkTogether() = runBlocking {
        whole(5)
        playlist = (10..12).map(::video)
        val second = "$PLAYLIST-second"
        val result = submission.saveBatch(listOf(video(1), PLAYLIST, second, "$PLAYLIST-third")) { DownloadOptions() }
        // One pasted link, three from the first playlist and one from the second.
        assertEquals(listOf(4, 1), requestedCaps)
        assertEquals(setOf(video(1), video(10), video(11), video(12)), dao.incomplete().map { it.url }.toSet())
        assertEquals(listOf("$PLAYLIST-third"), result.leftover)
        assertTrue(result.message.contains("Playlist limit 5 reached"))
    }

    @Test fun pastedLinksAreNeverDroppedEvenPastTheLimit() = runBlocking {
        whole(5)
        val pasted = (1..6).map(::video)
        val result = submission.saveBatch(listOf(PLAYLIST) + pasted) { DownloadOptions() }
        assertEquals(pasted.toSet(), dao.incomplete().map { it.url }.toSet())
        assertTrue(requestedCaps.isEmpty())
        assertEquals(listOf(PLAYLIST), result.leftover)
        assertEquals(
            "6 links processed. Existing saves were kept. · The links you pasted already use the playlist limit of 5. · " +
                "1 playlist link was not read.",
            result.message,
        )
    }

    // Pasting in SnapTok is a deliberate choice under the Single item setting, unlike a one-tap save.
    @Test fun batchInSingleModeStillSavesOneItemPerPlaylist() = runBlocking {
        settings = DownloadSettings(playlistMode = "single")
        submission.saveBatch(listOf(video(1), PLAYLIST)) { DownloadOptions() }
        assertEquals(setOf(video(1), PLAYLIST), dao.incomplete().map { it.url }.toSet())
        assertTrue(requestedCaps.isEmpty())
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
