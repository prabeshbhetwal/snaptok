package app.snaptok.ui

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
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

@OptIn(ExperimentalLayoutApi::class)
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
) {
    var search by rememberSaveable { mutableStateOf("") }
    var filtersVisible by rememberSaveable { mutableStateOf(false) }
    var filter by rememberSaveable { mutableStateOf("All") }
    var collection by rememberSaveable { mutableStateOf("") }
    var sort by rememberSaveable { mutableStateOf("Newest") }
    var queueView by rememberSaveable { mutableStateOf<LibraryQueueView?>(null) }
    val libraryScroll = rememberLazyListState()
    var collectionsMenu by remember(focusedDownloadId) { mutableStateOf(false) }
    var sortMenu by remember(focusedDownloadId) { mutableStateOf(false) }
    var remove by remember(focusedDownloadId) { mutableStateOf<DownloadJob?>(null) }
    var delete by remember(focusedDownloadId) { mutableStateOf<DownloadJob?>(null) }
    var organise by remember(focusedDownloadId) { mutableStateOf<DownloadJob?>(null) }
    var edit by remember(focusedDownloadId) { mutableStateOf<DownloadJob?>(null) }
    var details by remember(focusedDownloadId) { mutableStateOf<DownloadJob?>(null) }
    var adjustLimit by remember(focusedDownloadId) { mutableStateOf<DownloadJob?>(null) }
    var adjustFolder by remember(focusedDownloadId) { mutableStateOf<DownloadJob?>(null) }
    val exporting by model.exporting.collectAsStateWithLifecycle()

    LaunchedEffect(model) {
        model.scrollTopEvents.filter { it == 1 }.collect {
            if (queueView != null) queueView = null
            else libraryScroll.animateScrollToItem(0)
        }
    }

    @Composable
    fun JobCard(job: DownloadJob, cardSettings: DownloadSettings, modifier: Modifier, isDetail: Boolean = false) {
        LibraryCard(
            job = job,
            settings = cardSettings,
            modifier = modifier,
            play = { model.openJob(job.id) },
            favourite = { model.favourite(job) },
            organise = { organise = job },
            remove = { remove = job },
            delete = { delete = job },
            edit = { edit = job },
            details = { details = job },
            retry = { model.retry(job.id) },
            cancel = { model.cancel(job.id) },
            retryCurrent = { model.retryInCurrentFolder(job) },
            isDetail = isDetail,
            showDownload = { showDownload(job.id) },
            chooseFolder = { adjustFolder = job },
            increaseLimit = { adjustLimit = job },
            retrySilent = { model.retryWithoutMusic(job.id) },
        )
    }

    remove?.let { job ->
        ConfirmDialog("Remove from history?", "The saved file stays in its folder.", "Remove entry", { remove = null }) {
            model.removeHistory(job.id)
            remove = null
        }
    }
    delete?.let { job ->
        val count = job.outputs().size
        val partial = job.status != JobStatus.SAVED
        ConfirmDialog(
            if (partial) "Delete partial files?" else if (count > 1) "Delete $count saved files?" else "Delete saved file?",
            if (partial) "This deletes $count files published before the download failed, and removes the incomplete history entry. It cannot be undone here."
            else if (count > 1) "This deletes all $count saved files belonging to this post from their folders, and removes linked history entries. It cannot be undone here."
            else "This deletes the file from its folder and removes history entries linked to that file. It cannot be undone here.",
            if (count > 1) "Delete files" else "Delete file",
            { delete = null },
        ) {
            model.deleteFile(job)
            delete = null
        }
    }
    organise?.let { job ->
        var name by remember(job.id) { mutableStateOf(job.collection) }
        AlertDialog(
            onDismissRequest = { organise = null },
            title = { Text("Add to collection") },
            text = {
                Column {
                    OutlinedTextField(
                        name,
                        { name = it.take(60) },
                        modifier = Modifier.semanticsLabel("Collection name"),
                        label = { Text("Collection name") },
                    )
                    Text("Leave blank to remove from a collection.", style = MaterialTheme.typography.bodySmall)
                    jobs.map { it.collection }.filter { it.isNotBlank() }.distinct().take(8).forEach {
                        TextButton(onClick = { name = it }) { Text(it) }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { model.collection(job, name); organise = null }) { Text("Save collection") } },
            dismissButton = { TextButton(onClick = { organise = null }) { Text("Cancel") } },
        )
    }
    edit?.let { job -> ExportDialog(job, { edit = null }) { start, end, audio -> model.exportMedia(job, start, end, audio); edit = null } }
    adjustLimit?.let { job ->
        RetrySizeDialog(job, { adjustLimit = null }) { maxSizeMb ->
            adjustLimit = null
            model.retryWithSizeLimit(job, maxSizeMb)
        }
    }
    adjustFolder?.let { job ->
        AlertDialog(
            onDismissRequest = { adjustFolder = null },
            title = { Text("Change save location") },
            text = {
                Column {
                    Text("Choose a destination for this download.")
                    if (job.destinationTreeUri != null) {
                        TextButton(onClick = {
                            adjustFolder = null
                            model.retryWithFolder(job.id, null)
                        }) { Text("Retry in the default location") }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { adjustFolder = null; chooseRetryFolder(job) }) { Text("Choose folder") } },
            dismissButton = { TextButton(onClick = { adjustFolder = null }) { Text("Cancel") } },
        )
    }
    details?.let { job ->
        AlertDialog(
            onDismissRequest = { details = null },
            title = { Text(job.creator.ifBlank { videoPlatform(job.url) }) },
            text = {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    item { Text(job.caption.ifBlank { "No caption was provided by the source." }) }
                    item {
                        TitaniumHairline()
                        Text(
                            "Saved location · ${job.destinationLabel}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            },
            confirmButton = { TextButton(onClick = { details = null }) { Text("Done") } },
        )
    }

    if (focusedDownloadId != null) {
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
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(SnapTokLayout.PagePadding),
                verticalArrangement = Arrangement.spacedBy(SnapTokLayout.SectionGap),
            ) {
                item {
                    TextButton(onClick = { dismissDownload(focusedDownloadId) }) { Text("Back to Library") }
                    Text("Download details", modifier = Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineLarge)
                }
                if (exporting) item { LinearProgressIndicator(Modifier.fillMaxWidth().semanticsLabel("Exporting media copy")) }
                item {
                    val current = job
                    if (current == null) LinearProgressIndicator(Modifier.fillMaxWidth().semanticsLabel("Loading download details"))
                    else JobCard(current, settings.copy(grid = false), Modifier.fillMaxWidth(), isDetail = true)
                }
            }
        }
        return
    }

    val active = jobs.filter(::activeDownload)
    val needsAttention = jobs.filter {
        it.status == JobStatus.FAILED || (it.status == JobStatus.CANCELLED && it.outputs().isNotEmpty())
    }
    val selectedQueue = queueView
    if (selectedQueue != null) {
        BackHandler(enabled = handlesBack) { queueView = null }
        val queued = if (selectedQueue == LibraryQueueView.ACTIVE) active else needsAttention
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(SnapTokLayout.PagePadding),
            verticalArrangement = Arrangement.spacedBy(SnapTokLayout.SectionGap),
        ) {
            item {
                TextButton(onClick = { queueView = null }) { Text("Back to Library") }
                Text(selectedQueue.title, modifier = Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineLarge)
            }
            if (queued.isEmpty()) item { Text(selectedQueue.emptyMessage, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            items(queued, key = { it.id }) { job -> JobCard(job, settings.copy(grid = false), Modifier.fillMaxWidth()) }
        }
        return
    }

    val filtered = jobs.filter { job ->
        (collection.isEmpty() || job.collection == collection) &&
            matchesLibrarySearch("${job.title} ${job.creator} ${job.caption}", job.url, search) &&
            when (filter) {
                "Saved" -> job.status == JobStatus.SAVED
                "Active" -> activeDownload(job)
                "Favourites" -> job.favourite
                "Failed" -> job.status == JobStatus.FAILED
                else -> true
            }
    }.let { list ->
        when (sort) {
            "Oldest" -> list.sortedBy { it.createdAt }
            "Title" -> list.sortedBy { it.title.lowercase() }
            else -> list
        }
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        state = libraryScroll,
        contentPadding = PaddingValues(SnapTokLayout.PagePadding),
        verticalArrangement = Arrangement.spacedBy(SnapTokLayout.SectionGap),
    ) {
        item {
            PageHeading(
                title = "Library",
                description = "${jobs.count { it.status == JobStatus.SAVED }} saved · ${jobs.count { it.favourite }} favourites",
            )
        }
        if (active.isNotEmpty() || needsAttention.isNotEmpty()) item {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(SnapTokLayout.ItemGap)) {
                if (active.isNotEmpty()) {
                    OutlinedButton(onClick = { queueView = LibraryQueueView.ACTIVE }, shape = RoundedCornerShape(14.dp)) {
                        Text("Active (${active.size})")
                    }
                }
                if (needsAttention.isNotEmpty()) {
                    OutlinedButton(onClick = { queueView = LibraryQueueView.ATTENTION }, shape = RoundedCornerShape(14.dp)) {
                        Text("Needs attention (${needsAttention.size})")
                    }
                }
            }
        }
        item {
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
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box {
                        TextButton(onClick = { collectionsMenu = true }) {
                            Text(collection.ifBlank { "All collections" })
                            Icon(SnapIcons.ArrowDropDown, null)
                        }
                        DropdownMenu(collectionsMenu, { collectionsMenu = false }) {
                            (listOf("") + jobs.map { it.collection }.filter { it.isNotBlank() }.distinct()).forEach { value ->
                                DropdownMenuItem(
                                    text = { Text(value.ifBlank { "All collections" }) },
                                    onClick = { collection = value; collectionsMenu = false },
                                )
                            }
                        }
                    }
                    Box {
                        TextButton(onClick = { sortMenu = true }) {
                            Text(sort)
                            Icon(SnapIcons.ArrowDropDown, null)
                        }
                        DropdownMenu(sortMenu, { sortMenu = false }) {
                            listOf("Newest", "Oldest", "Title").forEach { value ->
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
                            tint = if (filter != "All") MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    IconButton(onClick = { model.changeSettings { it.copy(grid = !it.grid) } }) {
                        Icon(
                            if (settings.grid) SnapIcons.ViewList else SnapIcons.GridView,
                            if (settings.grid) "Use list view" else "Use grid view",
                        )
                    }
                }
                if (filtersVisible) FlowRow(horizontalArrangement = Arrangement.spacedBy(SnapTokLayout.ItemGap)) {
                    listOf("All", "Saved", "Active", "Favourites", "Failed").forEach { value ->
                        FilterChip(selected = filter == value, onClick = { filter = value }, label = { Text(value) })
                    }
                }
            }
        }
        if (exporting) item {
            val semantics = LocalSnapTokSemanticColors.current
            Surface(
                modifier = Modifier.fillMaxWidth().border(1.dp, semantics.hairline, RoundedCornerShape(18.dp)),
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
            ) {
                Column(Modifier.padding(16.dp)) {
                    LinearProgressIndicator(Modifier.fillMaxWidth().semanticsLabel("Exporting media copy"))
                    Text(
                        "Exporting a new file. Keep SnapTok open.",
                        Modifier.padding(top = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
        if (filtered.isEmpty()) item {
            Column(
                Modifier.fillMaxWidth().padding(vertical = 44.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(SnapIcons.VideoLibrary, null, Modifier.size(44.dp), tint = MaterialTheme.colorScheme.outline)
                Text("Nothing here yet", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Try a different filter or save your first video.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        items(filtered.chunked(if (settings.grid) 2 else 1), key = { row -> row.joinToString { it.id } }) { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                row.forEach { job ->
                    JobCard(job, settings, Modifier.weight(1f))
                }
                if (settings.grid && row.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LibraryCard(
    job: DownloadJob,
    settings: DownloadSettings,
    modifier: Modifier,
    play: () -> Unit,
    favourite: () -> Unit,
    organise: () -> Unit,
    remove: () -> Unit,
    delete: () -> Unit,
    edit: () -> Unit,
    details: () -> Unit,
    retry: () -> Unit,
    cancel: () -> Unit,
    retryCurrent: () -> Unit,
    isDetail: Boolean,
    showDownload: () -> Unit,
    chooseFolder: () -> Unit,
    increaseLimit: () -> Unit,
    retrySilent: () -> Unit,
) {
    val context = LocalContext.current
    val semantics = LocalSnapTokSemanticColors.current
    val outputs = job.outputs()
    val album = outputs.any { it.mimeType.startsWith("image/") }
    val saved = job.status == JobStatus.SAVED
    val ended = job.status == JobStatus.FAILED || job.status == JobStatus.CANCELLED
    val active = activeDownload(job)
    val partial = ended && outputs.isNotEmpty()
    val imported = job.requestKey.startsWith("import:") || job.url == "snaptok:import"
    val canRetry = ended && !partial && !imported && !job.requestKey.startsWith("export:")
    val recovery = downloadRecovery(job, outputs.isNotEmpty())
    val openOriginal: (() -> Unit)? = openableOriginalUrl(job.url)?.takeUnless { imported }?.let { url ->
        { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri())) }; Unit }
    }
    val recoveryButton = recovery.action?.let { action ->
        val onClick = when (action) {
            DownloadRecoveryAction.WITHOUT_MUSIC -> retrySilent
            DownloadRecoveryAction.RETRY -> retry
            DownloadRecoveryAction.CHOOSE_FOLDER -> chooseFolder
            DownloadRecoveryAction.INCREASE_LIMIT -> increaseLimit
            DownloadRecoveryAction.OPEN_ORIGINAL -> openOriginal ?: return@let null
            DownloadRecoveryAction.DELETE_PARTIAL -> delete
        }
        action to onClick
    }
    val showRecoveryButton = recoveryButton != null && !settings.grid
    var menu by remember { mutableStateOf(false) }

    Surface(
        modifier = modifier
            .then(if (settings.reduceMotion) Modifier else Modifier.animateContentSize())
            .border(1.dp, semantics.hairline, RoundedCornerShape(22.dp)),
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(
            Modifier.padding(if (settings.grid) 12.dp else 16.dp),
            verticalArrangement = Arrangement.spacedBy(SnapTokLayout.ItemGap),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (imported) "Imported media" else videoPlatform(job.url),
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (saved) {
                    IconButton(onClick = favourite, modifier = Modifier.size(SnapTokLayout.TouchTarget)) {
                        Icon(
                            if (job.favourite) SnapIcons.Favorite else SnapIcons.FavoriteBorder,
                            if (job.favourite) "Remove favourite · ${job.title}" else "Favourite · ${job.title}",
                            tint = if (job.favourite) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            if (saved) job.mediaUri?.let { uri ->
                if (settings.grid) MediaTile(uri, job.audioOnly) else SavedVideoDetails(uri)
            }
            Text(
                job.title,
                modifier = if (isDetail) Modifier.semantics { heading() } else Modifier,
                style = MaterialTheme.typography.titleMedium,
                maxLines = if (isDetail) Int.MAX_VALUE else 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (job.creator.isNotBlank()) {
                Text(job.creator, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            }
            if (job.collection.isNotBlank()) {
                Text(job.collection, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            }
            DownloadStatus(job, recovery, isDetail, settings.reduceMotion)
            Row(verticalAlignment = Alignment.Top) {
                FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(SnapTokLayout.ItemGap)) {
                    if (saved && job.mediaUri != null) {
                        FilledTonalButton(
                            onClick = play,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .titaniumPressScale(reduceMotion = settings.reduceMotion)
                                .semanticsLabel("${if (album) "Open photos" else "Play"} ${job.title}"),
                        ) {
                            Icon(if (album) SnapIcons.FolderOpen else SnapIcons.PlayArrow, null, Modifier.size(18.dp))
                            if (!settings.grid) {
                                Spacer(Modifier.width(6.dp))
                                Text(if (album) "Open" else "Play")
                            }
                        }
                    }
                    if (saved && isDetail && outputs.isNotEmpty()) {
                        OutlinedButton(onClick = { shareSaved(context, job) }, shape = RoundedCornerShape(14.dp)) { Text("Share") }
                    }
                    if (!settings.grid) recoveryButton?.let { (action, onClick) ->
                        if (partial) OutlinedButton(onClick = onClick, shape = RoundedCornerShape(14.dp)) { Text(action.label) }
                        else FilledTonalButton(
                            onClick = onClick,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.titaniumPressScale(reduceMotion = settings.reduceMotion),
                        ) { Text(action.label) }
                    }
                    if (!saved && !isDetail && !showRecoveryButton) {
                        TextButton(onClick = showDownload) { Text(if (settings.grid) "Details" else "View download") }
                    }
                    if (active && isDetail && job.status != JobStatus.SAVING) {
                        TextButton(onClick = cancel) { Text("Cancel download") }
                    }
                }
                Box {
                    val actionLabel = if (album) "Photo album actions" else if (saved) "Video actions" else "Download actions"
                    IconButton(onClick = { menu = true }) { Icon(SnapIcons.MoreVert, "$actionLabel · ${job.title}") }
                    DropdownMenu(menu, { menu = false }) {
                        fun close(action: () -> Unit) { menu = false; action() }
                        if (!isDetail && (saved || showRecoveryButton)) {
                            DropdownMenuItem(text = { Text("Download details") }, onClick = { close(showDownload) })
                        }
                        if (openOriginal != null && (!showRecoveryButton || recovery.action != DownloadRecoveryAction.OPEN_ORIGINAL)) {
                            DropdownMenuItem(text = { Text("Open original post") }, onClick = { close(openOriginal) })
                        }
                        DropdownMenuItem(text = { Text("Collection…") }, onClick = { close(organise) })
                        DropdownMenuItem(text = { Text("Caption & creator") }, onClick = { close(details) })
                        if (canRetry && (!showRecoveryButton || recovery.action != DownloadRecoveryAction.RETRY)) {
                            DropdownMenuItem(text = { Text("Retry") }, onClick = { close(retry) })
                        }
                        if (canRetry) {
                            DropdownMenuItem(text = { Text("Retry with current defaults") }, onClick = { close(retryCurrent) })
                        }
                        if (active && !isDetail && job.status != JobStatus.SAVING) {
                            DropdownMenuItem(text = { Text("Cancel download") }, onClick = { close(cancel) })
                        }
                        if (saved) {
                            if (!isDetail && outputs.isNotEmpty()) {
                                DropdownMenuItem(text = { Text("Share saved file") }, onClick = { close { shareSaved(context, job) } })
                            }
                            if (!album && job.mediaUri != null) {
                                DropdownMenuItem(text = { Text("Trim / export audio") }, onClick = { close(edit) })
                            }
                            DropdownMenuItem(text = { Text("Delete file…") }, onClick = { close(delete) })
                        }
                        if (partial && !showRecoveryButton) {
                            DropdownMenuItem(text = { Text("Delete partial files…") }, onClick = { close(delete) })
                        }
                        if ((saved || ended) && !partial) {
                            DropdownMenuItem(text = { Text("Remove history…") }, onClick = { close(remove) })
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
                Text("This download used a ${job.maxSizeMb} MB limit. Choose a higher limit for the retry.")
                Box {
                    OutlinedButton(onClick = { expanded = true }) { Text("Limit · $limit MB") }
                    DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
                        limits.forEach { size ->
                            DropdownMenuItem(text = { Text("$size MB") }, onClick = {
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
private fun MediaTile(uri: String, audio: Boolean) {
    val context = LocalContext.current
    val semantics = LocalSnapTokSemanticColors.current
    val media by produceState<SavedMediaDetails?>(null, uri) {
        value = withContext(Dispatchers.IO) { runCatching { readSavedMedia(context, uri.toUri()) }.getOrNull() }
    }
    Box(
        Modifier
            .fillMaxWidth()
            .aspectRatio(1f)
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .border(1.dp, semantics.hairline, RoundedCornerShape(14.dp)),
        contentAlignment = Alignment.Center,
    ) {
        media?.thumbnail?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
            ?: Icon(if (audio) SnapIcons.MusicNote else SnapIcons.VideoFile, null, Modifier.size(40.dp))
    }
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
    var start by rememberSaveable(job.id) { mutableStateOf("0") }
    var end by rememberSaveable(job.id) { mutableStateOf("") }
    var audio by rememberSaveable(job.id) { mutableStateOf(job.audioOnly) }
    val valid = start.toLongOrNull()?.let {
        it >= 0 && it <= 86400 && (end.isBlank() || end.toLongOrNull()?.let { finish -> finish > it && finish <= 86400 } == true)
    } == true
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("Create a new copy") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("The original stays unchanged. Times are in seconds. Leave End blank to use the rest of the file.", style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(
                    start, { start = it }, label = { Text("Start (seconds)") },
                    isError = start.isNotBlank() && start.toLongOrNull()?.let { it in 0..86400 } != true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                OutlinedTextField(
                    end, { end = it }, label = { Text("End (optional)") },
                    isError = end.isNotBlank() && !valid,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                if (!valid && (start.isNotBlank() || end.isNotBlank())) {
                    Text(
                        "Enter whole seconds between 0 and 86400, with End after Start.",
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
        confirmButton = { TextButton(enabled = valid, onClick = { export(start.toLong(), end.toLongOrNull(), audio) }) { Text("Export copy") } },
        dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } },
    )
}
