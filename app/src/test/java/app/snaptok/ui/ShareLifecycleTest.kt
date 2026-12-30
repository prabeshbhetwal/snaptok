package app.snaptok.ui

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import app.snaptok.SnapTokApplication
import app.snaptok.data.DownloadJob
import app.snaptok.data.DownloadOptions
import app.snaptok.data.DownloadQueue
import app.snaptok.data.DownloadScheduler
import app.snaptok.data.JobStatus
import app.snaptok.data.LinkSubmission
import app.snaptok.data.PlaylistItems
import app.snaptok.data.SaveOutcome
import app.snaptok.data.downloadRequestKey
import app.snaptok.data.linkSubmissionFactory
import app.snaptok.overlay.CaptureFailureReason
import app.snaptok.overlay.CurrentPostCapture
import app.snaptok.overlay.CurrentPostRules
import app.snaptok.overlay.FloatingFeedback
import app.snaptok.overlay.FloatingPlaylistReads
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
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.io.File
import java.time.Duration
import java.util.concurrent.atomic.AtomicInteger

/** Leaving, returning to and recreating the save screens, with a stand-in for the extractor. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = SnapTokApplication::class)
class ShareLifecycleTest {
    private lateinit var application: SnapTokApplication
    private val container get() = application.container
    private val original = linkSubmissionFactory
    private val items = CompletableDeferred<List<String>>()
    private val reads = AtomicInteger()
    private val cancelledReads = AtomicInteger()
    private val reading get() = reads.get() > 0
    private val cancelled get() = cancelledReads.get() > 0
    @Volatile private var scheduleCalls = 0
    private var schedulingFails = false
    private var hold: CompletableDeferred<Unit>? = null
    private val opened = mutableListOf<ActivityController<*>>()

    @Before fun setup() {
        application = ApplicationProvider.getApplicationContext()
        FloatingPlaylistReads.start()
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
                    reads.incrementAndGet()
                    try {
                        PlaylistItems(items.await())
                    } catch (error: CancellationException) {
                        cancelledReads.incrementAndGet()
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
        // Compose shares one frame queue between tests. A screen left open would stop the next one drawing.
        opened.forEach { it.close() }
        container.scope.cancel()
        settle()
        FloatingPlaylistReads.end()
        CurrentPostCapture.tickets.clear()
        CurrentPostCapture.busy.value = false
        CurrentPostCapture.clearDiagnostic()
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
            .also { opened += it }
            .let { if (state == null) it.setup() else it.setup(state) }
            .also { settle() }

    private val clipboard get() = application.getSystemService(ClipboardManager::class.java)

    private fun openReader(floatingTap: Boolean = false, token: String? = null): ActivityController<SaveClipboardActivity> {
        val intent = Intent(application, SaveClipboardActivity::class.java)
        if (floatingTap) intent.putExtra(SaveClipboardActivity.EXTRA_FLOATING_SESSION, FloatingPlaylistReads.session)
        if (token != null) intent.putExtra(CurrentPostCapture.EXTRA_TOKEN, token)
        val controller = Robolectric.buildActivity(SaveClipboardActivity::class.java, intent)
        opened += controller
        controller.setup()
        controller.windowFocusChanged(true)
        settle()
        return controller
    }

    private fun readClipboard(text: String, floatingTap: Boolean): SaveClipboardActivity {
        clipboard.setPrimaryClip(ClipData.newPlainText("Post", text))
        return openReader(floatingTap).get()
    }

    private fun controls(activity: ComponentActivity): List<SemanticsNode> =
        views(activity.window.decorView).filterIsInstance<RootForTest>().first()
            .semanticsOwner.getAllSemanticsNodes(mergingEnabled = true)
            .filter { it.config.getOrNull(SemanticsActions.OnClick) != null }

    private fun SemanticsNode.says(text: String) =
        config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == text }

    /** Presses what a finger would reach: the control labelled [text], or the area around the card. */
    private fun press(activity: ComponentActivity, text: String?) {
        settle()
        val controls = controls(activity)
        val control = if (text == null) controls.maxBy { it.size.width * it.size.height } else controls.single { it.says(text) }
        control.config[SemanticsActions.OnClick].action?.invoke()
        settle()
    }

    private fun views(view: View): List<View> =
        listOf(view) + ((view as? ViewGroup)?.let { group -> (0 until group.childCount).flatMap { views(group.getChildAt(it)) } }).orEmpty()

    /** Stands for a press on Copy link at [clickedAt], with the reader now waiting for the clip. */
    private fun capture(clickedAt: Long): SaveClipboardActivity {
        application.getSharedPreferences(FloatingSaveService.PREFS, 0).edit()
            .putBoolean(CurrentPostRules.MODE, true).putBoolean(CurrentPostRules.CONSENT, true).commit()
        CurrentPostCapture.clearDiagnostic()
        CurrentPostCapture.busy.value = true
        CurrentPostCapture.tickets.issue("capture", clickedAt, SystemClock.elapsedRealtime())
        return openReader(token = "capture").get()
    }

    /** Puts a link on the clipboard as if Android had recorded it at [copiedAt]. */
    private fun copied(copiedAt: Long) {
        clipboard.setPrimaryClip(ClipData.newPlainText("Post", VIDEO))
        clipboard.primaryClip!!.description.stamp(copiedAt)
    }

    private fun ClipDescription.stamp(time: Long) {
        ReflectionHelpers.callInstanceMethod<Any?>(this, "setTimestamp",
            ClassParameter.from(Long::class.javaPrimitiveType!!, time))
    }

    /** Answers the first look at its description with [preview], and every later one with [actual]. */
    private class ReplacedClip(private val preview: ClipDescription, private val actual: ClipDescription) :
        ClipData("Post", arrayOf(ClipDescription.MIMETYPE_TEXT_PLAIN), ClipData.Item(VIDEO)) {
        var looks = -1
        override fun getDescription(): ClipDescription = when {
            looks < 0 -> super.getDescription()
            looks++ == 0 -> preview
            else -> actual
        }
    }

    private fun assertCaptureFails(activity: SaveClipboardActivity) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(6))
        assertEquals(CaptureFailureReason.CLIPBOARD_TIMEOUT, CurrentPostCapture.lastDiagnostic.value?.reason)
        assertEquals(SaveOutcome.FAILED, FloatingFeedback.latest.value.outcome)
        assertTrue(activity.isFinishing)
        assertTrue(jobs().isEmpty())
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

    @Test fun cancelAndATapOutsideStopAClipboardPlaylistRead() {
        settings(playlistMode = "whole")
        listOf("Cancel", null).forEachIndexed { index, control ->
            val activity = readClipboard(PLAYLIST, floatingTap = true)
            await("playlist read $index") { reads.get() == index + 1 }
            press(activity, control)
            await("read $index to be cancelled") { cancelledReads.get() == index + 1 }
            assertTrue(activity.isFinishing)
        }
        assertReadCancelled()
    }

    @Test fun cancelAndATapOutsideStopASharedPlaylistRead() {
        settings(playlistMode = "whole")
        listOf("Cancel", null).forEachIndexed { index, control ->
            val activity = open(share(PLAYLIST)).get()
            activity.saveFromSheet(activity.pendingShares.single(), DownloadOptions(), wholePlaylist = true)
            await("playlist read $index") { reads.get() == index + 1 }
            press(activity, control)
            await("read $index to be cancelled") { cancelledReads.get() == index + 1 }
            assertTrue(activity.isFinishing)
        }
        assertReadCancelled()
    }

    @Test fun turningFloatingSaveOffCancelsEveryPlaylistRead() {
        settings(playlistMode = "whole")
        repeat(2) { readClipboard(PLAYLIST, floatingTap = true) }
        await("both playlist reads") { reads.get() == 2 }
        Robolectric.buildService(FloatingSaveService::class.java).create().destroy()
        await("both reads to be cancelled") { cancelledReads.get() == 2 }
        assertReadCancelled()
    }

    /** Taps the floating button, turns Floating Save off before the reader gets focus, then gives it focus. */
    private fun readAfterFloatingSaveIsOff(link: String, backOn: Boolean = false): SaveClipboardActivity {
        val service = Robolectric.buildService(FloatingSaveService::class.java).create()
        clipboard.setPrimaryClip(ClipData.newPlainText("Post", link))
        val intent = Intent(application, SaveClipboardActivity::class.java)
            .putExtra(SaveClipboardActivity.EXTRA_FLOATING_SESSION, FloatingPlaylistReads.session)
        val controller = Robolectric.buildActivity(SaveClipboardActivity::class.java, intent)
        opened += controller
        controller.create()
        service.destroy()
        if (backOn) FloatingPlaylistReads.start()
        controller.start().postCreate(null).resume().visible().windowFocusChanged(true)
        await("the reader to close") { controller.get().isFinishing }
        return controller.get()
    }

    @Test fun aReaderStillWaitingWhenFloatingSaveIsTurnedOffReadsNoPlaylist() {
        settings(playlistMode = "whole")
        listOf(false, true).forEach { backOn ->
            val activity = readAfterFloatingSaveIsOff(PLAYLIST, backOn)
            assertNull(shadowOf(activity).nextStartedActivity)
        }
        assertFalse(reading)
        assertTrue(jobs().isEmpty())
    }

    @Test fun aPlaylistReaderFromAnEndedSessionLeavesTheButtonAlone() {
        listOf("whole", "ask").forEach { mode ->
            settings(playlistMode = mode)
            listOf(false, true).forEach { backOn ->
                val shown = SaveFeedback("", SaveOutcome.WORKING, 0)
                FloatingFeedback.latest.value = shown
                readAfterFloatingSaveIsOff(PLAYLIST, backOn)
                assertEquals(shown, FloatingFeedback.latest.value)
            }
        }
    }

    @Test fun aSingleLinkTappedBeforeFloatingSaveIsTurnedOffIsStillSaved() {
        readAfterFloatingSaveIsOff(VIDEO)
        assertEquals(listOf(VIDEO), jobs().map { it.url })
    }

    @Test fun aRecreatedClipboardReaderStopsItsPlaylistRead() {
        settings(playlistMode = "whole")
        clipboard.setPrimaryClip(ClipData.newPlainText("Post", PLAYLIST))
        val controller = openReader(floatingTap = true)
        await("the playlist read") { reading }
        controller.recreate()
        assertReadCancelled()
    }

    @Test fun clipboardPlaylistFromElsewhereOpensTheSheetInstead() {
        settings(playlistMode = "whole")
        val activity = readClipboard(PLAYLIST, floatingTap = false)
        await("the sheet") { activity.isFinishing }
        assertEquals(ShareActivity::class.java.name, shadowOf(activity).nextStartedActivity?.component?.className)
        assertFalse(reading)
    }

    @Test fun aPlaylistLinkOpensTheSheetInSingleModeToo() {
        settings(playlistMode = "single")
        listOf(true, false).forEach { floatingTap ->
            val activity = readClipboard(PLAYLIST, floatingTap)
            await("the sheet") { activity.isFinishing }
            assertEquals(ShareActivity::class.java.name, shadowOf(activity).nextStartedActivity?.component?.className)
        }
        assertTrue(open(share(PLAYLIST)).get().pendingShares.single().sheet)
        assertTrue(jobs().isEmpty())
        val video = "https://www.youtube.com/watch?v=dQw4w9WgXcQ&list=PLrAXtmErZgOeiKm4sgNOknGvNjby9efdf"
        val single = open(share(video))
        await("the video") { single.get().isFinishing }
        assertEquals(listOf(video), jobs().map { it.url })
    }

    private fun captureFrom(pkg: String, directUrl: String?, expanded: Boolean = true): SaveClipboardActivity {
        application.getSharedPreferences(FloatingSaveService.PREFS, 0).edit()
            .putBoolean(CurrentPostRules.MODE, true).putBoolean(CurrentPostRules.CONSENT, true)
            .putBoolean(CurrentPostRules.EXPANDED_CONSENT, expanded).commit()
        CurrentPostCapture.busy.value = true
        CurrentPostCapture.tickets.issue("ticket", System.currentTimeMillis() - 1000, SystemClock.elapsedRealtime(), pkg, directUrl)
        return openReader(token = "ticket").get()
    }

    @Test fun browserTicketUsesOnlyItsOwnCanonicalAddressAfterConsent() {
        val direct = "https://www.youtube.com/watch?v=abcdefghijk"
        copied(System.currentTimeMillis() - 500)
        val activity = captureFrom("com.android.chrome", direct)
        await("the browser job") { activity.isFinishing }
        assertEquals(listOf(direct), jobs().map { it.url })
        assertFalse(CurrentPostCapture.busy.value)
    }

    @Test fun invalidOrUnapprovedTicketsNeverUseAClipboardFallback() {
        val chrome = "com.android.chrome"
        for ((pkg, direct) in listOf(
            chrome to null, chrome to "look here $VIDEO", chrome to "https://localhost/hidden",
            "com.zhiliaoapp.musically" to VIDEO, "unknown.app" to null, "android" to VIDEO,
        )) {
            copied(System.currentTimeMillis() - 500)
            assertTrue(pkg, captureFrom(pkg, direct).isFinishing)
            assertTrue(jobs().isEmpty())
            assertFalse(CurrentPostCapture.busy.value)
        }
        assertTrue(captureFrom(chrome, VIDEO, expanded = false).isFinishing)
        runBlocking { container.preferences.update { it.copy(allowAnyHttps = false) } }
        assertTrue(captureFrom(chrome, "https://example.org/movie").isFinishing)
        assertTrue(jobs().isEmpty())
    }

    @Test fun disablingCaptureWhileWaitingForCopyStopsTheReader() {
        val activity = captureFrom("com.google.android.youtube", null)
        assertFalse(activity.isFinishing)
        application.getSharedPreferences(FloatingSaveService.PREFS, 0).edit()
            .remove(CurrentPostRules.EXPANDED_CONSENT).commit()
        clipboard.setPrimaryClip(ClipData.newPlainText("Post", "https://youtu.be/abcdefghijk"))
        clipboard.primaryClip!!.description.stamp(System.currentTimeMillis() - 500)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(600))
        assertTrue(activity.isFinishing)
        assertFalse(CurrentPostCapture.busy.value)
        assertTrue(jobs().isEmpty())
    }

    @Test fun directPlaylistInSingleModeStillRequiresAChoice() {
        settings(playlistMode = "single")
        val activity = captureFrom("com.android.chrome", PLAYLIST)
        await("the playlist sheet") { activity.isFinishing }
        assertEquals(ShareActivity::class.java.name, shadowOf(activity).nextStartedActivity?.component?.className)
        assertTrue(jobs().isEmpty())
        assertFalse(reading)
    }

    @Test fun cancellingWhileWaitingReleasesTheCaptureBeforeDestruction() {
        val activity = capture(System.currentTimeMillis() - 1000)
        assertTrue(CurrentPostCapture.busy.value)
        activity.onBackPressedDispatcher.onBackPressed()
        assertTrue(activity.isFinishing)
        assertFalse(CurrentPostCapture.busy.value)
        assertFalse(CurrentPostCapture.tickets.owns("capture"))
        copied(System.currentTimeMillis())
        settle()
        assertTrue(jobs().isEmpty())
    }

    @Test fun expiredReaderReleasesOnlyItsOwnOutstandingTicket() {
        CurrentPostCapture.busy.value = true
        CurrentPostCapture.tickets.issue("expired", System.currentTimeMillis() - 9000, SystemClock.elapsedRealtime() - 9000)
        assertTrue(openReader(token = "other").get().isFinishing)
        assertTrue(CurrentPostCapture.busy.value)
        assertTrue(openReader(token = "expired").get().isFinishing)
        assertFalse(CurrentPostCapture.busy.value)
        assertFalse(CurrentPostCapture.tickets.owns("expired"))
        assertTrue(jobs().isEmpty())
    }

    @Test fun aClipCopiedAfterThePressIsSaved() {
        val now = System.currentTimeMillis()
        copied(now - 500)
        val activity = capture(clickedAt = now - 1000)
        await("the job") { activity.isFinishing }
        assertEquals(listOf(VIDEO), jobs().map { it.url })
    }

    @Test fun aClipboardChangeDoesNotMakeAnOlderClipFresh() {
        val now = System.currentTimeMillis()
        copied(now - 60_000)
        val activity = capture(clickedAt = now - 1000)
        // Robolectric stamps a new clip with time since boot, so the change carries an old time.
        clipboard.setPrimaryClip(ClipData.newPlainText("Post", VIDEO))
        assertTrue(clipboard.primaryClip!!.description.timestamp < now - 60_000)
        assertCaptureFails(activity)
    }

    @Test fun aClipFromTheFutureIsRejected() {
        val now = System.currentTimeMillis()
        copied(now + 60_000)
        assertCaptureFails(capture(clickedAt = now - 1000))
    }

    @Test fun aClipWithoutATimeIsACaptureFailure() {
        copied(0)
        assertCaptureFails(capture(clickedAt = System.currentTimeMillis() - 1000))
    }

    @Test fun aFreshPreviewDoesNotVouchForTheClipThatIsRead() {
        listOf(System.currentTimeMillis() - 60_000, 0L).forEach { actual ->
            val now = System.currentTimeMillis()
            fun description(time: Long) =
                ClipDescription("Post", arrayOf(ClipDescription.MIMETYPE_TEXT_PLAIN)).apply { stamp(time) }
            val clip = ReplacedClip(preview = description(now - 500), actual = description(actual))
            clipboard.setPrimaryClip(clip)
            clip.looks = 0
            assertCaptureFails(capture(clickedAt = now - 1000))
            // The preview was accepted, so the clip itself was read and turned down.
            assertTrue(clip.looks >= 2)
        }
    }

    @Test fun emptyClipboardPublishesItsOutcome() {
        FloatingFeedback.latest.value = SaveFeedback("", SaveOutcome.WORKING, 0)
        readClipboard("", floatingTap = true)
        assertEquals("Copy a supported media link first.", FloatingFeedback.latest.value.text)
        assertEquals(SaveOutcome.NEEDS_ACTION, FloatingFeedback.latest.value.outcome)
    }

    @Test fun aLeftOverCaptureReaderLeavesTheNewerCaptureAlone() {
        CurrentPostCapture.busy.value = true
        fun issue(token: String) =
            CurrentPostCapture.tickets.issue(token, System.currentTimeMillis(), SystemClock.elapsedRealtime())
        issue("older")
        val intent = Intent(application, SaveClipboardActivity::class.java)
            .putExtra(CurrentPostCapture.EXTRA_TOKEN, "older")
        val older = Robolectric.buildActivity(SaveClipboardActivity::class.java, intent).create()
        assertFalse(older.get().isFinishing)
        assertNull(CurrentPostCapture.tickets.take("older", SystemClock.elapsedRealtime()))
        issue("newer")
        older.destroy()
        assertTrue(CurrentPostCapture.busy.value)
        assertTrue(CurrentPostCapture.tickets.owns("newer"))
    }

    @Test fun backWithAnotherShareWaitingCancelsThePlaylistRead() {
        settings(shareMode = "sheet", playlistMode = "whole")
        val controller = open(share(VIDEO))
        controller.newIntent(share(PLAYLIST))
        val activity = controller.get()
        await("the playlist sheet") { controls(activity).any { it.says("Save playlist") } }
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

    @Test fun aPlaylistReadCanStillBeStoppedAfterRecreation() {
        settings(playlistMode = "whole")
        val controller = open(share(PLAYLIST))
        controller.get().saveFromSheet(controller.get().pendingShares.single(), DownloadOptions(), wholePlaylist = true)
        await("the playlist read") { reading }
        controller.recreate()
        settle()
        val activity = controller.get()
        val entry = activity.pendingShares.single()
        assertTrue(entry.reading)
        assertNull(entry.error)
        activity.saveFromSheet(entry, DownloadOptions(), wholePlaylist = true)
        settle()
        assertEquals(1, reads.get())
        activity.onBackPressedDispatcher.onBackPressed()
        assertReadCancelled()
        assertTrue(activity.isFinishing)
    }

    @Test fun aRecreatedScreenGetsTheResultOfItsPlaylistRead() {
        settings(playlistMode = "whole")
        val controller = open(share(PLAYLIST))
        controller.get().saveFromSheet(controller.get().pendingShares.single(), DownloadOptions(), wholePlaylist = true)
        await("the playlist read") { reading }
        controller.recreate()
        items.complete(listOf(VIDEO))
        await("the result") { controller.get().isFinishing }
        assertEquals(listOf(VIDEO), jobs().map { it.url })
        assertEquals(1, reads.get())
    }

    @Test fun aSaveThatFailsAfterRecreationIsNotShownAsSaved() {
        hold = CompletableDeferred()
        val controller = open(share(VIDEO))
        await("the job") { scheduleCalls == 1 }
        controller.recreate()
        settle()
        assertFalse(controller.get().isFinishing)
        schedulingFails = true
        hold?.complete(Unit)
        await("the failure") { controller.get().pendingShares.single().error != null }
        assertFalse(controller.get().isFinishing)
        assertNull(ShadowToast.getTextOfLatestToast())
        assertEquals(1, scheduleCalls)
    }

    /** Opens the screen as a new process would, with [status] in the database for the link handed over before. */
    private fun restoreWithJob(status: String, file: File? = null) = restoreAfter(VIDEO) {
        execSQL("UPDATE downloads SET status = ?, mediaUri = ?", arrayOf(status, file?.let { Uri.fromFile(it).toString() }))
    }

    private fun restoreAfter(link: String, change: SupportSQLiteDatabase.() -> Unit): ShareActivity {
        hold = CompletableDeferred()
        val first = open(share(link))
        await("the job") { scheduleCalls == 1 }
        val state = Bundle()
        first.saveInstanceState(state).pause().stop().destroy()
        container.database.openHelper.writableDatabase.change()
        return open(share(link), state).get()
    }

    /** SnapTok 2.1.0 saved one item of a post under the plain key, so the whole post is stored under its own. */
    private fun restoreWholePost(olderFile: File, change: SupportSQLiteDatabase.() -> Unit): ShareActivity {
        val options = container.preferences.optionsFor(POST)
        runBlocking {
            container.dao.insert(DownloadJob("older", POST, status = JobStatus.SAVED, title = "First item",
                mediaUri = Uri.fromFile(olderFile).toString(), requestKey = downloadRequestKey(POST, options),
                sourceId = "Instagram:ChildItem12", container = options.container))
        }
        return restoreAfter(POST) {
            assertEquals(2, jobs().size)
            change()
        }
    }

    @Test fun aWholePostIsFoundUnderItsOwnKey() {
        val restored = restoreWholePost(File(application.cacheDir, "deleted.mp4")) {
            execSQL("UPDATE downloads SET status = 'Downloading' WHERE id != 'older'")
        }
        await("the queue check") { restored.isFinishing }
        assertEquals("Already in your Library", ShadowToast.getTextOfLatestToast())
        assertEquals(1, scheduleCalls)
    }

    @Test fun anOlderSingleItemDoesNotConfirmTheWholePost() {
        val file = File(application.cacheDir, "first-item.mp4").apply { writeText("video") }
        val restored = restoreWholePost(file) { execSQL("DELETE FROM downloads WHERE id != 'older'") }
        await("the queue check") { restored.pendingShares.single().error != null }
        assertEquals(ShareActivity.UNCONFIRMED, restored.pendingShares.single().error)
        assertFalse(restored.isFinishing)
    }

    @Test fun aStoredJobThatMayNotBeScheduledIsLeftUnconfirmed() {
        val restored = restoreWithJob(JobStatus.QUEUED)
        await("the queue check") { restored.pendingShares.single().error != null }
        assertEquals(ShareActivity.UNCONFIRMED, restored.pendingShares.single().error)
        assertFalse(restored.isFinishing)
        assertEquals(1, scheduleCalls)
    }

    @Test fun anOlderFailedJobIsNotShownAsSaved() {
        val restored = restoreWithJob(JobStatus.FAILED)
        await("the queue check") { restored.pendingShares.single().error != null }
        assertEquals(ShareActivity.UNCONFIRMED, restored.pendingShares.single().error)
    }

    @Test fun aSavedJobIsConfirmedWhileItsFileIsThere() {
        val file = File(application.cacheDir, "saved.mp4").apply { writeText("video") }
        val restored = restoreWithJob(JobStatus.SAVED, file)
        await("the queue check") { restored.isFinishing }
        assertEquals("Already in your Library", ShadowToast.getTextOfLatestToast())
    }

    @Test fun aSavedJobWhoseFileWasDeletedIsLeftUnconfirmed() {
        val restored = restoreWithJob(JobStatus.SAVED, File(application.cacheDir, "deleted.mp4"))
        await("the queue check") { restored.pendingShares.single().error != null }
        assertEquals(ShareActivity.UNCONFIRMED, restored.pendingShares.single().error)
        assertFalse(restored.isFinishing)
        assertEquals(1, scheduleCalls)
    }

    @Test fun aJobThatHasStartedIsConfirmed() {
        val restored = restoreWithJob(JobStatus.DOWNLOADING)
        await("the queue check") { restored.isFinishing }
        assertEquals(1, scheduleCalls)
    }

    @Test fun aScreenClosedByAndroidStopsItsPlaylistReadAndAsksTheUser() {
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
        assertReadCancelled()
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
        const val POST = "https://www.instagram.com/p/Fixture1234/"
        const val PLAYLIST = "https://www.youtube.com/playlist?list=PLrAXtmErZgOeiKm4sgNOknGvNjby9efdf"
    }
}
