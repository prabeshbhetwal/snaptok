package app.snaptok.ui

import android.content.*
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.ViewModelProvider
import app.snaptok.data.*
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import kotlinx.coroutines.flow.filterIsInstance

internal const val EXTRA_DOWNLOAD_DETAILS_ID = "downloadDetailsId"
internal const val EXTRA_PLAY_DOWNLOAD_ID = "openJobId"
internal const val EXTRA_COPIED_POST_LINK = "app.snaptok.extra.COPIED_POST_LINK"
internal const val EXTRA_OPEN_FLOATING_SETTINGS = "openFloatingSettings"
internal const val ACTION_SHORTCUT_SAVE_CLIPBOARD = "app.snaptok.SHORTCUT_SAVE_CLIPBOARD"
internal const val ACTION_SHORTCUT_TOGGLE_FLOATING = "app.snaptok.SHORTCUT_TOGGLE_FLOATING"
internal const val ACTION_SHORTCUT_LIBRARY = "app.snaptok.SHORTCUT_LIBRARY"
private const val FOCUSED_DOWNLOAD_STATE = "focusedDownloadId"
private const val SELECTED_PAGE_STATE = "selectedPage"
private const val ROOT_PAGE_STATE = "rootPage"

class MainActivity : ComponentActivity() {
    private val model by viewModels<MainViewModel> { ViewModelProvider.AndroidViewModelFactory(application) }
    private var focusedDownloadId by mutableStateOf<String?>(null)
    private var pendingSettingsSubpage by mutableStateOf<String?>(null)
    private var rootPage by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) {
            if (intent.action == Intent.ACTION_MAIN && intent.hasCategory(Intent.CATEGORY_LAUNCHER)) {
                rootPage = 1
                model.page.value = 1
            }
            if (openDownloadIntent(intent, fromCreate = true)) {
                finish()
                return
            }
        } else {
            focusedDownloadId = savedInstanceState.getString(FOCUSED_DOWNLOAD_STATE)
            rootPage = savedInstanceState.getInt(ROOT_PAGE_STATE)
            model.page.value = if (focusedDownloadId != null) 1 else savedInstanceState.getInt(SELECTED_PAGE_STATE).coerceIn(0, 2)
        }
        setContent {
            val settings by model.preferences.collectAsStateWithLifecycle()
            SnapTokTheme(mode = settings.theme, dynamicColor = settings.dynamicColor, reduceMotion = settings.reduceMotion) {
                SnapTokScreen(
                    model = model,
                    rootPage = rootPage,
                    focusedDownloadId = focusedDownloadId,
                    pendingSettingsSubpage = pendingSettingsSubpage,
                    clearPendingSettingsSubpage = { pendingSettingsSubpage = null },
                    showDownload = ::showDownload,
                    dismissDownload = ::dismissDownload,
                    downloadUnavailable = ::downloadUnavailable,
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        openDownloadIntent(intent, fromCreate = false)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(FOCUSED_DOWNLOAD_STATE, focusedDownloadId)
        outState.putInt(SELECTED_PAGE_STATE, model.page.value)
        outState.putInt(ROOT_PAGE_STATE, rootPage)
    }

    private fun openDownloadIntent(intent: Intent, fromCreate: Boolean = false): Boolean {
        when (intent.action) {
            ACTION_SHORTCUT_SAVE_CLIPBOARD -> {
                intent.action = null
                startActivity(
                    Intent(this, app.snaptok.overlay.SaveClipboardActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION),
                )
                return fromCreate
            }
            ACTION_SHORTCUT_TOGGLE_FLOATING -> {
                intent.action = null
                val serviceIntent = Intent(this, app.snaptok.overlay.FloatingSaveService::class.java)
                if (app.snaptok.overlay.FloatingSaveService.active.value) {
                    stopService(serviceIntent)
                    Toast.makeText(this, "Floating Save hidden.", Toast.LENGTH_SHORT).show()
                    return fromCreate
                }
                if (android.provider.Settings.canDrawOverlays(this)) {
                    runCatching { ContextCompat.startForegroundService(this, serviceIntent) }
                    return fromCreate
                }
                focusedDownloadId = null
                pendingSettingsSubpage = "floating"
                model.page.value = 2
                return false
            }
            ACTION_SHORTCUT_LIBRARY -> {
                intent.action = null
                focusedDownloadId = null
                model.page.value = 1
                return false
            }
        }
        val detailsId = intent.getStringExtra(EXTRA_DOWNLOAD_DETAILS_ID)
        if (!detailsId.isNullOrBlank()) {
            showDownload(detailsId)
            return false
        }
        val copied = intent.getStringExtra(EXTRA_COPIED_POST_LINK)
        if (!copied.isNullOrBlank()) {
            rootPage = 0
            intent.removeExtra(EXTRA_COPIED_POST_LINK)
            model.closePlayer()
            focusedDownloadId = null
            model.invalidateQualities()
            model.input.value = copied
            model.page.value = 0
            return false
        }
        if (intent.getBooleanExtra(EXTRA_OPEN_FLOATING_SETTINGS, false)) {
            intent.removeExtra(EXTRA_OPEN_FLOATING_SETTINGS)
            model.closePlayer()
            focusedDownloadId = null
            pendingSettingsSubpage = "floating"
            model.page.value = 2
            return false
        }
        intent.getStringExtra(EXTRA_PLAY_DOWNLOAD_ID)?.let { id ->
            focusedDownloadId = null
            model.openJob(id)
        }
        if (intent.getBooleanExtra("showLibrary", false)) {
            focusedDownloadId = null
            model.page.value = 1
        }
        return false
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
            if (android.provider.Settings.canDrawOverlays(this)) {
                runCatching {
                    ContextCompat.startForegroundService(
                        this,
                        Intent(this, app.snaptok.overlay.FloatingSaveService::class.java),
                    )
                }
            }
        }
    }
}

@Composable
private fun SnapTokScreen(
    model: MainViewModel,
    rootPage: Int,
    focusedDownloadId: String?,
    pendingSettingsSubpage: String?,
    clearPendingSettingsSubpage: () -> Unit,
    showDownload: (String) -> Unit,
    dismissDownload: (String) -> Unit,
    downloadUnavailable: (String) -> Unit,
) {
    val jobs by model.jobs.collectAsStateWithLifecycle()
    val preferences by model.preferences.collectAsStateWithLifecycle()
    val effectiveReduceMotion = preferences.reduceMotion || LocalEffectiveReduceMotion.current
    val player by model.player.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val tab by model.page.collectAsStateWithLifecycle()
    var destinationPlatform by rememberSaveable { mutableStateOf<String?>(null) }
    var settingsSubpage by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(pendingSettingsSubpage) {
        if (pendingSettingsSubpage != null) {
            settingsSubpage = pendingSettingsSubpage
            clearPendingSettingsSubpage()
        }
    }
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

    LaunchedEffect(model) {
        model.events.filterIsInstance<UiEvent.Message>().collect { event ->
            val result = snackbar.showSnackbar(event.text, actionLabel = if (event.openJobId != null) "Open" else null,
                duration = if (event.openJobId != null) SnackbarDuration.Long else SnackbarDuration.Short)
            if (result == SnackbarResult.ActionPerformed) event.openJobId?.let(model::openJob)
        }
    }

    model.deleteNotice?.let { notice ->
        AlertDialog(
            onDismissRequest = { model.deleteNotice = null },
            title = { Text("Download changed") },
            text = { Text(notice) },
            confirmButton = { TextButton(onClick = { model.deleteNotice = null }) { Text("OK") } },
        )
    }

    var beforeSettings by rememberSaveable { mutableIntStateOf(rootPage) }
    BackHandler(enabled = (tab != rootPage || focusedDownloadId != null) && player == null) {
        when {
            tab == 2 && settingsSubpage != null -> settingsSubpage = null
            tab == 1 && focusedDownloadId != null -> dismissDownload(focusedDownloadId)
            tab == 2 -> model.page.value = beforeSettings
            else -> model.page.value = rootPage
        }
    }

    player?.let {
        if (AlbumMedia(it.outputs()).isAlbum) {
            PhotoAlbumScreen(it, model::closePlayer)
        } else {
            PlayerScreen(it, model::closePlayer)
        }
    }

    val navItems = remember {
        listOf(
            FloatingNavItem(1, "Library", SnapIcons.VideoLibrary),
            FloatingNavItem(0, "Save", SnapIcons.AddCircleOutline),
            FloatingNavItem(2, "Settings", SnapIcons.Settings),
        )
    }
    val hazeState = rememberHazeState()
    val navScrollState = rememberFloatingNavScrollState()

    fun selectTab(index: Int) {
        navScrollState.show()
        if (tab == index) {
            if (index == 2 && settingsSubpage != null) settingsSubpage = null
            else model.requestScrollToTop(index)
            return
        }
        focusedDownloadId?.let(dismissDownload)
        if (index == 2) beforeSettings = tab
        if (index != 2) settingsSubpage = null
        model.page.value = index
    }

    val openSystemNotifications: () -> Unit = {
        runCatching {
            context.startActivity(
                Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.packageName),
            )
        }.onFailure { model.notify("Android could not open notification settings.") }
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val layout = windowLayoutInfo(maxWidth, maxHeight)
        val useRail = layout.useRail
        val semantics = LocalSnapTokSemanticColors.current
        val activeCount = remember(jobs) { jobs.count(::activeDownload) }
        val engineStale by model.engineStale.collectAsStateWithLifecycle()
        val density = LocalDensity.current
        val imeBottomPx = WindowInsets.ime.getBottom(density)
        val navBarBottomDp = with(density) { WindowInsets.navigationBars.getBottom(this).toDp() }
        val floatingBarVisible = !useRail && player == null && !navScrollState.isHidden && imeBottomPx == 0

        LaunchedEffect(tab, settingsSubpage, focusedDownloadId, useRail) {
            navScrollState.show()
        }

        val floatingBottomPadding = if (useRail) 0.dp else navBarBottomDp + SnapTokLayout.FloatingNavClearance
        val targetVisibleInset = when {
            useRail -> 0.dp
            floatingBarVisible -> navBarBottomDp + SnapTokLayout.FloatingNavHeight + SnapTokLayout.FloatingNavBottomMargin + 8.dp
            else -> navBarBottomDp
        }
        val floatingVisibleInset by animateDpAsState(
            targetValue = targetVisibleInset,
            animationSpec = if (effectiveReduceMotion) tween(0) else tween(SnapTokMotion.ENTER_MS - 40, easing = SnapTokMotion.AppleEase),
            label = "FloatingNavVisibleInset",
        )

        @Composable
        fun NavIcon(index: Int, icon: androidx.compose.ui.graphics.vector.ImageVector) {
            if (index == 1 && activeCount > 0) {
                BadgedBox(
                    badge = {
                        Badge(
                            containerColor = MaterialTheme.colorScheme.tertiary,
                            contentColor = MaterialTheme.colorScheme.onTertiary,
                        ) { Text(activeCount.coerceAtMost(99).toString()) }
                    },
                ) { Icon(icon, null) }
            } else if (index == 2 && engineStale) {
                BadgedBox(
                    badge = { Badge(containerColor = semantics.warning) },
                ) { Icon(icon, null) }
            } else {
                Icon(icon, null)
            }
        }

        CompositionLocalProvider(
            LocalFloatingNavBottomPadding provides floatingBottomPadding,
            LocalFloatingNavVisibleInset provides floatingVisibleInset,
        ) {
            Scaffold(
                modifier = if (useRail) {
                    Modifier.fillMaxSize()
                } else {
                    Modifier
                        .fillMaxSize()
                        .hazeSource(state = hazeState)
                },
                containerColor = MaterialTheme.colorScheme.background,
                contentWindowInsets = if (useRail) {
                    ScaffoldDefaults.contentWindowInsets
                } else {
                    ScaffoldDefaults.contentWindowInsets.exclude(
                        WindowInsets.navigationBars.only(WindowInsetsSides.Bottom),
                    )
                },
                bottomBar = {
                    if (useRail) {
                        Column(Modifier.navigationBarsPadding()) {
                            SnackbarHost(snackbar)
                        }
                    }
                },
            ) { padding ->
                Row(
                    Modifier
                        .fillMaxSize()
                        .padding(padding)
                        .then(if (useRail) Modifier else Modifier.nestedScroll(navScrollState.connection)),
                ) {
                    if (useRail) {
                        NavigationRail(
                            containerColor = semantics.dock,
                        ) {
                            Spacer(Modifier.height(12.dp))
                            navItems.forEach { item ->
                                NavigationRailItem(
                                    selected = tab == item.index,
                                    onClick = { selectTab(item.index) },
                                    icon = { NavIcon(item.index, item.icon) },
                                    label = { Text(item.label, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) },
                                    colors = NavigationRailItemDefaults.colors(
                                        selectedIconColor = MaterialTheme.colorScheme.primary,
                                        selectedTextColor = MaterialTheme.colorScheme.primary,
                                        indicatorColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                        unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                        unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    ),
                                )
                            }
                        }
                        VerticalDivider(thickness = SnapTokLayout.CardBorder, color = semantics.hairline)
                    }

                    Box(
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                    ) {
                        AnimatedContent(
                            targetState = tab,
                            transitionSpec = {
                                SnapTokMotion.pageTransition(
                                    forward = targetState > initialState,
                                    reduceMotion = effectiveReduceMotion,
                                )
                            },
                            modifier = Modifier.fillMaxSize(),
                            label = "PageTransition",
                        ) { page ->
                            pageState.SaveableStateProvider(page) {
                                when (page) {
                                    0 -> SaveScreen(
                                        model = model,
                                        jobs = jobs,
                                        settings = preferences,
                                        folder = { platform ->
                                            destinationPlatform = platform
                                            selectTab(2)
                                        },
                                        library = { selectTab(1) },
                                        openSettings = { selectTab(2) },
                                        showDownload = showDownload,
                                        layout = layout,
                                    )
                                    1 -> LibraryScreen(
                                        model = model,
                                        jobs = jobs,
                                        settings = preferences,
                                        focusedDownloadId = focusedDownloadId,
                                        showDownload = showDownload,
                                        dismissDownload = dismissDownload,
                                        downloadUnavailable = downloadUnavailable,
                                        chooseRetryFolder = ::chooseRetryFolder,
                                        handlesBack = tab == 1 && player == null,
                                        layout = layout,
                                        openCookiesVault = {
                                            focusedDownloadId?.let(dismissDownload)
                                            settingsSubpage = "advanced-cookies"
                                            selectTab(2)
                                        },
                                        openCustomFlags = {
                                            focusedDownloadId?.let(dismissDownload)
                                            settingsSubpage = "advanced-flags"
                                            selectTab(2)
                                        },
                                    )
                                    else -> SettingsScreen(
                                        model = model,
                                        settings = preferences,
                                        folder = ::folder,
                                        destinationPlatform = destinationPlatform,
                                        platformPresented = { destinationPlatform = null },
                                        subpage = settingsSubpage,
                                        setSubpage = { settingsSubpage = it },
                                        notifications = openSystemNotifications,
                                        layout = layout,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (!useRail) {
                FloatingNavEdgeScrim(
                    visible = floatingBarVisible,
                    reduceMotion = effectiveReduceMotion,
                    bottomInset = navBarBottomDp,
                    modifier = Modifier.align(Alignment.BottomCenter),
                )
                SnackbarHost(
                    hostState = snackbar,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Horizontal))
                        .padding(bottom = floatingVisibleInset),
                )
                FloatingGlassNavBar(
                    items = navItems,
                    selectedIndex = tab,
                    onSelect = ::selectTab,
                    hazeState = hazeState,
                    visible = floatingBarVisible,
                    reduceMotion = effectiveReduceMotion,
                    badgeCountFor = { index -> if (index == 1) activeCount else 0 },
                    badgeDotFor = { index -> index == 2 && engineStale },
                    modifier = Modifier.align(Alignment.BottomCenter),
                )
            }
        }
    }
}

/** The player shares only what is on screen, including an older copy explicitly opened by the user. */
fun shareSaved(context: Context, job: DownloadJob) {
    shareOutputs(context, job.outputs().filter { it.uri == job.mediaUri && it.isMedia })
}

internal fun shareOutputs(context: Context, selected: List<MediaOutput>): Boolean =
    try {
        val outputs = selected.distinctBy { it.uri }
        require(outputs.isNotEmpty())
        val uris = ArrayList(outputs.map { it.uri.toUri() })
        val type = outputs.map { it.mimeType }.distinct().singleOrNull()
            ?: when {
                outputs.all { it.mimeType.startsWith("image/") } -> "image/*"
                outputs.all { it.mimeType.startsWith("video/") } -> "video/*"
                outputs.all { it.mimeType.startsWith("audio/") } -> "audio/*"
                else -> "*/*"
            }
        val intent = Intent(if (uris.size == 1) Intent.ACTION_SEND else Intent.ACTION_SEND_MULTIPLE).setType(type)
        if (uris.size == 1) intent.putExtra(Intent.EXTRA_STREAM, uris.first())
        else intent.putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
        intent.clipData = ClipData.newRawUri("Saved media", uris.first()).apply {
            uris.drop(1).forEach { addItem(ClipData.Item(it)) }
        }
        val title = if (uris.size == 1) "Share saved file" else "Share ${uris.size} files"
        context.startActivity(Intent.createChooser(intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), title))
        true
    } catch (_: Exception) {
        Toast.makeText(context, "Saved file unavailable. Check your folder.", Toast.LENGTH_LONG).show()
        false
    }
