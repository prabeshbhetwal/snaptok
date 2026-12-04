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
            when (scope) {
                PhotoOptionsScope.Defaults -> "Default for shared links, the floating Save button and new downloads."
                PhotoOptionsScope.CurrentDownload -> "Applies to this download if the link opens a photo post."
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
                "Uses the post’s available sound and repeats it to fit the slideshow. If unavailable, we ask you to retry without music.",
                options.slideMusic,
            ) { change(options.copy(slideMusic = it)) }
            Text(
                "Images keep their original order and fit without cropping. The slideshow uses your chosen timing.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            Text(
                "Original images are saved individually. Image files do not include music.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
