package app.snaptok.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.snaptok.data.DownloadOptions
import kotlin.math.roundToInt

enum class PhotoOptionsScope { Defaults, CurrentDownload }

@Composable
fun PhotoOptions(
    options: DownloadOptions,
    scope: PhotoOptionsScope = PhotoOptionsScope.Defaults,
    reduceMotion: Boolean = false,
    change: (DownloadOptions) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ChoiceRow(
            "Photo post output",
            listOf("images", "slideshow", "both"),
            options.photoMode,
        ) { change(options.copy(photoMode = it)) }
        Text(
            when {
                options.photoMode == "images" -> when (scope) {
                    PhotoOptionsScope.Defaults -> "Saves original images in order for shared links and new downloads."
                    PhotoOptionsScope.CurrentDownload -> "Saves original images in order for this post."
                }
                else -> when (scope) {
                    PhotoOptionsScope.Defaults -> "Combines images in order without cropping for shared links and new downloads."
                    PhotoOptionsScope.CurrentDownload -> "Combines images in order without cropping for this post."
                }
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (options.photoMode != "images") {
            Text("${options.slideSeconds} seconds per image", style = MaterialTheme.typography.labelLarge)
            TitaniumPillSlider(
                value = options.slideSeconds.toFloat(),
                valueRange = 2f..10f,
                onValueChange = { change(options.copy(slideSeconds = it.roundToInt().coerceIn(2, 10))) },
                onValueChangeFinished = {},
                reduceMotion = reduceMotion,
                contentDescriptionText = "Seconds per image",
                stateDescriptionText = "${options.slideSeconds} seconds",
                steps = 7,
            )
            SettingsToggle(
                "Include music",
                "Uses the post’s sound if available; otherwise offers a retry without music.",
                options.slideMusic,
            ) { change(options.copy(slideMusic = it)) }
        }
    }
}
