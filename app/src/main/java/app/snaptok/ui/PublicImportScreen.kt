package app.snaptok.ui

import android.content.ActivityNotFoundException
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.snaptok.R
import app.snaptok.core.PublicPreviewPolicy
import app.snaptok.core.VideoLink
import app.snaptok.data.DownloadJob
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
    return runCatching { VideoLink.parse(raw).url.toUri() }.getOrNull()
}

internal fun isReadableContentUri(uri: Uri, internalPackage: String? = null): Boolean {
    val authority = uri.authority
    return uri.scheme == "content" && !authority.isNullOrBlank() && uri.userInfo == null && uri.fragment == null &&
        (internalPackage == null || (authority != internalPackage && !authority.startsWith("$internalPackage.")))
}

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
internal fun PublicSaveScreen(
    model: MainViewModel,
    jobs: List<DownloadJob>,
    defaults: DownloadOptions,
    library: () -> Unit,
    showDownload: (String) -> Unit,
) {
    val context = LocalContext.current
    val status by model.mediaImport.collectAsStateWithLifecycle()
    val postText by model.input.collectAsStateWithLifecycle()
    val selection by model.importSelection.collectAsStateWithLifecycle()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        if (uris.size <= MAX_IMPORT_FILES && uris.all { isReadableContentUri(it, context.packageName) }) {
            model.selectImportFiles(uris.distinct())
        } else {
            model.notify("Choose up to $MAX_IMPORT_FILES files from Android’s file picker.")
        }
    }
    val busy = status == MediaImportStatus.Importing
    val link = remember(postText) { publicPostLink(postText) }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(SnapTokLayout.PagePadding),
        verticalArrangement = Arrangement.spacedBy(SnapTokLayout.SectionGap),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(SnapTokLayout.ItemGap)) {
            PageHeading(title = "Save a post")
            SaveLinkField(postText, onChange = { model.input.value = it.take(MAX_SHARED_LINK_LENGTH) })
            PasteLinkButton(onPaste = {
                val clipboard = runCatching { context.getSystemService(ClipboardManager::class.java)?.primaryClip }.getOrNull()
                val text = clipboard?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text
                if (text.isNullOrBlank()) model.notify("Copy a post link first.")
                else model.input.value = text.toString().take(MAX_SHARED_LINK_LENGTH)
            })
            if (postText.isNotBlank() && link == null) {
                Text(
                    "Enter one HTTPS post link from a supported platform.",
                    Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Button(
                onClick = { link?.let { openPublicPost(context, it, model::notify) } },
                enabled = link != null,
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Open original post") }
            SettingsDetail(PublicPreviewPolicy.IMPORT_FROM_SOURCE)
        }
        Column(verticalArrangement = Arrangement.spacedBy(SnapTokLayout.ItemGap)) {
            TextButton(onClick = {
                try {
                    picker.launch(mediaTypes)
                } catch (_: ActivityNotFoundException) {
                    model.notify("Android could not open the file picker.")
                }
            }, enabled = !busy) {
                Text(if (selection.isEmpty()) "Import files" else "Choose other files")
            }
            if (selection.isNotEmpty()) {
                OutlinedCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(SnapTokLayout.PagePadding), verticalArrangement = Arrangement.spacedBy(SnapTokLayout.ItemGap)) {
                        ImportSelection(selection, defaults, model, library, model::notify)
                    }
                }
            }
        }
        RecentSaves(jobs, library, model::openJob, showDownload)
        Text(stringResource(R.string.download_use_notice), style = MaterialTheme.typography.bodySmall)
    }
}

@OptIn(ExperimentalLayoutApi::class)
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
            files.all { uri ->
                runCatching {
                    val type = context.contentResolver.getType(uri)
                    if (type != null) type.startsWith("image/")
                    else {
                        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
                        bounds.outMimeType in setOf("image/jpeg", "image/png", "image/webp")
                    }
                }.getOrDefault(false)
            }
        }
    }
    var mode by rememberSaveable(files, defaults.photoMode) { mutableStateOf(defaults.photoMode) }
    var duration by rememberSaveable(files, defaults.slideSeconds) { mutableIntStateOf(defaults.slideSeconds) }
    val status by model.mediaImport.collectAsStateWithLifecycle()
    val soundtrack by model.importSoundtrack.collectAsStateWithLifecycle()
    val soundtrackPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        if (isReadableContentUri(uri, context.packageName)) model.selectImportSoundtrack(uri)
        else notify("Choose an M4A audio file from Android’s file picker.")
    }
    when (val state = status) {
        MediaImportStatus.Importing -> {
            Text("Importing files…", Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            LinearProgressIndicator(Modifier.fillMaxWidth().semanticsLabel("Importing selected files"))
        }
        is MediaImportStatus.Saved -> {
            Text(
                when (state.count) {
                    0 -> "Already in Library."
                    1 -> "Added 1 item to Library."
                    else -> "Added ${state.count} items to Library."
                },
                Modifier.semantics { liveRegion = LiveRegionMode.Polite }
            )
            Button(onClick = library, modifier = Modifier.fillMaxWidth()) { Text("View Library") }
            TextButton(onClick = model::clearImportSelection) { Text("Clear selection") }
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
                        modifier = Modifier.semantics {
                            contentDescription = "Seconds per image"
                            stateDescription = "$duration seconds"
                        },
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
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(SnapTokLayout.ItemGap)) {
                            SettingsDetail("M4A soundtrack selected")
                            TextButton(onClick = { model.selectImportSoundtrack(null) }) { Text("Remove audio") }
                        }
                    }
                    Text("Photos follow the order supplied by the file picker or sharing app.", style = MaterialTheme.typography.bodySmall)
                }
            }
            if (state is MediaImportStatus.Failed) {
                Text(state.message, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error)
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
