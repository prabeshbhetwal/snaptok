package app.snaptok.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.snaptok.core.matchesLibrarySearch
import app.snaptok.core.videoPlatform
import app.snaptok.data.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.withContext

private enum class LibraryQueueView(val title: String, val emptyMessage: String) {
    ACTIVE("Active downloads", "No downloads are active."),
    ATTENTION("Needs attention", "No downloads need attention."),
}

private val stringSetSaver = Saver<Set<String>, ArrayList<String>>(
    save = { ArrayList(it) },
    restore = { it.toSet() },
)

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    model: MainViewModel,
    jobs: List<DownloadJob>,
    settings: DownloadSettings,
    focusedDownloadId: String?,
    showDownload: (String) -> Unit,
    dismissDownload: (String) -> Unit,
    downloadUnavailable: (String) -> Unit,
    chooseRetryFolder: (DownloadJob) -> Unit,
    handlesBack: Boolean,
    layout: WindowLayoutInfo = WindowLayoutInfo(WindowWidthClass.Compact, false, 390.dp, 844.dp),
    openCookiesVault: () -> Unit = {},
    openCustomFlags: () -> Unit = {},
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    var search by rememberSaveable { mutableStateOf("") }
    var filtersVisible by rememberSaveable { mutableStateOf(false) }
    var filter by rememberSaveable { mutableStateOf("All") }
    var mediaTypeFilter by rememberSaveable { mutableStateOf("All") }
    var platformFilter by rememberSaveable { mutableStateOf("All") }
    var collection by rememberSaveable { mutableStateOf("") }
    var sort by rememberSaveable { mutableStateOf("Newest") }
    var queueView by rememberSaveable { mutableStateOf<LibraryQueueView?>(null) }
    var selectionMode by rememberSaveable { mutableStateOf(false) }
    var selectedIds by rememberSaveable(stateSaver = stringSetSaver) { mutableStateOf(emptySet<String>()) }
    var inspectorId by rememberSaveable { mutableStateOf<String?>(null) }
    var metadataTick by remember { mutableIntStateOf(0) }
    val gridState = rememberLazyGridState()
    var collectionsMenu by remember(focusedDownloadId) { mutableStateOf(false) }
    var sortMenu by remember(focusedDownloadId) { mutableStateOf(false) }
    var manageCollections by rememberSaveable(focusedDownloadId) { mutableStateOf(false) }
    var bulkCollectionDialog by rememberSaveable(focusedDownloadId) { mutableStateOf(false) }
    // The view model holds what the prompt covers: exact across rotation, and gone with the process.
    var deletePrompt by rememberSaveable(focusedDownloadId) { mutableStateOf(false) }
    // Job dialogs keep only the job id, so they survive rotation and always show the current row.
    var removeId by rememberSaveable(focusedDownloadId) { mutableStateOf<String?>(null) }
    var organiseId by rememberSaveable(focusedDownloadId) { mutableStateOf<String?>(null) }
    var editId by rememberSaveable(focusedDownloadId) { mutableStateOf<String?>(null) }
    var adjustLimitId by rememberSaveable(focusedDownloadId) { mutableStateOf<String?>(null) }
    var adjustFolderId by rememberSaveable(focusedDownloadId) { mutableStateOf<String?>(null) }
    val exporting by model.exporting.collectAsStateWithLifecycle()
    val exportProgress by model.exportProgress.collectAsStateWithLifecycle()

    val useTwoPane = layout.isExpanded && queueView == null

    fun exitSelection() {
        selectionMode = false
        selectedIds = emptySet()
    }

    val active = jobs.filter(::activeDownload)
    val needsAttention = jobs.filter {
        it.status == JobStatus.FAILED || (it.status == JobStatus.CANCELLED && it.outputs().isNotEmpty())
    }
    val filtered = remember(jobs, collection, search, filter, mediaTypeFilter, platformFilter, sort, metadataTick) {
        jobs.filter { job ->
            (collection.isEmpty() || job.collection == collection) &&
                matchesLibrarySearch("${job.title} ${job.creator} ${job.caption} ${job.collection}", job.url, search) &&
                when (filter) {
                    "Saved" -> job.status == JobStatus.SAVED
                    "Favourites" -> job.favourite
                    else -> true
                } &&
                (mediaTypeFilter == "All" || jobMediaType(job) == mediaTypeFilter) &&
                (platformFilter == "All" || platformDisplayName(videoPlatform(job.url)) == platformFilter)
        }.let { list ->
            when (sort) {
                "Oldest" -> list.sortedBy { it.createdAt }
                "Title" -> list.sortedBy { it.title.lowercase() }
                "Creator" -> list.sortedWith(compareBy<DownloadJob> { it.creator.isBlank() }.thenBy { it.creator.lowercase() }.thenByDescending { it.createdAt })
                "Largest file" -> list.sortedByDescending { it.mediaUri?.let(SavedMediaCache::peek)?.bytes ?: -1L }
                "Longest" -> list.sortedByDescending { it.mediaUri?.let(SavedMediaCache::peek)?.durationMs ?: -1L }
                else -> list
            }
        }
    }

    // Bulk actions only ever reach items that are both selected and shown in the current list.
    val shownJobs = when (queueView) {
        LibraryQueueView.ACTIVE -> active
        LibraryQueueView.ATTENTION -> needsAttention
        null -> filtered
    }
    val selectedJobs = remember(shownJobs, selectedIds) { shownJobs.filter { it.id in selectedIds } }

    LaunchedEffect(shownJobs) {
        if (selectedIds.isNotEmpty()) {
            val pruned = selectedJobs.mapTo(HashSet()) { it.id }
            if (pruned.size != selectedIds.size) selectedIds = pruned
            if (pruned.isEmpty()) bulkCollectionDialog = false
        }
    }
    LaunchedEffect(focusedDownloadId, useTwoPane) {
        if (focusedDownloadId != null && !useTwoPane) exitSelection()
    }

    fun showQueue(view: LibraryQueueView?) {
        exitSelection()
        queueView = view
    }

    fun askToDelete(jobs: List<DownloadJob>, bulk: Boolean) {
        val targets = jobs.filter { it.canDelete() }
        if (targets.isEmpty()) {
            model.notify("Only finished downloads can be deleted.")
            return
        }
        model.deleteRequest = DeleteRequest(targets, bulk)
        deletePrompt = true
    }

    fun closeDeletePrompt() {
        deletePrompt = false
        model.deleteRequest = null
    }

    // Warm cached file sizes & durations on demand when sorting by Largest file or Longest.
    LaunchedEffect(sort, jobs) {
        if (sort == "Largest file" || sort == "Longest") {
            val savedUris = jobs.asSequence()
                .filter { it.status == JobStatus.SAVED && !it.mediaUri.isNullOrBlank() }
                .mapNotNull { it.mediaUri }
                .distinct()
                .toList()
            var loadedAny = false
            for (uri in savedUris) {
                if (SavedMediaCache.peek(uri) == null) {
                    if (SavedMediaCache.getOrLoad(context, uri) != null) loadedAny = true
                }
            }
            if (loadedAny) metadataTick++
        }
    }

    LaunchedEffect(model) {
        model.scrollTopEvents.filter { it == 1 }.collect {
            when {
                selectionMode -> exitSelection()
                queueView != null -> showQueue(null)
                else -> gridState.animateScrollToItem(0)
            }
        }
    }

    BackHandler(enabled = handlesBack && selectionMode) {
        exitSelection()
    }

    fun toggleSelection(id: String) {
        selectedIds = if (id in selectedIds) selectedIds - id else selectedIds + id
        // Queue lists have no Done button, so an empty selection ends there.
        if (queueView != null && selectedIds.isEmpty()) selectionMode = false
    }

    fun enterSelection(id: String) {
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        selectionMode = true
        selectedIds = selectedIds + id
    }

    val collectionCounts = remember(jobs) {
        jobs.asSequence()
            .filter { it.collection.isNotBlank() }
            .groupingBy { it.collection }
            .eachCount()
            .entries
            .sortedBy { it.key.lowercase() }
            .map { it.key to it.value }
    }
    val availablePlatforms = remember(jobs) {
        jobs.asSequence()
            .filterNot { it.requestKey.startsWith("import:") || it.url == "snaptok:import" }
            .map { platformDisplayName(videoPlatform(it.url)) }
            .distinct()
            .sorted()
            .toList()
    }

    @Composable
    fun JobCard(
        job: DownloadJob,
        cardSettings: DownloadSettings,
        modifier: Modifier,
        isDetail: Boolean = false,
        highlighted: Boolean = false,
        onSelectCard: (() -> Unit)? = null,
    ) {
        val isSelected = job.id in selectedIds
        // Grid and list cards offer the same action for a failed or cancelled download.
        val recover: (DownloadRecoveryAction) -> Unit = { action ->
            when (action) {
                DownloadRecoveryAction.WITHOUT_MUSIC -> model.retryWithoutMusic(job.id)
                DownloadRecoveryAction.RETRY -> model.retry(job.id)
                DownloadRecoveryAction.CHOOSE_FOLDER -> adjustFolderId = job.id
                DownloadRecoveryAction.INCREASE_LIMIT -> adjustLimitId = job.id
                DownloadRecoveryAction.UPDATE_ENGINE -> model.updateEngineAndRetry(job.id)
                DownloadRecoveryAction.SIGN_IN_COOKIES -> openCookiesVault()
                DownloadRecoveryAction.EDIT_FLAGS -> openCustomFlags()
                DownloadRecoveryAction.OPEN_ORIGINAL -> openableOriginalUrl(job.url)?.let { url ->
                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri())) }
                }
                DownloadRecoveryAction.DELETE_PARTIAL -> askToDelete(listOf(job), bulk = false)
            }
        }
        if (cardSettings.grid && !isDetail) {
            MediaFirstGridCard(
                job = job,
                settings = cardSettings,
                modifier = modifier,
                selectionMode = selectionMode,
                selected = isSelected,
                highlighted = highlighted,
                onTap = {
                    when {
                        selectionMode -> toggleSelection(job.id)
                        onSelectCard != null -> onSelectCard()
                        job.status == JobStatus.SAVED && job.mediaUri != null -> model.openJob(job.id)
                        else -> showDownload(job.id)
                    }
                },
                onLongPress = { enterSelection(job.id) },
                favourite = { model.favourite(job) },
                organise = { organiseId = job.id },
                remove = { removeId = job.id },
                delete = { askToDelete(listOf(job), bulk = false) },
                edit = { editId = job.id },
                retry = { model.retry(job.id) },
                cancel = { model.cancel(job.id) },
                retryCurrent = { model.retryInCurrentFolder(job) },
                defaultsDiffer = currentDefaultsDiffer(job, model.optionsForUrl(job.url)),
                showDownload = { showDownload(job.id) },
                recover = recover,
            )
        } else {
            LibraryCard(
                job = job,
                settings = cardSettings,
                modifier = modifier,
                selectionMode = selectionMode && !isDetail,
                selected = isSelected,
                highlighted = highlighted,
                onToggleSelect = { toggleSelection(job.id) },
                onLongPress = if (isDetail) null else ({ enterSelection(job.id) }),
                onInspect = onSelectCard,
                play = { model.openJob(job.id) },
                playKept = { kept ->
                    model.closePlayer()
                    model.player.value = kept
                },
                favourite = { model.favourite(job) },
                organise = { organiseId = job.id },
                remove = { removeId = job.id },
                delete = { askToDelete(listOf(job), bulk = false) },
                edit = { editId = job.id },
                retry = { model.retry(job.id) },
                cancel = { model.cancel(job.id) },
                retryCurrent = { model.retryInCurrentFolder(job) },
                defaultsDiffer = currentDefaultsDiffer(job, model.optionsForUrl(job.url)),
                isDetail = isDetail,
                showDownload = { showDownload(job.id) },
                recover = recover,
                copyDiagnostics = {
                    val report = model.buildSafeDiagnostics(job)
                    runCatching {
                        context.getSystemService(ClipboardManager::class.java)
                            ?.setPrimaryClip(ClipData.newPlainText("SnapTok diagnostics", report))
                    }.onSuccess {
                        model.notify("Copied redacted diagnostics. Check it before sharing.")
                    }.onFailure {
                        model.notify("Could not copy diagnostics.")
                    }
                },
            )
        }
    }

    jobs.firstOrNull { it.id == removeId }?.let { job ->
        ConfirmDialog("Remove from history?", "The saved file stays in its folder.", "Remove entry", { removeId = null }) {
            model.removeHistory(job.id)
            removeId = null
        }
    }
    model.deleteRequest?.takeIf { deletePrompt }?.let { request ->
        val current = if (request.bulk) selectedJobs else jobs
        val unchanged = request.targets.all { target -> current.any { it.hasSameFilesAs(target) } }
        LaunchedEffect(request, unchanged) {
            if (!unchanged) {
                closeDeletePrompt()
                model.deleteNotice = "The downloads to delete changed, so nothing was deleted. Check them and try again."
            }
        }
        if (unchanged && request.bulk) {
            val count = request.targets.size
            ConfirmDialog(
                "Delete $count selected ${if (count == 1) "item" else "items"}?",
                "This deletes the files of the selected downloads from their folders, including any kept from an earlier save, and removes their Library entries. A file that another Library entry uses is kept. It cannot be undone here.",
                "Delete $count",
                ::closeDeletePrompt,
            ) {
                closeDeletePrompt()
                exitSelection()
                model.deleteFilesBulk(request.targets)
            }
        } else if (unchanged) {
            val job = request.targets.single()
            val unfinished = job.unfinishedOutputs().size
            val partial = unfinished > 0
            val count = if (partial) unfinished else job.outputs().size
            val unsaved = job.status != JobStatus.SAVED
            val files = if (count == 1) "1 file" else "$count files"
            ConfirmDialog(
                if (partial) "Delete partial files?" else if (unsaved) "Delete existing files?" else if (count > 1) "Delete $count saved files?" else "Delete saved file?",
                if (partial && job.outputs().size > count) "This deletes only $files left by the unfinished download. The entry and its other files are kept. A file that another Library entry uses is also kept. It cannot be undone here."
                else if (partial) "This deletes $files left by the unfinished download, and also removes its Library entry, because no other files are left. A file that another Library entry uses is kept. It cannot be undone here."
                else if (unsaved) "This deletes every file still listed for this post, including any kept from an earlier save, and removes its Library entry. A file that another Library entry uses is kept. It cannot be undone here."
                else if (count > 1) "This deletes all $count saved files belonging to this post from their folders, and removes this Library entry. A file that another Library entry uses is kept. It cannot be undone here."
                else "This deletes the file from its folder and removes this Library entry. If another Library entry uses the file, the file is kept. It cannot be undone here.",
                if (count > 1) "Delete files" else "Delete file",
                ::closeDeletePrompt,
            ) {
                closeDeletePrompt()
                model.deleteFile(job, partialOnly = partial)
            }
        }
    }
    if (bulkCollectionDialog && selectedJobs.isNotEmpty()) {
        CollectionPickerDialog(
            title = "Move ${selectedJobs.size} ${if (selectedJobs.size == 1) "item" else "items"} to collection",
            initialName = "",
            existing = collectionCounts,
            confirmLabel = "Apply collection",
            bulk = true,
            onDismiss = { bulkCollectionDialog = false },
            onSave = { name ->
                val targets = selectedJobs.map { it.id }
                bulkCollectionDialog = false
                exitSelection()
                model.setCollectionBulk(targets, name)
            },
        )
    }
    if (manageCollections) {
        ManageCollectionsSheet(
            collections = collectionCounts,
            reduceMotion = settings.reduceMotion,
            onSelect = { chosen ->
                collection = chosen
                manageCollections = false
            },
            onRename = { oldName, newName ->
                if (collection == oldName) collection = newName.trim().take(60)
                model.renameCollection(oldName, newName)
            },
            onDelete = { name ->
                if (collection == name) collection = ""
                model.deleteCollection(name)
            },
            onDismiss = { manageCollections = false },
        )
    }
    jobs.firstOrNull { it.id == organiseId }?.let { job ->
        CollectionPickerDialog(
            title = "Add to collection",
            initialName = job.collection,
            existing = collectionCounts,
            confirmLabel = "Save collection",
            onDismiss = { organiseId = null },
            onSave = { name ->
                model.collection(job, name)
                organiseId = null
            },
        )
    }
    jobs.firstOrNull { it.id == editId }?.let { job -> ExportDialog(job, { editId = null }) { start, end, audio -> model.exportMedia(job, start, end, audio); editId = null } }
    jobs.firstOrNull { it.id == adjustLimitId }?.let { job ->
        RetrySizeDialog(job, { adjustLimitId = null }) { maxSizeMb ->
            adjustLimitId = null
            model.retryWithSizeLimit(job, maxSizeMb)
        }
    }
    jobs.firstOrNull { it.id == adjustFolderId }?.let { job ->
        AlertDialog(
            onDismissRequest = { adjustFolderId = null },
            title = { Text("Change save location") },
            text = {
                Column {
                    Text("Choose a destination for this download.")
                    if (job.destinationTreeUri != null) {
                        TextButton(onClick = {
                            adjustFolderId = null
                            model.retryWithFolder(job.id, null)
                        }) { Text("Retry in the default location") }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { adjustFolderId = null; chooseRetryFolder(job) }) { Text("Choose folder") } },
            dismissButton = { TextButton(onClick = { adjustFolderId = null }) { Text("Cancel") } },
        )
    }

    // Compact / Medium single-pane Download details route (preserves DownloadNavigationTest flow).
    if (focusedDownloadId != null && !useTwoPane) {
        key(focusedDownloadId) {
            val onDismiss by rememberUpdatedState(dismissDownload)
            val onUnavailable by rememberUpdatedState(downloadUnavailable)
            val job by produceState<DownloadJob?>(null, model, focusedDownloadId) {
                model.observeDownload(focusedDownloadId).collect { current ->
                    if (current != null) value = current
                    else if (value == null) onUnavailable(focusedDownloadId)
                    else onDismiss(focusedDownloadId)
                }
            }
            val bottomPad = if (layout.useRail) SnapTokLayout.BottomClearance else SnapTokLayout.PagePadding
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = SnapTokLayout.PagePadding, end = SnapTokLayout.PagePadding, top = SnapTokLayout.PagePadding, bottom = bottomPad),
                verticalArrangement = Arrangement.spacedBy(SnapTokLayout.SectionGap),
            ) {
                item {
                    TextButton(onClick = { dismissDownload(focusedDownloadId) }) { Text("Back to Library") }
                    Text("Download details", modifier = Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineLarge)
                }
                if (exporting) item {
                    val pct = exportProgress
                    if (pct != null && pct in 1..99) {
                        LinearProgressIndicator(progress = { pct / 100f }, modifier = Modifier.fillMaxWidth().semanticsLabel("Exporting media copy $pct%"))
                    } else {
                        LinearProgressIndicator(Modifier.fillMaxWidth().semanticsLabel("Exporting media copy"))
                    }
                }
                item {
                    val current = job
                    if (current == null) LinearProgressIndicator(Modifier.fillMaxWidth().semanticsLabel("Loading download details"))
                    else JobCard(current, settings.copy(grid = false), Modifier.fillMaxWidth(), isDetail = true)
                }
                job?.takeIf { it.caption.isNotBlank() || it.creator.isNotBlank() }?.let { current ->
                    item("caption-details") { CaptionDetailsCard(current) }
                }
            }
        }
        return
    }

    val selectedQueue = queueView
    if (selectedQueue != null) {
        BackHandler(enabled = handlesBack) { showQueue(null) }
        val queued = shownJobs
        val bottomPad = if (layout.useRail) SnapTokLayout.BottomClearance else SnapTokLayout.PagePadding
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = SnapTokLayout.PagePadding, end = SnapTokLayout.PagePadding, top = SnapTokLayout.PagePadding, bottom = bottomPad),
            verticalArrangement = Arrangement.spacedBy(SnapTokLayout.SectionGap),
        ) {
            item {
                TextButton(onClick = { showQueue(null) }) { Text("Back to Library") }
                Text(selectedQueue.title, modifier = Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineLarge)
            }
            if (queued.isEmpty()) item { Text(selectedQueue.emptyMessage, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            items(queued, key = { it.id }) { job -> JobCard(job, settings.copy(grid = false), Modifier.fillMaxWidth()) }
        }
        return
    }

    val hasActiveFilters = search.isNotBlank() ||
        filter != "All" ||
        mediaTypeFilter != "All" ||
        platformFilter != "All" ||
        collection.isNotEmpty()

    fun clearAllFilters() {
        search = ""
        filter = "All"
        mediaTypeFilter = "All"
        platformFilter = "All"
        collection = ""
    }

    // Handle focusedDownloadId when expanded 2-pane is active.
    if (useTwoPane && focusedDownloadId != null) {
        val onDismiss by rememberUpdatedState(dismissDownload)
        val onUnavailable by rememberUpdatedState(downloadUnavailable)
        LaunchedEffect(focusedDownloadId, model) {
            var seen = false
            model.observeDownload(focusedDownloadId).collect { current ->
                if (current != null) {
                    seen = true
                    inspectorId = current.id
                } else if (!seen) {
                    onUnavailable(focusedDownloadId)
                } else {
                    onDismiss(focusedDownloadId)
                }
            }
        }
    }

    val activeInspectorJob = remember(useTwoPane, focusedDownloadId, inspectorId, jobs, filtered) {
        if (!useTwoPane) null
        else {
            val id = focusedDownloadId ?: inspectorId
            jobs.firstOrNull { it.id == id } ?: filtered.firstOrNull()
        }
    }

    val compactLargeFont = layout.widthClass == WindowWidthClass.Compact && LocalDensity.current.fontScale >= 1.5f
    val gridColumns = if (settings.grid && !compactLargeFont) {
        if (layout.widthClass == WindowWidthClass.Compact) GridCells.Fixed(2)
        else GridCells.Adaptive(SnapTokLayout.GridMinTileWidth)
    } else {
        GridCells.Fixed(1)
    }

    val listBottomPadding = when {
        selectionMode -> 88.dp
        layout.useRail -> SnapTokLayout.BottomClearance
        else -> SnapTokLayout.PagePadding
    }

    @Composable
    fun LibraryMainPane(modifier: Modifier) {
        Box(modifier) {
            LazyVerticalGrid(
                columns = gridColumns,
                modifier = Modifier.fillMaxSize(),
                state = gridState,
                contentPadding = PaddingValues(
                    start = SnapTokLayout.PagePadding,
                    end = SnapTokLayout.PagePadding,
                    top = SnapTokLayout.PagePadding,
                    bottom = listBottomPadding,
                ),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(if (settings.grid) 12.dp else SnapTokLayout.GroupGap),
            ) {
                item(key = "lib-heading", span = { GridItemSpan(maxLineSpan) }) {
                    if (selectionMode) {
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Box(Modifier.weight(1f)) {
                                PageHeading(
                                    title = "${selectedJobs.size} selected",
                                    description = "Tap items to toggle selection",
                                )
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                TextButton(onClick = {
                                    val allFilteredIds = filtered.mapTo(HashSet()) { it.id }
                                    selectedIds = if (selectedIds.containsAll(allFilteredIds) && allFilteredIds.isNotEmpty()) {
                                        emptySet()
                                    } else {
                                        allFilteredIds
                                    }
                                }) {
                                    Text(if (filtered.isNotEmpty() && filtered.all { it.id in selectedIds }) "Clear all" else "Select all")
                                }
                                TextButton(onClick = ::exitSelection) { Text("Done") }
                            }
                        }
                    } else {
                        val savedCount = jobs.count { it.status == JobStatus.SAVED }
                        val favCount = jobs.count { it.favourite }
                        val desc = if (hasActiveFilters) {
                            "${filtered.size} shown · $savedCount saved · $favCount favourites"
                        } else {
                            "$savedCount saved · $favCount favourites"
                        }
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Box(Modifier.weight(1f)) {
                                PageHeading(title = "Library", description = desc)
                            }
                            if (filtered.isNotEmpty()) {
                                IconButton(onClick = { selectionMode = true }) {
                                    Icon(SnapIcons.SelectAll, "Select items", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }

                if (!selectionMode && (active.isNotEmpty() || needsAttention.isNotEmpty())) {
                    item(key = "lib-queue-pills", span = { GridItemSpan(maxLineSpan) }) {
                        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(SnapTokLayout.ItemGap)) {
                            if (active.isNotEmpty()) {
                                OutlinedButton(
                                    onClick = { showQueue(LibraryQueueView.ACTIVE) },
                                    shape = RoundedCornerShape(14.dp),
                                    modifier = Modifier.titaniumPressScale(reduceMotion = settings.reduceMotion),
                                ) {
                                    Text("Active (${active.size})")
                                }
                            }
                            if (needsAttention.isNotEmpty()) {
                                OutlinedButton(
                                    onClick = { showQueue(LibraryQueueView.ATTENTION) },
                                    shape = RoundedCornerShape(14.dp),
                                    modifier = Modifier.titaniumPressScale(reduceMotion = settings.reduceMotion),
                                ) {
                                    Text("Needs attention (${needsAttention.size})")
                                }
                            }
                        }
                    }
                }

                if (!selectionMode) {
                    item(key = "lib-search", span = { GridItemSpan(maxLineSpan) }) {
                        OutlinedTextField(
                            search,
                            { search = it },
                            Modifier.fillMaxWidth(),
                            label = { Text("Search downloads") },
                            leadingIcon = { Icon(SnapIcons.Search, null) },
                            trailingIcon = {
                                if (search.isNotEmpty()) IconButton(onClick = { search = "" }) { Icon(SnapIcons.Close, "Clear search") }
                            },
                            singleLine = true,
                            shape = RoundedCornerShape(18.dp),
                        )
                    }

                    item(key = "lib-controls", span = { GridItemSpan(maxLineSpan) }) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Box {
                                    val collectionLabel = collection.ifBlank { "All collections" }
                                    TextButton(
                                        onClick = { collectionsMenu = true },
                                        modifier = Modifier.semantics {
                                            contentDescription = "Collection filter, $collectionLabel"
                                            stateDescription = if (collectionsMenu) "Expanded" else "Collapsed"
                                        },
                                    ) {
                                        Text(collectionLabel)
                                        Icon(SnapIcons.ArrowDropDown, null)
                                    }
                                    DropdownMenu(collectionsMenu, { collectionsMenu = false }) {
                                        DropdownMenuItem(
                                            text = { Text("All collections (${jobs.size})") },
                                            onClick = { collection = ""; collectionsMenu = false },
                                        )
                                        collectionCounts.forEach { (name, count) ->
                                            DropdownMenuItem(
                                                text = { Text("$name ($count)") },
                                                onClick = { collection = name; collectionsMenu = false },
                                            )
                                        }
                                        if (collectionCounts.isNotEmpty()) {
                                            HorizontalDivider()
                                            DropdownMenuItem(
                                                text = { Text("Manage collections…") },
                                                onClick = { collectionsMenu = false; manageCollections = true },
                                            )
                                        }
                                    }
                                }
                                Box {
                                    TextButton(
                                        onClick = { sortMenu = true },
                                        modifier = Modifier.semantics {
                                            contentDescription = "Sort by, $sort"
                                            stateDescription = if (sortMenu) "Expanded" else "Collapsed"
                                        },
                                    ) {
                                        Text(sort)
                                        Icon(SnapIcons.ArrowDropDown, null)
                                    }
                                    DropdownMenu(sortMenu, { sortMenu = false }) {
                                        listOf("Newest", "Oldest", "Title", "Creator", "Largest file", "Longest").forEach { value ->
                                            DropdownMenuItem(text = { Text(value) }, onClick = { sort = value; sortMenu = false })
                                        }
                                    }
                                }
                                IconButton(
                                    onClick = { filtersVisible = !filtersVisible },
                                    modifier = Modifier.semantics { stateDescription = if (filtersVisible) "Expanded" else "Collapsed" },
                                ) {
                                    Icon(
                                        SnapIcons.Tune,
                                        if (filtersVisible) "Hide library filters" else "Show library filters",
                                        tint = if (filter != "All" || mediaTypeFilter != "All" || platformFilter != "All") {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                    )
                                }
                                IconButton(onClick = { model.changeSettings { it.copy(grid = !it.grid) } }) {
                                    TitaniumBlurIconSwap(
                                        showAlternate = settings.grid,
                                        reduceMotion = settings.reduceMotion,
                                        primary = { Icon(SnapIcons.GridView, "Use grid view") },
                                        alternate = { Icon(SnapIcons.ViewList, "Use list view") },
                                    )
                                }
                            }
                            if (filtersVisible) {
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(SnapTokLayout.ItemGap)) {
                                    listOf("All", "Saved", "Favourites").forEach { value ->
                                        FilterChip(selected = filter == value, onClick = { filter = value }, label = { Text(value) })
                                    }
                                }
                            }
                            if (jobs.isNotEmpty()) {
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(SnapTokLayout.ItemGap)) {
                                    items(listOf("Video", "Photos", "Audio")) { type ->
                                        val selected = mediaTypeFilter == type
                                        FilterChip(
                                            selected = selected,
                                            onClick = { mediaTypeFilter = if (selected) "All" else type },
                                            label = { Text(type) },
                                        )
                                    }
                                    items(availablePlatforms) { platform ->
                                        val selected = platformFilter == platform
                                        FilterChip(
                                            selected = selected,
                                            onClick = { platformFilter = if (selected) "All" else platform },
                                            label = { Text(platform) },
                                        )
                                    }
                                    if (hasActiveFilters) {
                                        item("clear-filters-chip") {
                                            AssistChip(
                                                onClick = ::clearAllFilters,
                                                label = { Text("Clear filters") },
                                                leadingIcon = { Icon(SnapIcons.Close, null, Modifier.size(16.dp)) },
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                if (exporting) {
                    item(key = "lib-exporting", span = { GridItemSpan(maxLineSpan) }) {
                        val semantics = LocalSnapTokSemanticColors.current
                        val pct = exportProgress
                        Surface(
                            modifier = Modifier.fillMaxWidth().border(SnapTokLayout.CardBorder, semantics.hairline, RoundedCornerShape(18.dp)),
                            shape = RoundedCornerShape(18.dp),
                            color = MaterialTheme.colorScheme.surfaceContainer,
                        ) {
                            Column(Modifier.padding(16.dp)) {
                                if (pct != null && pct in 1..99) {
                                    LinearProgressIndicator(progress = { pct / 100f }, modifier = Modifier.fillMaxWidth().semanticsLabel("Exporting media copy $pct%"))
                                } else {
                                    LinearProgressIndicator(Modifier.fillMaxWidth().semanticsLabel("Exporting media copy"))
                                }
                                Text(
                                    if (pct != null && pct in 1..99) "Exporting a new file · $pct%. Keep SnapTok open."
                                    else "Exporting a new file. Keep SnapTok open.",
                                    Modifier.padding(top = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                    }
                }

                if (filtered.isEmpty()) {
                    item(key = "lib-empty", span = { GridItemSpan(maxLineSpan) }) {
                        Column(
                            Modifier.fillMaxWidth().padding(vertical = 44.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(SnapIcons.VideoLibrary, null, Modifier.size(44.dp), tint = MaterialTheme.colorScheme.outline)
                            Text(
                                if (jobs.isEmpty()) "Nothing here yet" else "No matching downloads",
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Text(
                                when {
                                    jobs.isEmpty() -> "Save your first video, photo carousel, or audio clip from the Save tab."
                                    collection.isNotEmpty() -> "No items in \"$collection\" match your current filters."
                                    else -> "Try adjusting your search query or active filters."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (jobs.isNotEmpty() && hasActiveFilters) {
                                FilledTonalButton(
                                    onClick = ::clearAllFilters,
                                    shape = RoundedCornerShape(14.dp),
                                    modifier = Modifier.titaniumPressScale(reduceMotion = settings.reduceMotion),
                                ) {
                                    Text("Clear filters")
                                }
                            }
                        }
                    }
                }

                itemsIndexed(filtered, key = { _, job -> job.id }) { index, job ->
                    JobCard(
                        job = job,
                        cardSettings = settings,
                        modifier = Modifier
                            .fillMaxWidth()
                            .titaniumStaggerEnter(index, settings.reduceMotion),
                        highlighted = useTwoPane && activeInspectorJob?.id == job.id,
                        onSelectCard = if (useTwoPane) ({
                            inspectorId = job.id
                            if (focusedDownloadId != null && focusedDownloadId != job.id) dismissDownload(focusedDownloadId)
                        }) else null,
                    )
                }
            }

            if (selectionMode) {
                val allFavourited = selectedJobs.isNotEmpty() && selectedJobs.all { it.favourite }
                val shareable = selectedJobs.filter { it.status == JobStatus.SAVED && it.outputs().isNotEmpty() }
                BulkSelectionBar(
                    count = selectedJobs.size,
                    allFavourited = allFavourited,
                    canShare = shareable.isNotEmpty(),
                    canDelete = selectedJobs.any { it.canDelete() },
                    reduceMotion = settings.reduceMotion,
                    onCollection = { bulkCollectionDialog = true },
                    onShare = {
                        shareSavedMultiple(context, shareable)
                        exitSelection()
                    },
                    onFavourite = {
                        model.setFavouriteBulk(selectedJobs.map { it.id }, !allFavourited)
                        exitSelection()
                    },
                    onDelete = { askToDelete(selectedJobs, bulk = true) },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(horizontal = SnapTokLayout.PagePadding, vertical = 14.dp),
                )
            }
        }
    }

    if (useTwoPane) {
        val semantics = LocalSnapTokSemanticColors.current
        Row(Modifier.fillMaxSize()) {
            LibraryMainPane(Modifier.weight(1f).fillMaxHeight())
            VerticalDivider(thickness = SnapTokLayout.CardBorder, color = semantics.hairline)
            LibraryInspectorPane(
                job = activeInspectorJob,
                exporting = exporting,
                exportProgress = exportProgress,
                renderDetailCard = { job -> JobCard(job, settings.copy(grid = false), Modifier.fillMaxWidth(), isDetail = true) },
                modifier = Modifier.width(SnapTokLayout.InspectorWidth).fillMaxHeight(),
            )
        }
    } else {
        LibraryMainPane(Modifier.fillMaxSize())
    }
}

@Composable
private fun LibraryInspectorPane(
    job: DownloadJob?,
    exporting: Boolean,
    exportProgress: Int?,
    renderDetailCard: @Composable (DownloadJob) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        modifier = modifier.background(MaterialTheme.colorScheme.surfaceContainerLow),
        contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = SnapTokLayout.PagePadding, bottom = SnapTokLayout.BottomClearance),
        verticalArrangement = Arrangement.spacedBy(SnapTokLayout.GroupGap),
    ) {
        item("inspector-head") {
            Text(
                if (job != null) "Download details" else "Inspector",
                modifier = Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleLarge,
            )
        }
        if (exporting) {
            item("inspector-export") {
                if (exportProgress != null && exportProgress in 1..99) {
                    LinearProgressIndicator(progress = { exportProgress / 100f }, modifier = Modifier.fillMaxWidth().semanticsLabel("Exporting media copy $exportProgress%"))
                } else {
                    LinearProgressIndicator(Modifier.fillMaxWidth().semanticsLabel("Exporting media copy"))
                }
            }
        }
        if (job == null) {
            item("inspector-empty") {
                Column(
                    Modifier.fillMaxWidth().padding(vertical = 48.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(SnapIcons.VideoLibrary, null, Modifier.size(36.dp), tint = MaterialTheme.colorScheme.outline)
                    Text("Select an item to inspect", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        } else {
            item("inspector-card-${job.id}") { renderDetailCard(job) }
            if (job.caption.isNotBlank() || job.creator.isNotBlank()) {
                item("inspector-caption-${job.id}") { CaptionDetailsCard(job) }
            }
        }
    }
}

@Composable
private fun CaptionDetailsCard(current: DownloadJob) {
    val semantics = LocalSnapTokSemanticColors.current
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .border(SnapTokLayout.CardBorder, semantics.hairline, RoundedCornerShape(20.dp)),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Caption & creator", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
            if (current.creator.isNotBlank()) {
                Text(current.creator, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(
                current.caption.ifBlank { "No caption was provided by the source." },
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

@Composable
private fun BulkSelectionBar(
    count: Int,
    allFavourited: Boolean,
    canShare: Boolean,
    canDelete: Boolean,
    reduceMotion: Boolean,
    onCollection: () -> Unit,
    onShare: () -> Unit,
    onFavourite: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val semantics = LocalSnapTokSemanticColors.current
    val enabled = count > 0
    Surface(
        modifier = modifier
            .widthIn(max = 520.dp)
            .fillMaxWidth()
            .border(SnapTokLayout.CardBorder, semantics.hairline, RoundedCornerShape(20.dp)),
        shape = RoundedCornerShape(20.dp),
        color = semantics.capsule,
        shadowElevation = 6.dp,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text("$count selected", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(start = 6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onCollection, enabled = enabled, modifier = Modifier.titaniumPressScale(enabled = enabled, reduceMotion = reduceMotion)) {
                    Icon(SnapIcons.Collections, "Move selected to collection")
                }
                IconButton(onClick = onFavourite, enabled = enabled, modifier = Modifier.titaniumPressScale(enabled = enabled, reduceMotion = reduceMotion)) {
                    Icon(
                        if (allFavourited) SnapIcons.Favorite else SnapIcons.FavoriteBorder,
                        if (allFavourited) "Remove selected from favourites" else "Favourite selected",
                        tint = if (allFavourited) MaterialTheme.colorScheme.primary else LocalContentColor.current,
                    )
                }
                IconButton(onClick = onShare, enabled = canShare, modifier = Modifier.titaniumPressScale(enabled = canShare, reduceMotion = reduceMotion)) {
                    Icon(SnapIcons.Share, "Share selected")
                }
                IconButton(onClick = onDelete, enabled = canDelete, modifier = Modifier.titaniumPressScale(enabled = canDelete, reduceMotion = reduceMotion)) {
                    Icon(SnapIcons.Delete, "Delete selected", tint = if (canDelete) MaterialTheme.colorScheme.error else LocalContentColor.current)
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MediaFirstGridCard(
    job: DownloadJob,
    settings: DownloadSettings,
    modifier: Modifier,
    selectionMode: Boolean,
    selected: Boolean,
    highlighted: Boolean,
    onTap: () -> Unit,
    onLongPress: () -> Unit,
    favourite: () -> Unit,
    organise: () -> Unit,
    remove: () -> Unit,
    delete: () -> Unit,
    edit: () -> Unit,
    retry: () -> Unit,
    cancel: () -> Unit,
    retryCurrent: () -> Unit,
    defaultsDiffer: Boolean,
    showDownload: () -> Unit,
    recover: (DownloadRecoveryAction) -> Unit,
) {
    val context = LocalContext.current
    val semantics = LocalSnapTokSemanticColors.current
    val outputs = remember(job.outputsJson, job.mediaUri) { job.outputs() }
    val album = remember(outputs) { AlbumMedia(outputs) }
    val saved = job.status == JobStatus.SAVED
    val ended = job.status == JobStatus.FAILED || job.status == JobStatus.CANCELLED
    val active = activeDownload(job)
    val partial = ended && outputs.isNotEmpty()
    val imported = job.requestKey.startsWith("import:") || job.url == "snaptok:import"
    val canRetry = canRetryDownload(job)
    val recovery = downloadRecovery(job, outputs.isNotEmpty())
    val openOriginal: (() -> Unit)? = openableOriginalUrl(job.url)?.takeUnless { imported }?.let { url ->
        { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri())) }; Unit }
    }
    val recoveryAction = recovery.action?.takeIf { it != DownloadRecoveryAction.OPEN_ORIGINAL || openOriginal != null }
    val mediaState = rememberSavedMedia(if (saved) job.mediaUri else null)
    val media = mediaState.second
    var menu by remember { mutableStateOf(false) }

    val borderWidth = if (selected || highlighted) 2.dp else SnapTokLayout.CardBorder
    val borderColor = if (selected || highlighted) MaterialTheme.colorScheme.primary else semantics.hairline

    Surface(
        modifier = modifier
            .clip(RoundedCornerShape(20.dp))
            .border(borderWidth, borderColor, RoundedCornerShape(20.dp))
            .combinedClickable(
                onClick = onTap,
                onLongClick = onLongPress,
                onClickLabel = when {
                    selectionMode -> if (selected) "Deselect ${job.title}" else "Select ${job.title}"
                    saved && job.mediaUri != null -> "${if (album.isAlbum) album.openLabel else "Play"} ${job.title}"
                    else -> "View ${job.title}"
                },
            ),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column {
            // Full-bleed 4:5 media thumbnail with scrim overlays
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(0.84f)
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                contentAlignment = Alignment.Center,
            ) {
                val thumb = media?.thumbnail
                if (thumb != null) {
                    Image(thumb.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                } else {
                    Icon(
                        when {
                            album.isAlbum -> SnapIcons.PhotoLibrary
                            job.audioOnly -> SnapIcons.MusicNote
                            else -> SnapIcons.VideoFile
                        },
                        null,
                        Modifier.size(36.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                // Top & bottom scrim gradients guarantee >= 7:1 contrast for badges over any image
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(44.dp)
                        .align(Alignment.TopCenter)
                        .background(Brush.verticalGradient(listOf(Color(0x99060608), Color.Transparent))),
                )
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .align(Alignment.BottomCenter)
                        .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xBA060608)))),
                )

                // Top-left platform badge
                Surface(
                    modifier = Modifier.align(Alignment.TopStart).padding(8.dp),
                    shape = RoundedCornerShape(999.dp),
                    color = Color(0xB8060608),
                ) {
                    Text(
                        if (imported) "Imported" else platformDisplayName(videoPlatform(job.url)),
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFFF5F5F7),
                        maxLines = 1,
                    )
                }

                // Top-right selection checkbox or favourite icon
                if (selectionMode) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(8.dp)
                            .size(26.dp)
                            .clip(CircleShape)
                            .background(if (selected) Color.White else Color(0x73060608)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            if (selected) SnapIcons.Check else SnapIcons.RadioUnchecked,
                            if (selected) "Selected" else "Not selected",
                            Modifier.size(16.dp),
                            tint = if (selected) Color(0xFF060608) else Color.White,
                        )
                    }
                } else if (saved) {
                    IconButton(
                        onClick = favourite,
                        modifier = Modifier.align(Alignment.TopEnd).size(SnapTokLayout.TouchTarget),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(30.dp)
                                .clip(CircleShape)
                                .background(Color(0x8A060608)),
                            contentAlignment = Alignment.Center,
                        ) {
                            TitaniumBlurIconSwap(
                                showAlternate = job.favourite,
                                reduceMotion = settings.reduceMotion,
                                primary = {
                                    Icon(
                                        SnapIcons.FavoriteBorder,
                                        "Favourite · ${job.title}",
                                        Modifier.size(16.dp),
                                        tint = Color.White,
                                    )
                                },
                                alternate = {
                                    Icon(
                                        SnapIcons.Favorite,
                                        "Remove favourite · ${job.title}",
                                        Modifier.size(16.dp),
                                        tint = Color.White,
                                    )
                                },
                            )
                        }
                    }
                }

                // Bottom-right duration / photo-count / audio / active status pill
                val overlayBadge = when {
                    !saved -> capsuleSubtitle(job)
                    album.isAlbum -> album.countLabel
                    media?.photo == true -> "Photo"
                    job.audioOnly -> {
                        val secs = (media?.durationMs ?: 0L) / 1000L
                        if (secs > 0L) "Audio · ${formatDurationClock(secs)}" else "Audio"
                    }
                    media != null && media.durationMs > 0L -> formatDurationClock(media.durationMs / 1000L)
                    else -> null
                }
                if (overlayBadge != null) {
                    Surface(
                        modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp),
                        shape = RoundedCornerShape(8.dp),
                        color = when {
                            job.status == JobStatus.FAILED -> Color(0xE0B91C1C)
                            !saved -> Color(0xD9111115)
                            else -> Color(0xCC060608)
                        },
                    ) {
                        Text(
                            overlayBadge,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White,
                            maxLines = 1,
                        )
                    }
                }

                // Slim progress strip at bottom of thumbnail while active
                if (active && job.status == JobStatus.DOWNLOADING && job.progress in 1..99) {
                    LinearProgressIndicator(
                        progress = { job.progress / 100f },
                        modifier = Modifier.fillMaxWidth().height(3.dp).align(Alignment.BottomCenter),
                        color = Color.White,
                        trackColor = Color(0x44FFFFFF),
                    )
                }
            }

            // Compact 2-line metadata footer + overflow actions
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 10.dp, end = 2.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        job.title,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val metaParts = buildList {
                        if (job.creator.isNotBlank()) add(job.creator)
                        if (job.collection.isNotBlank()) add(job.collection)
                        else media?.bytes?.let { add(Formatter.formatFileSize(context, it)) }
                    }
                    Text(
                        metaParts.joinToString(" · ").ifBlank { if (saved && job.mediaUri != null) "Tap to open" else downloadStage(job) },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (job.status == JobStatus.FAILED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (!selectionMode) {
                    Box {
                        val actionLabel = if (album.isAlbum) album.actionsLabel else if (saved) "Video actions" else "Download actions"
                        IconButton(onClick = { menu = true }, modifier = Modifier.size(SnapTokLayout.TouchTarget)) {
                            Icon(SnapIcons.MoreVert, "$actionLabel · ${job.title}", Modifier.size(18.dp))
                        }
                        JobOverflowMenu(
                            expanded = menu,
                            onDismiss = { menu = false },
                            job = job,
                            album = album.isAlbum,
                            saved = saved,
                            active = active,
                            ended = ended,
                            partial = partial,
                            canRetry = canRetry,
                            defaultsDiffer = defaultsDiffer,
                            isDetail = false,
                            showRecoveryButton = recoveryAction != null,
                            recoveryAction = recoveryAction,
                            openOriginal = openOriginal,
                            showDownload = showDownload,
                            organise = organise,
                            retry = retry,
                            retryCurrent = retryCurrent,
                            cancel = cancel,
                            share = { shareSaved(context, job) },
                            edit = edit,
                            delete = delete,
                            remove = remove,
                            outputsNotEmpty = outputs.isNotEmpty(),
                        )
                    }
                }
            }
            if (recoveryAction != null && !selectionMode) {
                val buttonModifier = Modifier.fillMaxWidth().padding(start = 10.dp, end = 10.dp, bottom = 8.dp)
                val padding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                if (recoveryAction == DownloadRecoveryAction.DELETE_PARTIAL) {
                    OutlinedButton({ recover(recoveryAction) }, buttonModifier, shape = RoundedCornerShape(14.dp), contentPadding = padding) { Text(recoveryAction.label) }
                } else {
                    FilledTonalButton({ recover(recoveryAction) }, buttonModifier, shape = RoundedCornerShape(14.dp), contentPadding = padding) { Text(recoveryAction.label) }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
private fun LibraryCard(
    job: DownloadJob,
    settings: DownloadSettings,
    modifier: Modifier,
    selectionMode: Boolean,
    selected: Boolean,
    highlighted: Boolean,
    onToggleSelect: () -> Unit,
    onLongPress: (() -> Unit)?,
    onInspect: (() -> Unit)?,
    play: () -> Unit,
    playKept: (DownloadJob) -> Unit,
    favourite: () -> Unit,
    organise: () -> Unit,
    remove: () -> Unit,
    delete: () -> Unit,
    edit: () -> Unit,
    retry: () -> Unit,
    cancel: () -> Unit,
    retryCurrent: () -> Unit,
    defaultsDiffer: Boolean,
    isDetail: Boolean,
    showDownload: () -> Unit,
    recover: (DownloadRecoveryAction) -> Unit,
    copyDiagnostics: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val semantics = LocalSnapTokSemanticColors.current
    val outputs = job.outputs()
    val album = AlbumMedia(outputs)
    val saved = job.status == JobStatus.SAVED
    val ended = job.status == JobStatus.FAILED || job.status == JobStatus.CANCELLED
    val active = activeDownload(job)
    val partial = ended && outputs.isNotEmpty()
    val imported = job.requestKey.startsWith("import:") || job.url == "snaptok:import"
    val canRetry = canRetryDownload(job)
    val recovery = downloadRecovery(job, outputs.isNotEmpty())
    val openOriginal: (() -> Unit)? = openableOriginalUrl(job.url)?.takeUnless { imported }?.let { url ->
        { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri())) }; Unit }
    }
    val recoveryAction = recovery.action?.takeIf { it != DownloadRecoveryAction.OPEN_ORIGINAL || openOriginal != null }
    val showRecoveryButton = recoveryAction != null && !settings.grid
    val keptFiles = rememberKeptFiles(job)
    val open: (() -> Unit)? = when {
        saved && job.mediaUri != null -> play
        keptFiles != null -> ({ playKept(keptFiles) })
        else -> null
    }
    val opened = if (saved) album else AlbumMedia(keptFiles?.outputs().orEmpty())
    var menu by remember { mutableStateOf(false) }

    val borderWidth = if (selected || highlighted) 2.dp else SnapTokLayout.CardBorder
    val borderColor = if (selected || highlighted) MaterialTheme.colorScheme.primary else semantics.hairline

    val interactiveModifier = if (!isDetail) {
        modifier
            .clip(RoundedCornerShape(20.dp))
            .combinedClickable(
                onClick = {
                    when {
                        selectionMode -> onToggleSelect()
                        onInspect != null -> onInspect()
                        saved && job.mediaUri != null -> play()
                        else -> showDownload()
                    }
                },
                onLongClick = onLongPress,
            )
    } else modifier

    Surface(
        modifier = interactiveModifier
            .then(if (settings.reduceMotion) Modifier else Modifier.animateContentSize())
            .border(borderWidth, borderColor, RoundedCornerShape(20.dp)),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(
            Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(SnapTokLayout.ItemGap),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (selectionMode) {
                    Icon(
                        if (selected) SnapIcons.CheckCircle else SnapIcons.RadioUnchecked,
                        if (selected) "Selected" else "Not selected",
                        Modifier.padding(end = 8.dp).size(20.dp),
                        tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    if (imported) "Imported media" else platformDisplayName(videoPlatform(job.url)),
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (saved && !selectionMode) {
                    IconButton(onClick = favourite, modifier = Modifier.size(SnapTokLayout.TouchTarget)) {
                        TitaniumBlurIconSwap(
                            showAlternate = job.favourite,
                            reduceMotion = settings.reduceMotion,
                            primary = {
                                Icon(
                                    SnapIcons.FavoriteBorder,
                                    "Favourite · ${job.title}",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            },
                            alternate = {
                                Icon(
                                    SnapIcons.Favorite,
                                    "Remove favourite · ${job.title}",
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                            },
                        )
                    }
                }
            }
            if (saved) job.mediaUri?.let { uri -> SavedVideoDetails(uri, album.countLabel.takeIf { album.isAlbum && album.hasVideos }) }
            Text(
                job.title,
                modifier = if (isDetail) Modifier.semantics { heading() } else Modifier,
                style = MaterialTheme.typography.titleMedium,
                maxLines = if (isDetail) Int.MAX_VALUE else 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (job.creator.isNotBlank()) {
                Text(
                    job.creator,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (job.collection.isNotBlank()) {
                Text(job.collection, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            }
            DownloadStatus(job, recovery, isDetail, settings.reduceMotion)
            if (!selectionMode) {
                Row(verticalAlignment = Alignment.Top) {
                    FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(SnapTokLayout.ItemGap)) {
                        if (open != null) {
                            FilledTonalButton(
                                onClick = open,
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier
                                    .titaniumPressScale(reduceMotion = settings.reduceMotion)
                                    .semanticsLabel("${if (opened.isAlbum) opened.openLabel else "Play"} ${job.title}"),
                            ) {
                                Icon(if (opened.isAlbum) SnapIcons.FolderOpen else SnapIcons.PlayArrow, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(if (opened.isAlbum) "Open" else "Play", Modifier.clearAndSetSemantics {})
                            }
                        }
                        if (saved && isDetail && outputs.isNotEmpty()) {
                            OutlinedButton(
                                onClick = { shareSaved(context, job) },
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.titaniumPressScale(reduceMotion = settings.reduceMotion),
                            ) { Text("Share") }
                        }
                        recoveryAction?.let { action ->
                            val onClick = { recover(action) }
                            if (action == DownloadRecoveryAction.DELETE_PARTIAL) OutlinedButton(onClick = onClick, shape = RoundedCornerShape(14.dp)) { Text(action.label) }
                            else FilledTonalButton(
                                onClick = onClick,
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.titaniumPressScale(reduceMotion = settings.reduceMotion),
                            ) { Text(action.label) }
                        }
                        if (!saved && !isDetail && !showRecoveryButton) {
                            TextButton(onClick = showDownload) { Text("View download") }
                        }
                        if (isDetail && copyDiagnostics != null && (job.status == JobStatus.FAILED || job.status == JobStatus.RETRYING)) {
                            OutlinedButton(
                                onClick = copyDiagnostics,
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.titaniumPressScale(reduceMotion = settings.reduceMotion),
                            ) { Text("Copy redacted diagnostics") }
                        }
                        if (active && isDetail && job.status != JobStatus.SAVING) {
                            TextButton(onClick = cancel) { Text("Cancel download") }
                        }
                    }
                    Box {
                        val actionLabel = if (album.isAlbum) album.actionsLabel else if (saved) "Video actions" else "Download actions"
                        IconButton(onClick = { menu = true }) { Icon(SnapIcons.MoreVert, "$actionLabel · ${job.title}") }
                        JobOverflowMenu(
                            expanded = menu,
                            onDismiss = { menu = false },
                            job = job,
                            album = album.isAlbum,
                            saved = saved,
                            active = active,
                            ended = ended,
                            partial = partial,
                            canRetry = canRetry,
                            defaultsDiffer = defaultsDiffer,
                            isDetail = isDetail,
                            showRecoveryButton = showRecoveryButton,
                            recoveryAction = recoveryAction,
                            openOriginal = openOriginal,
                            showDownload = showDownload,
                            organise = organise,
                            retry = retry,
                            retryCurrent = retryCurrent,
                            cancel = cancel,
                            share = { shareSaved(context, job) },
                            edit = edit,
                            delete = delete,
                            remove = remove,
                            outputsNotEmpty = outputs.isNotEmpty(),
                            copyDiagnostics = copyDiagnostics,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun JobOverflowMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    job: DownloadJob,
    album: Boolean,
    saved: Boolean,
    active: Boolean,
    ended: Boolean,
    partial: Boolean,
    canRetry: Boolean,
    defaultsDiffer: Boolean,
    isDetail: Boolean,
    showRecoveryButton: Boolean,
    recoveryAction: DownloadRecoveryAction?,
    openOriginal: (() -> Unit)?,
    showDownload: () -> Unit,
    organise: () -> Unit,
    retry: () -> Unit,
    retryCurrent: () -> Unit,
    cancel: () -> Unit,
    share: () -> Unit,
    edit: () -> Unit,
    delete: () -> Unit,
    remove: () -> Unit,
    outputsNotEmpty: Boolean,
    copyDiagnostics: (() -> Unit)? = null,
) {
    DropdownMenu(expanded, onDismiss) {
        fun close(action: () -> Unit) {
            onDismiss()
            action()
        }
        if (!isDetail && (saved || showRecoveryButton)) {
            DropdownMenuItem(text = { Text("Download details") }, onClick = { close(showDownload) })
        }
        if (openOriginal != null && (!showRecoveryButton || recoveryAction != DownloadRecoveryAction.OPEN_ORIGINAL)) {
            DropdownMenuItem(text = { Text("Open original post") }, onClick = { close(openOriginal) })
        }
        DropdownMenuItem(text = { Text("Collection…") }, onClick = { close(organise) })
        if (canRetry && (!showRecoveryButton || recoveryAction != DownloadRecoveryAction.RETRY)) {
            DropdownMenuItem(text = { Text("Retry") }, onClick = { close(retry) })
        }
        if (canRetry && defaultsDiffer) {
            DropdownMenuItem(text = { Text("Retry with current defaults") }, onClick = { close(retryCurrent) })
        }
        if (active && !isDetail && job.status != JobStatus.SAVING) {
            DropdownMenuItem(text = { Text("Cancel download") }, onClick = { close(cancel) })
        }
        if (saved) {
            if (!isDetail && outputsNotEmpty) {
                DropdownMenuItem(text = { Text("Share saved file") }, onClick = { close(share) })
            }
            if (!album && job.mediaUri != null) {
                DropdownMenuItem(text = { Text("Trim / export audio") }, onClick = { close(edit) })
            }
            DropdownMenuItem(text = { Text("Delete file…") }, onClick = { close(delete) })
        }
        if (partial && (!showRecoveryButton || recoveryAction != DownloadRecoveryAction.DELETE_PARTIAL)) {
            DropdownMenuItem(
                text = { Text(if (job.unfinishedOutputs().isNotEmpty()) "Delete partial files…" else "Delete existing files…") },
                onClick = { close(delete) },
            )
        }
        if (copyDiagnostics != null && (job.status == JobStatus.FAILED || job.status == JobStatus.RETRYING)) {
            DropdownMenuItem(text = { Text("Copy redacted diagnostics") }, onClick = { close(copyDiagnostics) })
        }
        if ((saved || ended) && !partial) {
            DropdownMenuItem(text = { Text("Remove history…") }, onClick = { close(remove) })
        }
    }
}

/** The files an unfinished re-save left readable, ready for the player; null while checking or when none remain. */
@Composable
private fun rememberKeptFiles(job: DownloadJob): DownloadJob? {
    val context = LocalContext.current
    val ended = job.status == JobStatus.FAILED || job.status == JobStatus.CANCELLED
    val uris = remember(ended, job.outputsJson, job.mediaUri) { if (ended) job.outputs().map { it.uri } else emptyList() }
    val readable by produceState(emptySet<String>(), uris) {
        value = if (uris.isEmpty()) emptySet() else withContext(Dispatchers.IO) {
            uris.filterTo(HashSet()) { uri ->
                runCatching { context.contentResolver.openFileDescriptor(uri.toUri(), "r")?.use { true } }.getOrNull() ?: false
            }
        }
    }
    return keptFiles(job) { it in readable }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CollectionPickerDialog(
    title: String,
    initialName: String,
    existing: List<Pair<String, Int>>,
    confirmLabel: String,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
    bulk: Boolean = false,
) {
    var name by rememberSaveable(initialName) { mutableStateOf(initialName) }
    var removeFromCollection by rememberSaveable { mutableStateOf(false) }
    val choice = if (bulk) bulkCollectionChoice(name, removeFromCollection) else name
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    name,
                    { name = it.take(60); removeFromCollection = false },
                    modifier = Modifier.fillMaxWidth().semanticsLabel("Collection name"),
                    label = { Text("Collection name") },
                    singleLine = true,
                )
                Text(
                    if (bulk) "Nothing changes until you choose a collection." else "Leave blank to remove from a collection.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (bulk) {
                    FilterChip(
                        selected = removeFromCollection,
                        onClick = {
                            removeFromCollection = !removeFromCollection
                            if (removeFromCollection) name = ""
                        },
                        label = { Text("Remove from collection") },
                    )
                }
                if (existing.isNotEmpty()) {
                    FlowRow(
                        modifier = Modifier.heightIn(max = 160.dp).verticalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        existing.forEach { (item, count) ->
                            FilterChip(
                                selected = name.trim().equals(item, ignoreCase = true),
                                onClick = { name = item; removeFromCollection = false },
                                label = { Text("$item ($count)") },
                            )
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(enabled = choice != null, onClick = { choice?.let(onSave) }) { Text(confirmLabel) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ManageCollectionsSheet(
    collections: List<Pair<String, Int>>,
    reduceMotion: Boolean,
    onSelect: (String) -> Unit,
    onRename: (String, String) -> Unit,
    onDelete: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var renaming by rememberSaveable { mutableStateOf<String?>(null) }
    var deleting by rememberSaveable { mutableStateOf<String?>(null) }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    renaming?.let { oldName ->
        var draft by rememberSaveable(oldName) { mutableStateOf(oldName) }
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text("Rename collection") },
            text = {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it.take(60) },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("New name") },
                    singleLine = true,
                )
            },
            confirmButton = {
                TextButton(
                    enabled = draft.trim().isNotBlank() && draft.trim() != oldName,
                    onClick = { onRename(oldName, draft); renaming = null },
                ) { Text("Rename") }
            },
            dismissButton = { TextButton(onClick = { renaming = null }) { Text("Cancel") } },
        )
    }

    deleting?.let { target ->
        ConfirmDialog(
            title = "Remove collection \"$target\"?",
            body = "Items stay in your Library and saved files are untouched.",
            action = "Remove collection",
            dismiss = { deleting = null },
        ) {
            onDelete(target)
            deleting = null
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        contentWindowInsets = { WindowInsets.navigationBars },
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 24.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Manage collections", Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineLarge)
            if (collections.isEmpty()) {
                Text(
                    "No collections yet. Add any download to a collection from its menu or using bulk select.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                collections.forEachIndexed { index, (name, count) ->
                    if (index > 0) TitaniumHairline()
                    Row(
                        modifier = Modifier.fillMaxWidth().heightIn(min = SnapTokLayout.TouchTarget),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .clickable(role = Role.Button) { onSelect(name) }
                                .padding(vertical = 6.dp),
                        ) {
                            Text(name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                "$count ${if (count == 1) "item" else "items"}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        IconButton(onClick = { renaming = name }, modifier = Modifier.titaniumPressScale(reduceMotion = reduceMotion)) {
                            Icon(SnapIcons.Edit, "Rename $name")
                        }
                        IconButton(onClick = { deleting = name }, modifier = Modifier.titaniumPressScale(reduceMotion = reduceMotion)) {
                            Icon(SnapIcons.Delete, "Remove $name", tint = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DownloadStatus(job: DownloadJob, recovery: DownloadRecovery, isDetail: Boolean, reduceMotion: Boolean) {
    val semantics = LocalSnapTokSemanticColors.current
    val transfer = job.status == JobStatus.DOWNLOADING && job.progress in 1..99
    val statusColour = when (job.status) {
        JobStatus.FAILED -> MaterialTheme.colorScheme.error
        JobStatus.RETRYING -> semantics.warning
        JobStatus.SAVED -> semantics.success
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Text(
        downloadStage(job),
        modifier = if (isDetail) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier,
        style = MaterialTheme.typography.labelLarge,
        color = statusColour,
    )
    if (transfer) {
        val progress by animateFloatAsState(
            job.progress / 100f,
            tween(if (reduceMotion) 0 else 350, easing = SnapTokMotion.AppleEase),
            label = "Download progress",
        )
        LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth().semanticsLabel("Download progress"))
        if (isDetail) Text("${job.progress}%", style = MaterialTheme.typography.bodySmall)
    } else if (job.status == JobStatus.DOWNLOADING || job.status == JobStatus.SAVING) {
        LinearProgressIndicator(Modifier.fillMaxWidth().semanticsLabel("Download progress"))
    }
    if (isDetail) {
        Text(
            if (job.status == JobStatus.SAVED) "Saved to ${job.destinationLabel}" else "Requested destination · ${job.destinationLabel}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (job.attempts > 0 && job.status != JobStatus.SAVED) {
            Text(
                if (job.attempts == 1) "1 attempt so far" else "${job.attempts} attempts so far",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    recovery.message?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
}

@Preview(name = "Download status at large text", widthDp = 360, fontScale = 1.5f)
@Composable
private fun DownloadStatusPreview() {
    val retrying = DownloadJob(
        "preview", "https://www.tiktok.com/@fixture/video/1234567890", status = JobStatus.RETRYING,
        attempts = 1, error = "The source is temporarily unavailable. Try again later.",
    )
    val failed = retrying.copy(
        status = JobStatus.FAILED, attempts = 3,
        error = "Folder access was revoked. Choose the folder again in Settings, then retry.",
    )
    SnapTokTheme("dark") {
        Surface {
            Column(Modifier.padding(SnapTokLayout.PagePadding), verticalArrangement = Arrangement.spacedBy(SnapTokLayout.SectionGap)) {
                for (job in listOf(retrying, failed)) Card {
                    Column(Modifier.padding(SnapTokLayout.SectionGap), verticalArrangement = Arrangement.spacedBy(SnapTokLayout.ItemGap)) {
                        val recovery = downloadRecovery(job, false)
                        DownloadStatus(job, recovery, isDetail = true, reduceMotion = true)
                        recovery.action?.let { action -> FilledTonalButton(onClick = {}) { Text(action.label) } }
                    }
                }
            }
        }
    }
}

@Composable
private fun RetrySizeDialog(job: DownloadJob, dismiss: () -> Unit, retry: (Int) -> Unit) {
    val limits = DOWNLOAD_SIZE_LIMITS.filter { it > job.maxSizeMb }
    if (limits.isEmpty()) {
        LaunchedEffect(job.id) { dismiss() }
        return
    }
    var limit by rememberSaveable(job.id) { mutableIntStateOf(limits.first()) }
    var expanded by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("Increase file size limit") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(SnapTokLayout.ItemGap)) {
                Text("This download used a ${formatSizeLimitMb(job.maxSizeMb)} limit. Choose a higher limit for the retry.")
                Box {
                    OutlinedButton(
                        onClick = { expanded = true },
                        modifier = Modifier.semantics {
                            stateDescription = if (expanded) "Expanded" else "Collapsed"
                        },
                    ) { Text("Limit · ${formatSizeLimitMb(limit)}") }
                    DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
                        limits.forEach { size ->
                            DropdownMenuItem(text = { Text(formatSizeLimitMb(size)) }, onClick = {
                                limit = size
                                expanded = false
                            })
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { retry(limit) }) { Text("Retry download") } },
        dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } },
    )
}

@Composable
fun ConfirmDialog(title: String, body: String, action: String, dismiss: () -> Unit, confirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(title) },
        text = { Text(body) },
        confirmButton = { TextButton(onClick = confirm) { Text(action) } },
        dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } },
    )
}

@Composable
private fun ExportDialog(job: DownloadJob, dismiss: () -> Unit, export: (Long, Long?, Boolean) -> Unit) {
    val context = LocalContext.current
    val durationSeconds by produceState<Long?>(null, job.mediaUri) {
        val uri = job.mediaUri ?: return@produceState
        value = SavedMediaCache.getOrLoad(context, uri)?.durationMs?.div(1000L)?.takeIf { it > 0L }
    }
    var start by rememberSaveable(job.id) { mutableStateOf("0:00") }
    var end by rememberSaveable(job.id) { mutableStateOf("") }
    var audio by rememberSaveable(job.id) { mutableStateOf(job.audioOnly) }
    val startSeconds = parseTimestampSeconds(start)
    val endSeconds = if (end.isBlank()) null else parseTimestampSeconds(end)
    val valid = startSeconds != null && (end.isBlank() || (endSeconds != null && endSeconds > startSeconds))
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("Create a new copy") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    buildString {
                        append("The original stays unchanged.")
                        durationSeconds?.let { append(" Clip length · ${formatDurationClock(it)}.") }
                        append(" Leave End blank to keep the rest of the clip.")
                    },
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedTextField(
                    start, { start = it }, label = { Text("Start (m:ss or seconds)") },
                    isError = start.isNotBlank() && startSeconds == null,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text),
                )
                OutlinedTextField(
                    end, { end = it }, label = { Text("End (optional)") },
                    isError = end.isNotBlank() && !valid,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text),
                )
                if (!valid && (start.isNotBlank() || end.isNotBlank())) {
                    Text(
                        "Enter a valid time (such as 0:30 or 30), with End after Start.",
                        Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                Row(
                    Modifier.fillMaxWidth().heightIn(min = SnapTokLayout.TouchTarget)
                        .toggleable(audio, enabled = !job.audioOnly, role = Role.Switch) { audio = it },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Audio only", Modifier.weight(1f))
                    Switch(audio, onCheckedChange = null, enabled = !job.audioOnly)
                }
            }
        },
        confirmButton = {
            TextButton(enabled = valid, onClick = { export(startSeconds!!, endSeconds, audio) }) { Text("Export copy") }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } },
    )
}
