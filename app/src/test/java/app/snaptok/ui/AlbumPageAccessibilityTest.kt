package app.snaptok.ui

import android.app.Application
import android.net.Uri
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.test.core.app.ApplicationProvider
import app.snaptok.data.MediaOutput
import java.time.Duration
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Pages without a photo to zoom: neither file exists, so no poster or picture ever loads. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AlbumPageAccessibilityTest {
    private var controlsVisible by mutableStateOf(false)
    private var plays = 0

    @Before fun stopAnimations() {
        val resolver = ApplicationProvider.getApplicationContext<Application>().contentResolver
        shadowOf(resolver).registerInputStreamSupplier(Uri.parse("content://missing/item")) {
            throw java.io.FileNotFoundException("Missing photo fixture")
        }
        Settings.Global.putFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
    }

    private fun views(view: View): List<View> =
        listOf(view) + (view as? ViewGroup)?.let { group -> (0 until group.childCount).flatMap { views(group.getChildAt(it)) } }.orEmpty()

    private fun nodes(activity: ComponentActivity): List<SemanticsNode> {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
        return views(activity.window.decorView).filterIsInstance<RootForTest>().first()
            .semanticsOwner.getAllSemanticsNodes(mergingEnabled = true)
    }

    private fun List<SemanticsNode>.named(name: String) =
        single { name in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() }

    private fun SemanticsNode.actions() = config.getOrNull(SemanticsActions.CustomActions).orEmpty()

    private fun withPage(type: String, check: (ComponentActivity) -> Unit) {
        val host = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            host.get().setContent {
                AlbumPage(
                    page = MediaOutput("content://missing/item", type, "Item"),
                    position = "2 of 3",
                    active = true,
                    cache = AlbumPageCache(),
                    resetToken = 0,
                    controlsVisible = controlsVisible,
                    onToggleControls = { controlsVisible = !controlsVisible },
                    onZoomed = {},
                    onPlay = { plays++ },
                )
            }
            check(host.get())
        } finally {
            host.close()
            // Flush the shared Compose frame queue before Robolectric replaces this test's looper.
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
        }
    }

    @Test fun hiddenControlsCanBeRestoredFromAVideoPage() = withPage("video/mp4") { activity ->
        val restore = nodes(activity).named("Video 2 of 3").actions().single()
        assertEquals("Show controls", restore.label)
        assertTrue(restore.action())
        assertTrue(controlsVisible)
        assertEquals(listOf("Hide controls"), nodes(activity).named("Video 2 of 3").actions().map { it.label })

        // The page must not swallow its button.
        nodes(activity).named("Play video 2 of 3").config[SemanticsActions.OnClick].action!!.invoke()
        assertEquals(1, plays)
    }

    @Test fun hiddenControlsCanBeRestoredFromAPhotoThatIsNotShown() = withPage("image/jpeg") { activity ->
        val restore = nodes(activity).named("Photo 2 of 3").actions().single { it.label == "Show controls" }
        assertTrue(restore.action())
        assertTrue(controlsVisible)
    }
}
