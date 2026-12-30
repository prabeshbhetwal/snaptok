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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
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
    pictureOnly: Boolean,
    readLevel: (PlayerLevel) -> Float,
    onLevel: (PlayerLevel, Float) -> Unit,
    onFullscreen: (Boolean) -> Unit,
    onControlsVisible: (Boolean) -> Unit,
    onSeek: (forward: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val latestFullscreen by rememberUpdatedState(onFullscreen)
    val latestControlsVisible by rememberUpdatedState(onControlsVisible)
    val latestSeek by rememberUpdatedState(onSeek)
    val latestPictureOnly by rememberUpdatedState(pictureOnly)
    val playingVideo by rememberUpdatedState(keepScreenOn)
    val latestReadLevel by rememberUpdatedState(readLevel)
    val latestLevel by rememberUpdatedState(onLevel)
    val context = LocalContext.current
    val manager = context.getSystemService(AccessibilityManager::class.java)
    var timeout by remember(context) { mutableIntStateOf(controlsTimeout(context)) }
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
                findViewById<View>(androidx.media3.ui.R.id.exo_settings)?.contentDescription =
                    "Playback speed and audio tracks"
                setShowNextButton(false)
                setShowPreviousButton(false)
                setShowFastForwardButton(true)
                setShowRewindButton(true)
                setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { visibility ->
                    latestControlsVisible(visibility == View.VISIBLE)
                })
                if (audioOnly) {
                    controllerShowTimeoutMs = 0
                    controllerHideOnTouch = false
                } else {
                    contentDescription = "Video player"
                    setFullscreenButtonClickListener { latestFullscreen(it) }
                    var maySwipe = false
                    var classified = false
                    var swipeLevel: PlayerLevel? = null
                    var initialLevel = 0f
                    val taps = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
                        override fun onDown(event: MotionEvent): Boolean {
                            val edge = resources.displayMetrics.density * 24
                            val inset = ViewCompat.getRootWindowInsets(this@apply)?.getInsets(WindowInsetsCompat.Type.systemGestures())
                            maySwipe = playingVideo && manager?.isTouchExplorationEnabled != true &&
                                event.x > maxOf(edge, inset?.left?.toFloat() ?: 0f) &&
                                event.y > maxOf(edge, inset?.top?.toFloat() ?: 0f) &&
                                event.x < width - maxOf(edge, inset?.right?.toFloat() ?: 0f) &&
                                event.y < height - maxOf(edge, inset?.bottom?.toFloat() ?: 0f)
                            classified = false
                            swipeLevel = null
                            return true
                        }

                        override fun onSingleTapConfirmed(event: MotionEvent): Boolean = performClick()

                        override fun onDoubleTap(event: MotionEvent): Boolean {
                            if (!latestPictureOnly && manager?.isTouchExplorationEnabled != true) latestSeek(event.x >= width / 2f)
                            return true
                        }

                        override fun onScroll(
                            down: MotionEvent?,
                            current: MotionEvent,
                            distanceX: Float,
                            distanceY: Float,
                        ): Boolean {
                            if (down == null || !maySwipe || manager?.isTouchExplorationEnabled == true) return false
                            // GestureDetector has already crossed touch slop. Keep the original side and direction.
                            if (!classified) {
                                classified = true
                                swipeLevel = verticalPlayerSwipe(down.x, width, current.x - down.x, current.y - down.y)
                                swipeLevel?.let { initialLevel = latestReadLevel(it) }
                            }
                            val level = swipeLevel ?: return false
                            latestLevel(level, level.swipedValue(initialLevel, down.y - current.y, height))
                            return true
                        }
                    })
                    // Always handled here: the view would otherwise turn the same tap into a second click.
                    setOnTouchListener { _, event ->
                        if (event.actionMasked == MotionEvent.ACTION_POINTER_DOWN || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                            maySwipe = false
                            swipeLevel = null
                        }
                        if (!latestPictureOnly) taps.onTouchEvent(event)
                        true
                    }
                    ViewCompat.addAccessibilityAction(this, "Back 10 seconds") { _, _ -> latestSeek(false); true }
                    ViewCompat.addAccessibilityAction(this, "Forward 10 seconds") { _, _ -> latestSeek(true); true }
                }
            }
        },
        update = { view ->
            view.setControllerAnimationEnabled(!reduceMotion)
            val controlsChanged = view.useController == pictureOnly
            view.useController = !pictureOnly
            view.importantForAccessibility =
                if (pictureOnly) View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS else View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
            // Without this a slow first frame looks like a broken, black player.
            view.setShowBuffering(if (pictureOnly) PlayerView.SHOW_BUFFERING_NEVER else PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
            val showControls = view.player !== player || (!audioOnly && view.controllerShowTimeoutMs != timeout)
            if (!audioOnly) view.controllerShowTimeoutMs = timeout
            if (view.player !== player) view.player = player
            if (!pictureOnly && (showControls || controlsChanged)) view.showController()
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
