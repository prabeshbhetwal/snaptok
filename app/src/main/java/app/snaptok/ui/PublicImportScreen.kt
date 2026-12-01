package app.snaptok.ui

import android.content.ActivityNotFoundException
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.snaptok.R
import app.snaptok.core.PublicPreviewPolicy
import app.snaptok.core.VideoLink
import app.snaptok.data.DownloadOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.URI
import kotlin.math.roundToInt

internal const val MAX_IMPORT_FILES = 50
private const val MAX_SHARED_LINK_LENGTH = 16_384
private val mediaTypes = arrayOf("video/mp4", "audio/mp4", "audio/x-m4a", "audio/m4a", "image/jpeg", "image/png", "image/webp")
private val soundtrackTypes = arrayOf("audio/mp4", "audio/x-m4a", "audio/m4a")
private val webLink = Regex("https?://[^\\s<>\"]+", RegexOption.IGNORE_CASE)

/** Accept a recognised post and hand its canonical HTTPS URL to Android only after a tap. */
internal fun publicPostLink(text: String): Uri? {
    if (text.length > MAX_SHARED_LINK_LENGTH) return null
    val raw = webLink.findAll(text).map { it.value.trimEnd('.', ',', ';', '!', '?', ')', ']', '}') }
        .distinct().singleOrNull() ?: return null
    val address = runCatching { URI(raw) }.getOrNull() ?: return null
    if (!address.scheme.equals("https", ignoreCase = true) || address.host == null ||
        address.userInfo != null || address.port != -1) return null
    return runCatching { Uri.parse(VideoLink.parse(raw).url) }.getOrNull()
}

internal fun isReadableContentUri(uri: Uri): Boolean =
    uri.scheme == "content" && !uri.authority.isNullOrBlank() && uri.userInfo == null && uri.fragment == null

internal fun openPublicPost(context: Context, uri: Uri, notify: (String) -> Unit) {
    if (publicPostLink(uri.toString()) != uri) {
        notify("Use a supported HTTPS post link.")
        return
    }
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE))
    } catch (_: ActivityNotFoundException) {
        notify("Android could not find an app to open this link.")
    } catch (_: SecurityException) {
        notify("Android could not open this link.")
    }
}

@Composable
internal fun PublicImportScreen(model: MainViewModel, defaults: DownloadOptions, library: () -> Unit) {
    val context = LocalContext.current
    val status by model.mediaImport.collectAsStateWithLifecycle()
    val postText by model.input.collectAsStateWithLifecycle()
    val selection by model.importSelection.collectAsStateWithLifecycle()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        if (uris.size <= MAX_IMPORT_FILES && uris.all(::isReadableContentUri)) {
            model.selectImportFiles(uris.distinct())
        } else {
            model.notify("Choose up to $MAX_IMPORT_FILES files from Android’s file picker.")
        }
    }
    val busy = status == MediaImportStatus.Importing
    val link = publicPostLink(postText)
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(SnapTokLayout.PagePadding),
        verticalArrangement = Arrangement.spacedBy(SnapTokLayout.SectionGap),
    ) {
        PageHeading(title = "Import media")
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(SnapTokLayout.PagePadding), verticalArrangement = Arrangement.spacedBy(SnapTokLayout.ItemGap)) {
                Text("From your device", style = MaterialTheme.typography.titleMedium)
                Text("Choose MP4 videos, M4A audio, or JPEG, PNG and WebP photos. You can also share saved files from another app.")
                OutlinedButton(onClick = {
                    try {
                        picker.launch(mediaTypes)
                    } catch (_: ActivityNotFoundException) {
                        model.notify("Android could not open the file picker.")
                    }
                }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                    Text(if (selection.isEmpty()) "Choose files" else "Change files")
                }
                ImportSelection(selection, defaults, model, library, model::notify)
            }
        }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(SnapTokLayout.PagePadding), verticalArrangement = Arrangement.spacedBy(SnapTokLayout.ItemGap)) {
                Text("Open a social post", style = MaterialTheme.typography.titleMedium)
                Text(PublicPreviewPolicy.IMPORT_FROM_SOURCE)
                OutlinedTextField(
                    value = postText,
                    onValueChange = { model.input.value = it.take(MAX_SHARED_LINK_LENGTH) },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("HTTPS post link") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                )
                TextButton(onClick = {
                    val clipboard = context.getSystemService(ClipboardManager::class.java).primaryClip
                    val text = clipboard?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text
                    if (text.isNullOrBlank()) model.notify("Copy a post link first.")
                    else model.input.value = text.toString().take(MAX_SHARED_LINK_LENGTH)
                }) { Text("Paste link") }
                OutlinedButton(
                    onClick = { link?.let { openPublicPost(context, it, model::notify) } },
                    enabled = link != null,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Open original post") }
                if (postText.isNotBlank() && link == null) {
                    Text("Enter one HTTPS post link from a supported platform.", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        Text(stringResource(R.string.download_use_notice), style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
internal fun ImportSelection(
    files: List<Uri>,
    defaults: DownloadOptions,
    model: MainViewModel,
    library: () -> Unit,
    notify: (String) -> Unit,
) {
    if (files.isEmpty()) return
    val context = LocalContext.current
    val onlyPhotos by produceState<Boolean?>(null, files) {
        value = null
        value = withContext(Dispatchers.IO) {
            files.all { uri -> runCatching { context.contentResolver.getType(uri)?.startsWith("image/") == true }.getOrDefault(false) }
        }
    }
    var mode by rememberSaveable(files, defaults.photoMode) { mutableStateOf(defaults.photoMode) }
    var duration by rememberSaveable(files, defaults.slideSeconds) { mutableStateOf(defaults.slideSeconds) }
    val status by model.mediaImport.collectAsStateWithLifecycle()
    val soundtrack by model.importSoundtrack.collectAsStateWithLifecycle()
    val soundtrackPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && isReadableContentUri(uri)) model.selectImportSoundtrack(uri)
    }
    when (val state = status) {
        MediaImportStatus.Importing -> {
            Text("Importing files…")
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        is MediaImportStatus.Saved -> {
            Text(when (state.count) {
                0 -> "Already in Library."
                1 -> "Added 1 item to Library."
                else -> "Added ${state.count} items to Library."
            })
            Button(onClick = library, modifier = Modifier.fillMaxWidth()) { Text("View Library") }
        }
        else -> {
            Text(if (files.size == 1) "1 file selected" else "${files.size} files selected")
            if (onlyPhotos == true) {
                ChoiceRow("Save photos as", listOf("images", "slideshow", "both"), mode) { mode = it }
                if (mode != "images") {
                    Text("$duration seconds per image", style = MaterialTheme.typography.bodySmall)
                    Slider(
                        value = duration.toFloat(),
                        onValueChange = { duration = it.roundToInt().coerceIn(2, 10) },
                        valueRange = 2f..10f,
                        steps = 7,
                        modifier = Modifier.semanticsLabel("Seconds per image"),
                    )
                    if (soundtrack == null) {
                        TextButton(onClick = {
                            try {
                                soundtrackPicker.launch(soundtrackTypes)
                            } catch (_: ActivityNotFoundException) {
                                notify("Android could not open the audio picker.")
                            }
                        }) { Text("Add M4A audio") }
                    } else {
                        TextButton(onClick = { model.selectImportSoundtrack(null) }) { Text("Remove audio") }
                    }
                    Text("Photos follow the order supplied by the file picker or sharing app.", style = MaterialTheme.typography.bodySmall)
                }
            }
            if (state is MediaImportStatus.Failed) {
                Text(state.message, color = MaterialTheme.colorScheme.error)
            }
            Button(
                onClick = {
                    val output = if (onlyPhotos == true) mode else "images"
                    val audio = soundtrack.takeIf { output != "images" }
                    model.importFiles(files, defaults.copy(photoMode = output, slideSeconds = duration, slideMusic = audio != null), audio)
                },
                enabled = onlyPhotos != null,
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Import selected files") }
        }
    }
}
