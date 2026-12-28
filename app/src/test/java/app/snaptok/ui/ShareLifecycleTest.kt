package app.snaptok.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import app.snaptok.SnapTokApplication
import app.snaptok.data.DownloadOptions
import app.snaptok.data.DownloadQueue
import app.snaptok.data.DownloadScheduler
import app.snaptok.data.LinkSubmission
import app.snaptok.data.PlaylistItems
import app.snaptok.data.SaveOutcome
import app.snaptok.data.linkSubmissionFactory
import app.snaptok.overlay.CurrentPostCapture
import app.snaptok.overlay.FloatingFeedback
import app.snaptok.overlay.FloatingSaveService
import app.snaptok.overlay.SaveClipboardActivity
import app.snaptok.overlay.SaveFeedback
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/** Leaving, returning to and recreating the save screens, with a stand-in for the extractor. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = SnapTokApplication::class)
class ShareLifecycleTest {
    private lateinit var application: SnapTokApplication
    private val container get() = application.container
    private val original = linkSubmissionFactory
    private val items = CompletableDeferred<List<String>>()
    @Volatile private var reading = false
    @Volatile private var cancelled = false
    @Volatile private var scheduleCalls = 0
    private var schedulingFails = false
    private var hold: CompletableDeferred<Unit>? = null

    @Before fun setup() {
        application = ApplicationProvider.getApplicationContext()
        // Progress spinners would otherwise ask for frames without end.
        Settings.Global.putFloat(application.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        WorkManagerTestInitHelper.initializeTestWorkManager(application,
            Configuration.Builder().setExecutor(SynchronousExecutor()).build())
        val scheduler = object : DownloadScheduler {
            override suspend fun schedule(id: String, replace: Boolean) {
                scheduleCalls++
                hold?.await()
                check(!schedulingFails)
            }
            override suspend fun cancel(id: String) = Unit
        }
        linkSubmissionFactory = { container ->
            LinkSubmission(
                queue = DownloadQueue(container.dao, scheduler),
                settings = { container.preferences.snapshot() },
                optionsFor = { container.preferences.optionsFor(it) },
                playlistItems = { _, _, _ ->
                    reading = true
                    try {
                        PlaylistItems(items.await())
                    } catch (error: CancellationException) {
                        cancelled = true
                        throw error
                    }
                },
                playlistFailure = { "Could not read the playlist." },
            )
        }
    }

    @After fun teardown() {
        linkSubmissionFactory = original
        hold?.complete(Unit)
        container.scope.cancel()
        CurrentPostCapture.tickets.clear()
        CurrentPostCapture.busy.value = false
        WorkManagerTestInitHelper.closeWorkDatabase()
        container.database.close()
    }

    /** Lets due work and a few screen frames run, so what is on screen has caught up. */
    private fun settle() { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50)) }

    private fun settings(shareMode: String = "instant", playlistMode: String = "ask") = runBlocking {
        container.preferences.update { it.copy(shareMode = shareMode, playlistMode = playlistMode) }
    }

    private fun jobs() = runBlocking { container.dao.all() }

    private fun await(what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!condition()) {
            check(System.currentTimeMillis() < end) { "Timed out waiting for $what" }
            settle()
            Thread.sleep(10)
        }
    }

    private fun share(url: String) = Intent(application, ShareActivity::class.java)
        .setAction(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, url)

    private fun open(intent: Intent, state: Bundle? = null) =
        Robolectric.buildActivity(ShareActivity::class.java, intent)
            .let { if (state == null) it.setup() else it.setup(state) }
            .also { settle() }

    private fun readClipboard(text: String, floatingTap: Boolean): SaveClipboardActivity {
        application.getSystemService(ClipboardManager::class.java)
            .setPrimaryClip(ClipData.newPlainText("Post", text))
        val intent = Intent(application, SaveClipboardActivity::class.java)
        if (floatingTap) intent.putExtra(SaveClipboardActivity.EXTRA_FLOATING_TAP, true)
        val controller = Robolectric.buildActivity(SaveClipboardActivity::class.java, intent).setup()
        controller.windowFocusChanged(true)
        settle()
        return controller.get()
    }

    private fun assertReadCancelled() {
        await("the read to be cancelled") { cancelled }
        items.complete(listOf(VIDEO))
        settle()
        assertTrue(jobs().isEmpty())
    }

    @Test fun backDuringAClipboardPlaylistReadCancelsIt() {
        settings(playlistMode = "whole")
        val activity = readClipboard(PLAYLIST, floatingTap = true)
        await("the playlist read") { reading }
        activity.onBackPressedDispatcher.onBackPressed()
        assertReadCancelled()
        assertTrue(activity.isFinishing)
    }

    @Test fun turningFloatingSaveOffCancelsItsPlaylistRead() {
        settings(playlistMode = "whole")
        readClipboard(PLAYLIST, floatingTap = true)
        await("the playlist read") { reading }
        Robolectric.buildService(FloatingSaveService::class.java).create().destroy()
        assertReadCancelled()
    }

    @Test fun clipboardPlaylistFromElsewhereOpensTheSheetInstead() {
        settings(playlistMode = "whole")
        val activity = readClipboard(PLAYLIST, floatingTap = false)
        await("the sheet") { activity.isFinishing }
        assertEquals(ShareActivity::class.java.name, shadowOf(activity).nextStartedActivity?.component?.className)
        assertFalse(reading)
    }

    @Test fun emptyClipboardPublishesItsOutcome() {
        FloatingFeedback.latest.value = SaveFeedback("", SaveOutcome.WORKING, 0)
        readClipboard("", floatingTap = true)
        assertEquals("Copy a supported media link first.", FloatingFeedback.latest.value.text)
        assertEquals(SaveOutcome.NEEDS_ACTION, FloatingFeedback.latest.value.outcome)
    }

    @Test fun aLeftOverCaptureReaderLeavesTheNewerCaptureAlone() {
        CurrentPostCapture.busy.value = true
        CurrentPostCapture.tickets.issue("newer", System.currentTimeMillis(), SystemClock.elapsedRealtime())
        val intent = Intent(application, SaveClipboardActivity::class.java)
            .putExtra(CurrentPostCapture.EXTRA_TOKEN, "older")
        Robolectric.buildActivity(SaveClipboardActivity::class.java, intent).create().destroy()
        assertTrue(CurrentPostCapture.busy.value)
        assertTrue(CurrentPostCapture.tickets.owns("newer"))
    }

    @Test fun backWithAnotherShareWaitingCancelsThePlaylistRead() {
        settings(shareMode = "sheet", playlistMode = "whole")
        val controller = open(share(VIDEO))
        controller.newIntent(share(PLAYLIST))
        settle()
        val activity = controller.get()
        activity.saveFromSheet(activity.pendingShares.last(), DownloadOptions(), wholePlaylist = true)
        await("the playlist read") { reading }
        activity.onBackPressedDispatcher.onBackPressed()
        assertReadCancelled()
        assertFalse(activity.isFinishing)
        assertEquals(listOf(VIDEO), activity.pendingShares.map { it.link })
    }

    @Test fun aFailedShareIsNotSubmittedAgainAfterRecreation() {
        schedulingFails = true
        val first = open(share(VIDEO))
        await("the failure") { first.get().pendingShares.single().error != null }
        val state = Bundle()
        first.saveInstanceState(state).pause().stop().destroy()
        val restored = open(share(VIDEO), state).get()
        assertNotNull(restored.pendingShares.single().error)
        assertEquals(1, scheduleCalls)
    }

    @Test fun aShareThatReachedTheQueueIsNotOfferedAgainAfterRecreation() {
        hold = CompletableDeferred()
        val first = open(share(VIDEO))
        await("the job") { scheduleCalls == 1 }
        val state = Bundle()
        first.saveInstanceState(state).pause().stop().destroy()
        val restored = open(share(VIDEO), state).get()
        await("the queue check") { restored.isFinishing }
        assertEquals(1, scheduleCalls)
    }

    @Test fun anUnansweredSheetIsLeftForTheUserAfterRecreation() {
        settings(shareMode = "sheet", playlistMode = "whole")
        val first = open(share(PLAYLIST))
        first.get().saveFromSheet(first.get().pendingShares.single(), DownloadOptions(), wholePlaylist = true)
        await("the playlist read") { reading }
        val state = Bundle()
        first.saveInstanceState(state).pause().stop().destroy()
        val restored = open(share(PLAYLIST), state).get()
        await("the queue check") { restored.pendingShares.single().error != null }
        assertEquals(ShareActivity.UNCONFIRMED, restored.pendingShares.single().error)
        assertFalse(restored.pendingShares.single().submitting)
    }

    @Test fun oneLinkIsPendingOnceHoweverItIsShown() {
        hold = CompletableDeferred()
        val controller = open(share(VIDEO))
        await("the job") { scheduleCalls == 1 }
        controller.newIntent(ShareActivity.optionsIntent(application, VIDEO))
        assertEquals(1, controller.get().pendingShares.size)
    }

    private companion object {
        const val VIDEO = "https://www.tiktok.com/@author/video/1234567890"
        const val PLAYLIST = "https://www.youtube.com/playlist?list=PLrAXtmErZgOeiKm4sgNOknGvNjby9efdf"
    }
}
