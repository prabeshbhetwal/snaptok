package app.snaptok.ui

import android.content.Context
import android.provider.Settings
import android.view.Window
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.roundToInt

internal enum class PlayerLevel(val label: String, val minimum: Float) {
    Brightness("Brightness", .05f),
    Volume("Video volume", 0f),
}

internal class PlayerLevelHint(val level: PlayerLevel, val value: Float)

internal fun verticalPlayerSwipe(downX: Float, viewWidth: Int, dx: Float, dy: Float): PlayerLevel? =
    if (abs(dy) <= abs(dx) || viewWidth <= 0) null
    else if (downX < viewWidth / 2f) PlayerLevel.Brightness else PlayerLevel.Volume

internal fun PlayerLevel.swipedValue(start: Float, upwardTravel: Float, viewHeight: Int): Float =
    (start + upwardTravel / viewHeight.coerceAtLeast(1)).coerceIn(minimum, 1f)

internal fun systemBrightness(context: Context): Float =
    (Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128) / 255f)
        .coerceIn(PlayerLevel.Brightness.minimum, 1f)

@Composable
internal fun ApplyPlayerBrightness(window: Window, brightness: Float?) {
    val original = remember(window) { window.attributes.screenBrightness }
    fun setBrightness(level: Float) {
        val attributes = window.attributes
        if (attributes.screenBrightness == level) return
        attributes.screenBrightness = level
        window.attributes = attributes
    }
    SideEffect { setBrightness(brightness ?: original) }
    DisposableEffect(window) {
        onDispose { setBrightness(original) }
    }
}

@Composable
internal fun PlayerLevelDialog(
    brightness: Float?,
    volume: Float,
    onBrightness: (Float?) -> Unit,
    onVolume: (Float) -> Unit,
    showPip: Boolean,
    openPip: (() -> Unit)?,
    dismiss: () -> Unit,
) {
    val context = LocalContext.current
    val defaultBrightness = remember(context) { systemBrightness(context) }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("Video controls") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                LevelSlider(PlayerLevel.Brightness, brightness ?: defaultBrightness, onBrightness)
                TextButton(onClick = { onBrightness(null) }, enabled = brightness != null) {
                    Text("Use system brightness")
                }
                LevelSlider(PlayerLevel.Volume, volume, onVolume)
                Text(
                    "While playing, swipe up or down on the left for brightness or on the right for volume.",
                    style = MaterialTheme.typography.bodySmall,
                )
                if (showPip) {
                    TextButton(enabled = openPip != null, onClick = { openPip?.invoke() }) { Text("Picture-in-picture") }
                }
            }
        },
        confirmButton = { TextButton(onClick = dismiss) { Text("Done") } },
    )
}

@Composable
private fun LevelSlider(level: PlayerLevel, value: Float, onValueChange: (Float) -> Unit) {
    Text(levelText(level, value))
    Slider(
        value = value,
        onValueChange = onValueChange,
        valueRange = level.minimum..1f,
        modifier = Modifier.fillMaxWidth().semantics {
            contentDescription = level.label
            stateDescription = percent(value)
        },
    )
}

@Composable
internal fun BoxScope.PlayerLevelOverlay(hint: PlayerLevelHint?) {
    if (hint != null) {
        Text(
            levelText(hint.level, hint.value),
            Modifier.align(Alignment.Center)
                .clip(RoundedCornerShape(12.dp)).background(Color.Black.copy(alpha = .8f))
                .padding(horizontal = 16.dp, vertical = 10.dp),
            color = Color.White,
            style = MaterialTheme.typography.titleMedium,
        )
    }
}

private fun levelText(level: PlayerLevel, value: Float) = "${level.label} ${percent(value)}"

private fun percent(value: Float) = "${(value * 100).roundToInt()}%"
