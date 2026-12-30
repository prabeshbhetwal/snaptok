package app.snaptok.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Bundle
import android.os.Looper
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import app.snaptok.SnapTokApplication
import app.snaptok.core.AvailableQualities
import app.snaptok.core.MediaChoice
import app.snaptok.data.LinkSubmission
import app.snaptok.data.PlaylistItems
import app.snaptok.data.linkSubmissionFactory
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = SnapTokApplication::class, qualifiers = "w420dp-h1740dp")
class SaveEntryPointsTest {
    private lateinit var app: SnapTokApplication
    private val container get() = app.container
    private val fixturePlaylist = AvailableQualities(
        url = PLAYLIST,
        title = "Fixture playlist",
        heights = listOf(720),
        items = listOf(MediaChoice(1, "First clip", VIDEO), MediaChoice(2, "Second clip", OTHER_VIDEO)),
        isPlaylist = true,
    )

    @Before fun setup() {
        app = ApplicationProvider.getApplicationContext()
        WorkManagerTestInitHelper.initializeTestWorkManager(
            app, Configuration.Builder().setExecutor(SynchronousExecutor()).build(),
        )
        Settings.Global.putFloat(app.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        runBlocking {
            container.preferences.update {
                it.copy(reduceMotion = true, onboardingDone = true, options = it.options.copy(charging = true))
            }
        }
    }

    @After fun tearDown() {
        container.scope.cancel()
        settle()
        WorkManagerTestInitHelper.closeWorkDatabase()
        container.database.close()
    }

    @Test fun launcherOpensLibraryAndEmptyStateLeadsStraightToSave() {
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        Robolectric.buildActivity(MainActivity::class.java, launcher).setup().use { controller ->
            settle()
            val activity = controller.get()
            assertNotNull(node(activity, "Nothing here yet"))
            press(activity, "Save your first post")
            assertEquals(0, ViewModelProvider(activity)[MainViewModel::class.java].page.value)
            assertTrue(requireNode(activity, "Download post").disabled())
        }
    }

    @Test fun playlistSelectionSurvivesOptionsTabsAndActivityRecreation() = withSave { controller, model ->
        model.input.value = PLAYLIST
        model.qualities.value = fixturePlaylist
        settle()
        val activity = controller.get()
        assertNotNull(node(activity, "Fixture playlist"))
        assertEquals("Expanded", requireNode(activity, "Options").selection())
        pressOption(activity, "2. Second clip")
        assertNotNull(node(activity, "Download 1 item"))

        scrollSaveTo(activity, 0)
        repeat(2) { press(activity, "Options") }
        assertNotNull(node(activity, "Download 1 item"))
        model.page.value = 1
        settle()
        assertNull(node(activity, "Download 1 item"))
        model.page.value = 0
        settle()
        assertNotNull(node(activity, "Download 1 item"))

        controller.recreate()
        settle()
        assertNotNull(node(controller.get(), "Download 1 item"))
        pressOption(controller.get(), "Clear")
        assertTrue(requireNode(controller.get(), "Download selected items").disabled())
        controller.recreate()
        settle()
        assertTrue(requireNode(controller.get(), "Download selected items").disabled())
    }

    @Test fun cancellingARefreshRestoresChoicesAndAFreshResultStartsOver() = withSave { controller, model ->
        val activity = controller.get()
        model.input.value = PLAYLIST
        model.qualities.value = fixturePlaylist
        settle()
        pressOption(activity, "2. Second clip")

        model.inspecting.value = true
        settle()
        assertTrue(requireNode(activity, "Reading playlist…").disabled())
        assertNull(node(activity, "2. Second clip"))
        press(activity, "Cancel inspection")
        assertFalse(model.inspecting.value)
        assertEquals(PLAYLIST, model.input.value)
        assertNotNull(node(activity, "Download 1 item"))

        model.inspectionRevision.value++
        settle()
        assertNotNull(node(activity, "Download 2 items"))

        runBlocking { container.preferences.update { it.copy(playlistCap = 1) } }
        settle()
        assertTrue(requireNode(activity, "Download 2 items").disabled())
        assertNotNull(node(activity, "Choose one item in Options. 2 are selected."))
        pressOption(activity, "2. Second clip")
        assertFalse(requireNode(activity, "Download 1 item").disabled())
        assertTrue(jobs().isEmpty())
    }

    @Test fun aRestoredSelectionOnlyAppliesToItsOriginalInspectionRevision() {
        val saved = Bundle()
        var revision = 0L
        withSave { controller, model ->
            model.input.value = PLAYLIST
            model.qualities.value = fixturePlaylist
            revision = model.inspectionRevision.value
            settle()
            pressOption(controller.get(), "2. Second clip")
            assertNotNull(node(controller.get(), "Download 1 item"))
            controller.saveInstanceState(saved)
        }
        val fresh = Robolectric.buildActivity(MainActivity::class.java).setup(saved)
        try {
            val model = ViewModelProvider(fresh.get())[MainViewModel::class.java]
            model.input.value = PLAYLIST
            model.qualities.value = fixturePlaylist
            model.inspectionRevision.value = revision + 1
            settle()
            assertNotNull(node(fresh.get(), "Download 2 items"))
        } finally {
            fresh.close()
        }
    }

    @Test fun pasteAndSaveIsExplicitAndKeepsPlaylistAndInvalidInputForReview() = withSave { controller, model ->
        val activity = controller.get()
        runBlocking { container.preferences.update { it.copy(playlistMode = "whole") } }
        copy(VIDEO)
        settle()
        assertEquals("", model.input.value)
        press(activity, "Paste link")
        assertEquals(VIDEO, model.input.value)
        assertFalse(model.inspecting.value)
        assertTrue(jobs().isEmpty())

        copy(PLAYLIST)
        press(activity, "Paste & Save")
        assertEquals(PLAYLIST, model.input.value)
        assertFalse(model.inspecting.value)
        assertTrue(jobs().isEmpty())

        copy("not a link")
        press(activity, "Paste & Save")
        assertTrue(requireNode(activity, "Download post").disabled())
        assertTrue(nodes(activity).any { it.texts().any { text -> text.startsWith("Use a supported video") } })
        assertTrue(jobs().isEmpty())

        press(activity, "Options")
        pressOption(activity, "Batch links")
        scrollSaveTo(activity, 0)
        assertNull(node(activity, "Paste & Save"))
        copy("$VIDEO\n$OTHER_VIDEO")
        press(activity, "Paste link")
        assertFalse(requireNode(activity, "Download 2 links").disabled())
        assertTrue(jobs().isEmpty())

        pressOption(activity, "One link")
        scrollSaveTo(activity, 0)
        copy(VIDEO)
        press(activity, "Paste & Save")
        await { model.input.value.isEmpty() && jobs().size == 1 }
        assertEquals(VIDEO, jobs().single().url)
    }

    @Test fun pasteAndSaveTreatsAWatchLinkAsOneVideoOnlyInSingleVideoModes() = withSave { controller, model ->
        val activity = controller.get()
        runBlocking { container.preferences.update { it.copy(playlistMode = "whole") } }
        settle()
        val shortUrl = "https://youtu.be/abcdefghijk?list=PL0123456789"
        copy(shortUrl)
        press(activity, "Paste & Save")
        assertEquals(shortUrl, model.input.value)
        assertTrue(jobs().isEmpty())

        runBlocking { container.preferences.update { it.copy(playlistMode = "ask") } }
        settle()
        press(activity, "Paste & Save")
        await { model.input.value.isEmpty() && jobs().size == 1 }
        assertEquals(VIDEO, jobs().single().url.substringBefore("&list="))
        assertEquals(1, jobs().single().itemIndex)
    }

    @Test fun pasteAndSaveDoesNotUsePlaylistPreviewIndicesForAWatchLink() = withSave { controller, model ->
        val activity = controller.get()
        runBlocking { container.preferences.update { it.copy(playlistMode = "single") } }
        model.input.value = WATCH_IN_PLAYLIST
        model.qualities.value = fixturePlaylist.copy(
            url = WATCH_IN_PLAYLIST,
            items = listOf(MediaChoice(1, "Other clip", OTHER_VIDEO), MediaChoice(2, "Linked clip", VIDEO)),
        )
        settle()
        assertNotNull(node(activity, "Download 2 items"))
        copy(WATCH_IN_PLAYLIST)
        press(activity, "Paste & Save")
        await { model.input.value.isEmpty() && jobs().size == 1 }
        assertEquals(VIDEO, jobs().single().url.substringBefore("&list="))
    }

    @Test fun pasteAndSaveOfTheDraftLinkUsesItsSelectedPostItems() = withSave { controller, model ->
        val activity = controller.get()
        val post = "https://www.instagram.com/p/Fixture1234/"
        model.input.value = post
        model.qualities.value = AvailableQualities(
            post, "Fixture post", listOf(720),
            items = listOf(
                MediaChoice(1, "Whole post", post, position = null),
                MediaChoice(2, "Second clip", post),
                MediaChoice(3, "Third clip", post),
            ),
        )
        settle()
        pressOption(activity, "Clear")
        scrollSaveTo(activity, 0)
        copy(post)
        press(activity, "Paste & Save")
        assertEquals(post, model.input.value)
        assertTrue(jobs().isEmpty())

        pressOption(activity, "2. Second clip")
        pressOption(activity, "3. Third clip")
        scrollSaveTo(activity, 0)
        press(activity, "Paste & Save")
        await { model.input.value.isEmpty() && jobs().size == 2 }
        assertEquals(setOf(2, 3), jobs().map { it.itemIndex }.toSet())
    }

    @Test fun shareFinishesWhenItsPlaylistCompletesWhileStopped() {
        val waiting = CompletableDeferred<Unit>()
        val result = CompletableDeferred<PlaylistItems>()
        val originalFactory = linkSubmissionFactory
        linkSubmissionFactory = { appContainer ->
            LinkSubmission(
                queue = appContainer.queue,
                settings = appContainer.preferences::snapshot,
                optionsFor = appContainer.preferences::optionsFor,
                playlistItems = { _, _, _ ->
                    waiting.complete(Unit)
                    result.await()
                },
                playlistFailure = { "Fixture playlist failed" },
            )
        }
        val controller = Robolectric.buildActivity(
            ShareActivity::class.java, ShareActivity.optionsIntent(app, PLAYLIST),
        ).setup()
        try {
            val activity = controller.get()
            activity.saveFromSheet(activity.pendingShares.single(), container.preferences.optionsFor(PLAYLIST), wholePlaylist = true)
            await { waiting.isCompleted }
            controller.pause().stop()
            assertEquals(Lifecycle.State.CREATED, activity.lifecycle.currentState)
            assertFalse(activity.isFinishing)
            result.complete(PlaylistItems(listOf(VIDEO)))
            await { activity.isFinishing }
            assertEquals(listOf(VIDEO), jobs().map { it.url })
        } finally {
            result.cancel()
            controller.close()
            linkSubmissionFactory = originalFactory
        }
    }

    @Test fun sharePresetsStayWithTheirLinkAndAreStoredWithEachJob() {
        val controller = Robolectric.buildActivity(
            ShareActivity::class.java, ShareActivity.optionsIntent(app, VIDEO),
        ).setup()
        try {
            settle()
            press(controller.get(), "4K (2160p)")
            controller.newIntent(ShareActivity.optionsIntent(app, OTHER_VIDEO))
            settle()
            assertEquals("Not selected", requireNode(controller.get(), "4K (2160p)").selection())
            press(controller.get(), "360p")
            controller.recreate()
            settle()
            assertEquals("Selected", requireNode(controller.get(), "360p").selection())
            press(controller.get(), "Save now")
            await { jobs().size == 1 && node(controller.get(), "4K (2160p)")?.selection() == "Selected" }
            press(controller.get(), "Save now")
            await { controller.get().isFinishing }
            assertEquals(mapOf(VIDEO to 2160, OTHER_VIDEO to 360), jobs().associate { it.url to it.qualityHeight })
        } finally {
            controller.close()
        }
    }

    private fun withSave(block: (ActivityController<MainActivity>, MainViewModel) -> Unit) {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            settle()
            val model = ViewModelProvider(controller.get())[MainViewModel::class.java]
            assertSame(app, model.getApplication<SnapTokApplication>())
            block(controller, model)
        } finally {
            controller.close()
        }
    }

    private fun copy(text: String) = app.getSystemService(ClipboardManager::class.java)
        .setPrimaryClip(ClipData.newPlainText("Fixture", text))

    private fun jobs() = runBlocking { container.dao.all() }

    private fun settle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(550))

    private fun await(condition: () -> Boolean) {
        val deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos()
        while (!condition()) {
            if (System.nanoTime() >= deadline) fail("Timed out waiting for the saved job and UI. Rows=" + jobs().map { it.status to it.itemIndex })
            settle()
            Thread.sleep(10)
        }
    }

    private fun press(activity: ComponentActivity, label: String) {
        val control = requireNode(activity, label)
        assertFalse("$label is disabled", control.disabled())
        assertTrue("$label did not accept the action", control.config[SemanticsActions.OnClick].action!!.invoke())
        settle()
    }

    private fun pressOption(activity: MainActivity, label: String) {
        if (node(activity, label) == null) scrollSaveTo(activity, 1)
        press(activity, label)
    }

    private fun scrollSaveTo(activity: MainActivity, index: Int) {
        val scroll = checkNotNull(nodes(activity).firstNotNullOfOrNull {
            it.config.getOrNull(SemanticsActions.ScrollToIndex)?.action
        })
        assertTrue("Save list did not accept scroll to item $index", scroll(index))
        settle()
    }

    private fun node(activity: ComponentActivity, label: String) = nodes(activity).firstOrNull {
        label in it.texts() || label in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
    }

    private fun requireNode(activity: ComponentActivity, label: String) =
        checkNotNull(node(activity, label)) { "Missing $label. Found ${nodes(activity).flatMap { it.texts() }}" }

    private fun SemanticsNode.texts() = config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
    private fun SemanticsNode.disabled() = config.getOrNull(SemanticsProperties.Disabled) != null
    private fun SemanticsNode.selection() = config.getOrNull(SemanticsProperties.StateDescription)

    private fun nodes(activity: ComponentActivity): List<SemanticsNode> =
        views(activity.window.decorView).filterIsInstance<RootForTest>().first()
            .semanticsOwner.getAllSemanticsNodes(mergingEnabled = true)

    private fun views(view: View): List<View> =
        listOf(view) + if (view is ViewGroup) (0 until view.childCount).flatMap { views(view.getChildAt(it)) } else emptyList()

    private companion object {
        const val VIDEO = "https://www.youtube.com/watch?v=abcdefghijk"
        const val OTHER_VIDEO = "https://www.youtube.com/watch?v=lmnopqrstuv"
        const val PLAYLIST = "https://www.youtube.com/playlist?list=PL0123456789"
        const val WATCH_IN_PLAYLIST = "$VIDEO&list=PL0123456789"
    }
}
