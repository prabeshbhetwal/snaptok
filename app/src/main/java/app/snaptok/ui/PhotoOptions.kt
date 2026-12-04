package app.snaptok.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import app.snaptok.data.DownloadOptions
import kotlin.math.roundToInt

enum class PhotoOptionsScope { Defaults, CurrentDownload, ImportDefaults }

@Composable
fun PhotoOptions(
    options: DownloadOptions,
    scope: PhotoOptionsScope = PhotoOptionsScope.Defaults,
    change: (DownloadOptions) -> Unit
) {
    val importDefaults = scope == PhotoOptionsScope.ImportDefaults
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ChoiceRow(if (importDefaults) "Photo output" else "Photo post output",
            listOf("images", "slideshow", "both"), options.photoMode) { change(options.copy(photoMode = it)) }
        Text(
            when (scope) {
                PhotoOptionsScope.Defaults -> "Default for shared links, the floating Save button and new downloads."
                PhotoOptionsScope.CurrentDownload -> "Applies to this download if the link opens a photo post."
                PhotoOptionsScope.ImportDefaults -> "Starting choices for a selection of photos."
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (options.photoMode != "images") {
            Text("${options.slideSeconds} seconds per image", style = MaterialTheme.typography.labelLarge)
            Slider(options.slideSeconds.toFloat(), { change(options.copy(slideSeconds = it.roundToInt().coerceIn(2, 10))) }, valueRange = 2f..10f, steps = 7,
                modifier = Modifier.semantics {
                    contentDescription = "Seconds per image"
                    stateDescription = "${options.slideSeconds} seconds"
                })
            if (importDefaults) {
                Text("Choose an optional soundtrack when you save a slideshow.", style = MaterialTheme.typography.bodySmall)
            } else {
                SettingsToggle("Include music", "Uses the post’s available sound and repeats it to fit the slideshow. If unavailable, we ask you to retry without music.", options.slideMusic) { change(options.copy(slideMusic = it)) }
                Text("Images keep their original order and fit without cropping. The slideshow uses your chosen timing; swiping has no fixed original timeline.", style = MaterialTheme.typography.bodySmall)
            }
        } else Text("Original images are saved individually. Image files do not include music.", style = MaterialTheme.typography.bodySmall)
    }
}
