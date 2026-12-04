package app.snaptok.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.IntentCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import app.snaptok.BuildConfig
import app.snaptok.R
import app.snaptok.SnapTokApplication
import app.snaptok.core.PublicPreviewPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

class ShareActivity : ComponentActivity() {
    private val model by viewModels<MainViewModel>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val mimeType = intent.type?.substringBefore(';')?.trim()?.lowercase()
        if (!BuildConfig.PUBLIC_PREVIEW && intent.action == Intent.ACTION_SEND && mimeType == "text/plain") {
            queueLink()
        } else {
            showSharedContent()
        }
    }

    private fun showSharedContent() {
        val request = runCatching { readPublicShare(intent, packageName) }.getOrDefault(PublicShare.Invalid)
        setContent {
            val preferences by model.preferences.collectAsStateWithLifecycle()
            val status by model.mediaImport.collectAsStateWithLifecycle()
            SnapTokTheme(preferences.theme) {
                Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                    Card(Modifier.widthIn(max = 480.dp)) {
                        Column(
                            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            when (request) {
                                is PublicShare.Post -> {
                                    Text("Open a social post", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                                    Text(PublicPreviewPolicy.IMPORT_FROM_SOURCE)
                                    Button(
                                        onClick = { openPublicPost(this@ShareActivity, request.uri, ::showMessage) },
                                        modifier = Modifier.fillMaxWidth(),
                                    ) { Text("Open original post") }
                                }
                                is PublicShare.Files -> {
                                    Text("Import shared media", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                                    Text(stringResource(R.string.download_use_notice), style = MaterialTheme.typography.bodySmall)
                                    ImportSelection(request.uris, preferences.options, model, ::openLibrary, ::showMessage)
                                }
                                PublicShare.Invalid -> {
                                    Text("Could not open this share", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                                    Text("Share a supported post link or up to $MAX_IMPORT_FILES readable media files.")
                                }
                            }
                            if (status != MediaImportStatus.Importing) {
                                TextButton(onClick = ::finish) { Text("Back") }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun showMessage(text: String) {
        Toast.makeText(this, text, Toast.LENGTH_LONG).show()
    }

    private fun openLibrary() {
        startActivity(
            Intent(this, MainActivity::class.java)
                .putExtra("showLibrary", true)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        )
        finish()
    }

    private fun queueLink() {
        val error = mutableStateOf<String?>(null)
        setContent {
            SnapTokTheme((application as app.snaptok.SnapTokApplication).container.preferences.snapshot().theme) {
                Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                    Card {
                        Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text("SnapTok", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                            Text(
                                error.value ?: "Adding to your download queue…",
                                Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                            )
                            if (error.value != null) TextButton(onClick = { finish() }) { Text("Back") }
                            else {
                                Text(stringResource(R.string.download_use_notice), style = MaterialTheme.typography.bodySmall)
                                LinearProgressIndicator(Modifier.fillMaxWidth().semanticsLabel("Adding link to download queue"))
                            }
                        }
                    }
                }
            }
        }
        lifecycleScope.launch {
            try {
                val text = intent.sharedPostText()
                val message = (application as SnapTokApplication).container.queue.enqueue(text)
                Toast.makeText(this@ShareActivity, message, Toast.LENGTH_SHORT).show()
                finish()
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                error.value = if (e is IllegalArgumentException) e.message else "Could not schedule this download. Open SnapTok to recover the queue."
            }
        }
    }
}

internal sealed interface PublicShare {
    data class Post(val uri: Uri) : PublicShare
    data class Files(val uris: List<Uri>) : PublicShare
    data object Invalid : PublicShare
}

private fun Intent.sharedPostText(): String {
    val extra = getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
    val item = clipData?.takeIf { it.itemCount == 1 }?.getItemAt(0)
    val link = item?.uri?.takeIf { it.scheme in setOf("http", "https") }
    return listOfNotNull(extra, item?.text?.toString(), link?.toString()).distinct().joinToString("\n")
}

internal fun readPublicShare(intent: Intent, internalPackage: String? = null): PublicShare {
    val action = intent.action
    val mimeType = intent.type?.substringBefore(';')?.trim()?.lowercase().orEmpty()
    if (action == Intent.ACTION_SEND && mimeType == "text/plain") {
        val text = intent.sharedPostText()
        return publicPostLink(text)?.let { PublicShare.Post(it) } ?: PublicShare.Invalid
    }
    if (action != Intent.ACTION_SEND && action != Intent.ACTION_SEND_MULTIPLE) return PublicShare.Invalid
    val subtype = mimeType.substringAfter('/', "")
    if (mimeType.substringBefore('/') !in setOf("video", "image", "audio") ||
        !subtype.matches(Regex("[a-z0-9.+_-]+|\\*")) ||
        intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION == 0) return PublicShare.Invalid

    val extras = if (action == Intent.ACTION_SEND_MULTIPLE) {
        IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
    } else {
        listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
    }
    val clip = intent.clipData
    val uris = if (extras.isEmpty() && clip != null) {
        if (clip.itemCount !in 1..MAX_IMPORT_FILES) return PublicShare.Invalid
        (0 until clip.itemCount).map { clip.getItemAt(it).uri ?: return PublicShare.Invalid }
    } else extras
    if (uris.size !in 1..MAX_IMPORT_FILES || !uris.all { isReadableContentUri(it, internalPackage) }) return PublicShare.Invalid
    if (action == Intent.ACTION_SEND && uris.size != 1) return PublicShare.Invalid
    return PublicShare.Files(uris.distinct())
}
