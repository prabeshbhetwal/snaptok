package app.snaptok.ui

import android.annotation.SuppressLint
import android.content.Context
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.ViewCompat
import androidx.media3.common.Player
import androidx.media3.ui.PlayerView

internal const val SEEK_STEP_MS = 10_000L
private const val CONTROLS_TIMEOUT_MS = 5_000

/** The picture and Media3's controls. A double tap on either half seeks, as the labelled controls and actions also do. */
@SuppressLint("ClickableViewAccessibility") // A confirmed single tap calls performClick, and both seeks are accessibility actions.
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
internal fun PlayerSurface(
    player: Player,
    audioOnly: Boolean,
    fullscreen: Boolean,
    keepScreenOn: Boolean,
    showCaptionsButton: Boolean,
    reduceMotion: Boolean,
    onFullscreen: (Boolean) -> Unit,
    onControlsVisible: (Boolean) -> Unit,
    onSeek: (forward: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val latestFullscreen by rememberUpdatedState(onFullscreen)
    val latestControlsVisible by rememberUpdatedState(onControlsVisible)
    val latestSeek by rememberUpdatedState(onSeek)
    val context = LocalContext.current
    val manager = context.getSystemService(AccessibilityManager::class.java)
    var timeout by remember(context) { mutableStateOf(controlsTimeout(context)) }
    DisposableEffect(manager) {
        val listener = AccessibilityManager.TouchExplorationStateChangeListener { timeout = controlsTimeout(context) }
        manager?.addTouchExplorationStateChangeListener(listener)
        onDispose { manager?.removeTouchExplorationStateChangeListener(listener) }
    }
    AndroidView(
        factory = { context ->
            PlayerView(context).apply {
                // Android 14 can draw a SurfaceView inside Compose stretched or cropped when it is resized, as for fullscreen.
                setEnableComposeSurfaceSyncWorkaround(true)
                setShowNextButton(false)
                setShowPreviousButton(false)
                setShowFastForwardButton(true)
                setShowRewindButton(true)
                // Without this a slow first frame looks like a broken, black player.
                setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
                setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { visibility ->
                    latestControlsVisible(visibility == View.VISIBLE)
                })
                if (audioOnly) {
                    controllerShowTimeoutMs = 0
                    controllerHideOnTouch = false
                } else {
                    contentDescription = "Video player"
                    setFullscreenButtonClickListener { latestFullscreen(it) }
                    val taps = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
                        override fun onDown(event: MotionEvent) = true
                        override fun onSingleTapConfirmed(event: MotionEvent): Boolean = performClick()
                        override fun onDoubleTap(event: MotionEvent): Boolean {
                            latestSeek(event.x >= width / 2f)
                            return true
                        }
                    })
                    // Always handled here: the view would otherwise turn the same tap into a second click.
                    setOnTouchListener { _, event -> taps.onTouchEvent(event); true }
                    ViewCompat.addAccessibilityAction(this, "Back 10 seconds") { _, _ -> latestSeek(false); true }
                    ViewCompat.addAccessibilityAction(this, "Forward 10 seconds") { _, _ -> latestSeek(true); true }
                }
            }
        },
        update = { view ->
            view.setControllerAnimationEnabled(!reduceMotion)
            val showControls = view.player !== player || (!audioOnly && view.controllerShowTimeoutMs != timeout)
            if (!audioOnly) view.controllerShowTimeoutMs = timeout
            if (view.player !== player) view.player = player
            if (showControls) view.showController()
            view.keepScreenOn = keepScreenOn
            view.setShowSubtitleButton(showCaptionsButton)
            if (!audioOnly) view.setFullscreenButtonState(fullscreen)
        },
        onRelease = { it.player = null },
        modifier = modifier,
    )
}

/** Controls stay while TalkBack explores the screen, and follow the "time to take action" setting otherwise. */
private fun controlsTimeout(context: Context): Int {
    val manager = context.getSystemService(AccessibilityManager::class.java) ?: return CONTROLS_TIMEOUT_MS
    if (manager.isTouchExplorationEnabled) return 0
    return manager.getRecommendedTimeoutMillis(CONTROLS_TIMEOUT_MS, AccessibilityManager.FLAG_CONTENT_CONTROLS)
}
