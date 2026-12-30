package app.snaptok.ui

import android.content.pm.ActivityInfo
import android.view.Window
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/** Draws behind the system bars, so hiding them never moves the picture. Content adds its own insets. */
internal val EdgeToEdgeDialog = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)

/** Call inside a dialog. The bars belong to its window, so they return by themselves when it closes. */
@Composable
internal fun DialogSystemBars(hidden: Boolean) {
    val view = LocalView.current
    val window = (view.parent as? DialogWindowProvider)?.window ?: return
    WindowSystemBars(window, hidden)
}

@Composable
internal fun WindowSystemBars(window: Window, hidden: Boolean) {
    val view = LocalView.current
    LaunchedEffect(window, hidden) {
        WindowCompat.getInsetsController(window, view).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (hidden) hide(WindowInsetsCompat.Type.systemBars()) else show(WindowInsetsCompat.Type.systemBars())
        }
    }
}

/** Turns the screen to suit the video while [fullscreen]. [tall] is null until the size of the video is known. */
@Composable
internal fun FullscreenOrientation(fullscreen: Boolean, tall: Boolean?) {
    val activity = LocalActivity.current ?: return
    LaunchedEffect(activity, fullscreen, tall) {
        if (fullscreen && tall != null) {
            activity.requestedOrientation =
                if (tall) ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
    }
    DisposableEffect(activity, fullscreen) {
        onDispose {
            // The turn itself recreates the activity. Undoing it then would turn the screen back and forth.
            if (fullscreen && !activity.isChangingConfigurations) {
                activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            }
        }
    }
}
