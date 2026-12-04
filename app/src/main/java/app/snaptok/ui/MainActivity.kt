package app.snaptok.ui

import android.Manifest
import android.content.*
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.snaptok.BuildConfig
import app.snaptok.data.*
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterIsInstance

internal const val EXTRA_DOWNLOAD_DETAILS_ID = "downloadDetailsId"
internal const val EXTRA_PLAY_DOWNLOAD_ID = "openJobId"
internal const val EXTRA_COPIED_POST_LINK = "app.snaptok.extra.COPIED_POST_LINK"
private const val FOCUSED_DOWNLOAD_STATE = "focusedDownloadId"
private const val SELECTED_PAGE_STATE = "selectedPage"

class MainActivity : ComponentActivity() {
    private val model by viewModels<MainViewModel>()
    private var focusedDownloadId by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState); enableEdgeToEdge()
        if (savedInstanceState == null) openDownloadIntent(intent)
        else {
            focusedDownloadId = savedInstanceState.getString(FOCUSED_DOWNLOAD_STATE)
            model.page.value = if (focusedDownloadId != null) 1 else savedInstanceState.getInt(SELECTED_PAGE_STATE).coerceIn(0, 2)
        }
        setContent {
            val settings by model.preferences.collectAsStateWithLifecycle()
            SnapTokTheme(settings.theme) {
                SnapTokScreen(model, focusedDownloadId, ::showDownload, ::dismissDownload, ::downloadUnavailable)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        openDownloadIntent(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(FOCUSED_DOWNLOAD_STATE, focusedDownloadId)
        outState.putInt(SELECTED_PAGE_STATE, model.page.value)
    }

    private fun openDownloadIntent(intent: Intent) {
        val detailsId = intent.getStringExtra(EXTRA_DOWNLOAD_DETAILS_ID)
        if (!detailsId.isNullOrBlank()) {
            showDownload(detailsId)
            return
        }
        if (BuildConfig.PUBLIC_PREVIEW) {
            val copied = intent.getStringExtra(EXTRA_COPIED_POST_LINK)
            intent.removeExtra(EXTRA_COPIED_POST_LINK)
            copied?.let(::publicPostLink)?.let { link ->
                model.closePlayer()
                focusedDownloadId = null
                model.input.value = link.toString()
                model.page.value = 0
                return
            }
        }
        intent.getStringExtra(EXTRA_PLAY_DOWNLOAD_ID)?.let { id ->
            focusedDownloadId = null
            model.openJob(id)
        }
        if (intent.getBooleanExtra("showLibrary", false)) {
            focusedDownloadId = null
            model.page.value = 1
        }
    }

    private fun showDownload(id: String) {
        model.closePlayer()
        focusedDownloadId = id
        model.page.value = 1
    }

    private fun dismissDownload(id: String) {
        if (focusedDownloadId == id) focusedDownloadId = null
    }

    private fun downloadUnavailable(id: String) {
        if (focusedDownloadId != id) return
        dismissDownload(id)
        model.notify("This download is no longer in Library.")
    }

    override fun onPostResume() {
        super.onPostResume()
        if (intent.getBooleanExtra("restoreFloating", false)) {
            intent.removeExtra("restoreFloating")
            if (!BuildConfig.PUBLIC_PREVIEW && android.provider.Settings.canDrawOverlays(this)) {
                runCatching { ContextCompat.startForegroundService(this, Intent(this, app.snaptok.overlay.FloatingSaveService::class.java)) }
            }
        }
    }
}

@Composable
private fun SnapTokScreen(
    model: MainViewModel,
    focusedDownloadId: String?,
    showDownload: (String) -> Unit,
    dismissDownload: (String) -> Unit,
    downloadUnavailable: (String) -> Unit
) {
    val jobs by model.jobs.collectAsStateWithLifecycle()
    val preferences by model.preferences.collectAsStateWithLifecycle()
    val player by model.player.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val tab by model.page.collectAsStateWithLifecycle()
    var destinationPlatform by rememberSaveable { mutableStateOf<String?>(null) }
    val pageState = rememberSaveableStateHolder()
    val snackbar = remember { SnackbarHostState() }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { it?.let(model::chooseFolder) }
    var folderRetryId by rememberSaveable { mutableStateOf<String?>(null) }
    val retryFolderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val jobId = folderRetryId
        folderRetryId = null
        if (uri != null && jobId != null) model.retryWithFolder(jobId, uri)
    }
    fun folder() { picker.launch(preferences.options.destinationTreeUri?.toUri()) }
    fun chooseRetryFolder(job: DownloadJob) {
        if (folderRetryId != null) return
        folderRetryId = job.id
        try {
            retryFolderPicker.launch(job.destinationTreeUri?.toUri())
        } catch (_: ActivityNotFoundException) {
            folderRetryId = null
            model.notify("Android could not open the folder picker.")
        }
    }
    LaunchedEffect(model) { model.events.filterIsInstance<UiEvent.Message>().collectLatest { event ->
        val result = snackbar.showSnackbar(event.text, actionLabel = if (event.openJobId != null) "Open" else null)
        if (result == SnackbarResult.ActionPerformed) event.openJobId?.let(model::openJob)
    } }
    BackHandler(enabled = tab != 0 && player == null) {
        if (tab == 1 && focusedDownloadId != null) dismissDownload(focusedDownloadId)
        else model.page.value = 0
    }
    player?.let { if (it.outputs().any { output -> output.mimeType.startsWith("image/") }) PhotoAlbumScreen(it, model::closePlayer) else PlayerScreen(it, model::closePlayer) }
    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = { NavigationBar {
            listOf("Save" to SnapIcons.AddCircleOutline, "Library" to SnapIcons.VideoLibrary, "Settings" to SnapIcons.Tune).forEachIndexed { index, item ->
                NavigationBarItem(selected = tab == index, onClick = {
                    focusedDownloadId?.let(dismissDownload)
                    model.page.value = index
                }, icon = { Icon(item.second, null) }, label = { Text(item.first) })
            }
        } }
    ) { padding ->
        Crossfade(targetState = tab, animationSpec = tween(if (preferences.reduceMotion) 0 else 180), label = "Page transition", modifier = Modifier.padding(padding)) { page ->
            pageState.SaveableStateProvider(page) {
            when (page) {
                0 -> if (BuildConfig.PUBLIC_PREVIEW) {
                    PublicSaveScreen(model, jobs, preferences.options, { model.page.value = 1 }, showDownload)
                } else {
                    SaveScreen(model, jobs, preferences, { platform ->
                        destinationPlatform = platform
                        model.page.value = 2
                    }, { model.page.value = 1 }, showDownload)
                }
                1 -> LibraryScreen(model, jobs, preferences, focusedDownloadId, showDownload, dismissDownload,
                    downloadUnavailable, ::chooseRetryFolder, handlesBack = tab == 1 && player == null)
                else -> SettingsScreen(model, preferences, ::folder, destinationPlatform, { destinationPlatform = null }) {
                    runCatching {
                        context.startActivity(Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.packageName))
                    }.onFailure { model.notify("Android could not open notification settings.") }
                }
            }
            }
        }
    }
}

fun shareSaved(context: Context, job: DownloadJob) {
    try {
        val outputs = job.outputs(); require(outputs.isNotEmpty())
        val uris = ArrayList(outputs.map { it.uri.toUri() })
        val type = outputs.map { it.mimeType }.distinct().singleOrNull() ?: if (outputs.all { it.mimeType.startsWith("image/") }) "image/*" else "*/*"
        val intent = Intent(if (uris.size == 1) Intent.ACTION_SEND else Intent.ACTION_SEND_MULTIPLE).setType(type)
        if (uris.size == 1) intent.putExtra(Intent.EXTRA_STREAM, uris.first()) else intent.putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
        intent.clipData = ClipData.newRawUri("Saved media", uris.first()).apply { uris.drop(1).forEach { addItem(ClipData.Item(it)) } }
        context.startActivity(Intent.createChooser(intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Share saved media"))
    } catch (_: Exception) { Toast.makeText(context, "Saved file unavailable. Check your folder.", Toast.LENGTH_LONG).show() }
}
