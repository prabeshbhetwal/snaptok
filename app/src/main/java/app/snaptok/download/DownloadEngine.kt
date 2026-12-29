package app.snaptok.download

import android.content.Context
import app.snaptok.core.AvailableQualities
import app.snaptok.core.DownloadDiagnostics
import app.snaptok.core.FailurePolicy
import app.snaptok.core.MediaChoice
import app.snaptok.core.VideoLink
import app.snaptok.core.VideoQuality
import app.snaptok.core.hostMatches
import app.snaptok.data.DownloadJob
import app.snaptok.data.FIRST_ITEM_ONLY
import app.snaptok.data.ItemPlace
import app.snaptok.security.CookieVault
import app.snaptok.security.CustomArgsPolicy
import app.snaptok.security.PublicNetworkGuard
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URI

class CustomArgsRejectedException(message: String) : IOException(message)

/** Extraction failed for a job that asked for cookies while the Cookies Vault was paused. */
internal class CookiesPausedException(cause: NativeExtractorException) : NativeExtractorException(cause.message.orEmpty(), cause.stdout) {
    init { initCause(cause) }
}

/**
 * The only route from the Cookies Vault to the extractor, for downloads and inspection. [cookiesEnabled] is the
 * live switch, checked again under the vault lock as the cookies are read, so waiting work honours a pause.
 * An extractor that already has its cookies when the user pauses may finish. Stored job options are not changed.
 */
internal suspend fun <T> withCookies(
    url: String,
    requested: Boolean,
    vault: CookieVault?,
    cacheDir: File,
    cookiesEnabled: () -> Boolean,
    extract: suspend (File?) -> T,
): T {
    if (!requested) return extract(null)
    var paused = !cookiesEnabled()
    return try {
        if (paused || vault == null || !vault.hasCookies()) extract(null)
        else vault.useScopedTempFile(cacheDir, url, { cookiesEnabled().also { paused = !it } }, extract)
    } catch (error: NativeExtractorException) {
        throw if (paused) CookiesPausedException(error) else error
    }
}

/** Whether [withCookies] left out the cookies that [job] asked for because the vault is paused. */
internal fun ranWithCookiesPaused(job: DownloadJob, cookieFile: File?, cookiesEnabled: () -> Boolean) =
    job.useCookies && cookieFile == null && !cookiesEnabled()

/** Native extraction stays behind this boundary so the provider can be replaced. */
interface DownloadEngine {
    suspend fun download(job: DownloadJob, directory: File, progress: (Int) -> Unit): DownloadedVideo
    /** True when the extractor is old enough that updating it is a likely cure for extraction failures. */
    fun isStale(): Boolean = false
}

data class DownloadedVideo(
    val file: File,
    val title: String,
    val creator: String = "",
    val caption: String = "",
    val sourceId: String = "",
    val audioOnly: Boolean = false,
    val photo: Boolean = false,
    val extraOutputs: List<DownloadedVideo> = emptyList(),
    val subtitle: Boolean = false,
    val verified: Boolean = false,
    /** The place in the source post. It names the published file, so an item keeps its name when others are missing. */
    val position: Int? = null,
    /** Replaces [title] in the file name when the title would change between attempts, such as "2 of 3 items". */
    val fileTitle: String? = null,
    /** Set when the post has items that are not among these outputs. Such a download must never be marked Saved. */
    val incomplete: IncompletePost? = null,
    /** Decides which earlier file this one replaces. Without it, none is. */
    val place: ItemPlace? = null,
) {
    val mimeType: String
        get() = when {
            subtitle -> when (file.extension.lowercase()) {
                "vtt" -> "text/vtt"
                else -> "application/x-subrip"
            }
            photo -> when (file.extension.lowercase()) {
                "png" -> "image/png"
                "webp" -> "image/webp"
                else -> "image/jpeg"
            }
            audioOnly -> when (file.extension.lowercase()) {
                "opus", "ogg" -> "audio/ogg"
                "webm" -> "audio/webm"
                "mp3" -> "audio/mpeg"
                "aac" -> "audio/aac"
                "flac" -> "audio/flac"
                else -> "audio/mp4"
            }
            else -> when (file.extension.lowercase()) {
                "mkv" -> "video/x-matroska"
                "webm" -> "video/webm"
                else -> "video/mp4"
            }
        }

    val extension: String
        get() = when {
            subtitle -> file.extension.lowercase().takeIf { it in setOf("srt", "vtt") } ?: "srt"
            photo -> file.extension.lowercase().ifBlank { "jpg" }
            audioOnly -> file.extension.lowercase().takeIf { it in KNOWN_AUDIO_EXTENSIONS } ?: "m4a"
            else -> file.extension.lowercase().takeIf { it in KNOWN_VIDEO_EXTENSIONS } ?: "mp4"
        }

    private companion object {
        val KNOWN_AUDIO_EXTENSIONS = setOf("m4a", "opus", "ogg", "webm", "mp3", "aac", "flac")
        val KNOWN_VIDEO_EXTENSIONS = setOf("mp4", "mkv", "webm")
    }
}

class YtDlpEngine(
    private val context: Context,
    private val cookieVault: CookieVault? = null,
    private val cookiesEnabled: () -> Boolean = { true },
    private val maxConcurrency: () -> Int = { 2 },
) : DownloadEngine {
    private val extractor = NativeExtractor(context)
    internal val healthRevision get() = extractor.healthRevision
    private val gate = ConcurrencyGate(maxConcurrency)
    // Video format inspection only reads metadata, so it must not queue behind an hour-long download.
    private val inspectMutex = Mutex()

    override suspend fun download(job: DownloadJob, directory: File, progress: (Int) -> Unit): DownloadedVideo =
        gate.withDownloadPermit {
            val photoDownloader = PhotoDownloader(context)
            val explicitSource = when {
                XPhotoPost.isExplicit(job.url) -> PhotoSource.X
                job.url.startsWith("https://www.youtube.com/post/") -> PhotoSource.YOUTUBE
                else -> null
            }
            if (explicitSource != null) {
                return@withDownloadPermit downloadSocialAlbum(photoDownloader, explicitSource, job, directory, progress)
                    ?: throw PhotoPostException("${explicitSource.title} did not return a complete photo post for this link.")
            }
            withTimeout(PHOTO_TIMEOUT_MS) { photoDownloader.downloadIfPhoto(job, directory, progress) }?.let {
                return@withDownloadPermit it
            }
            try {
                downloadStandard(photoDownloader, job, directory, progress)
            } catch (photos: PhotoOnlyPostException) {
                withTimeout(PHOTO_TIMEOUT_MS) {
                    val embedded = try {
                        InstagramPhotoPost.load(job.url)
                    } catch (_: IOException) {
                        currentCoroutineContext().ensureActive()
                        null
                    }
                    val album = photos.album(embedded) ?: return@withTimeout photoIo { photos.savePartly() }
                    photoDownloader.downloadAlbum(job, album, directory, PhotoSource.INSTAGRAM, progress)
                }
            } catch (error: NativeExtractorException) {
                currentCoroutineContext().ensureActive()
                nativeTikTokPhotoAliasId(job, error.message)?.let { id ->
                    return@withDownloadPermit withTimeout(PHOTO_TIMEOUT_MS) {
                        photoDownloader.downloadTikTokVideoAlias(job, directory, id, progress)
                    } ?: throw error
                }
                val source = nativeAlbumFallback(job, error.message) ?: throw error
                withTimeout(PHOTO_TIMEOUT_MS) {
                    albumInsteadOf(error, { loadAlbum(source, job.url) }) { album, whole ->
                        // As in every other partial save, only the photos themselves are kept.
                        photoDownloader.downloadAlbum(if (whole) job else job.copy(photoMode = "images"), album, directory, source, progress)
                    }
                }
            }
        }

    private suspend fun downloadSocialAlbum(
        downloader: PhotoDownloader,
        source: PhotoSource,
        job: DownloadJob,
        directory: File,
        progress: (Int) -> Unit,
    ): DownloadedVideo? = withTimeout(PHOTO_TIMEOUT_MS) {
        loadAlbum(source, job.url)?.let { downloader.downloadAlbum(job, it, directory, source, progress) }
    }

    private suspend fun loadAlbum(source: PhotoSource, url: String): PhotoPost? = when (source) {
        PhotoSource.X -> XPhotoPost.load(url)
        PhotoSource.INSTAGRAM -> InstagramPhotoPost.load(url)
        PhotoSource.YOUTUBE -> YouTubePhotoPost.load(url)
        PhotoSource.TIKTOK -> error("TikTok albums use the dedicated photo route")
    }

    private suspend fun downloadStandard(
        photoDownloader: PhotoDownloader,
        job: DownloadJob,
        directory: File,
        progress: (Int) -> Unit,
    ): DownloadedVideo =
        withTimeout(60 * 60 * 1000L) {
            val runWithCookie: suspend (File?) -> DownloadedVideo = { cookieFile ->
                runInterruptible(Dispatchers.IO) {
                    PublicNetworkGuard.requirePublicUrl(job.url)
                    @Suppress("UsableSpace")
                    val freeBytes = context.cacheDir.usableSpace
                    check(freeBytes > 16 * 1024 * 1024) { "No space left for staging" }
                    check(directory.isDirectory || directory.mkdirs()) { "Could not create download folder" }
                    clearPreviousNativeOutput(directory)
                    val cookiesPaused = ranWithCookiesPaused(job, cookieFile, cookiesEnabled)
                    val request = nativeDownloadOptions(job, directory, cookieFile) + listOf("--", job.url)
                    val maxBytes = job.maxSizeMb.toLong() * 1024 * 1024
                    var failure: NativeExtractorException? = null
                    val output = try {
                        extractor.execute(request, progress)
                    } catch (error: NativeExtractorException) {
                        // A post with photos always ends in an error, even after all its videos were saved.
                        if (!savesWholePost(job)) throw error
                        failure = error
                        error.stdout
                    }
                    if (savesWholePost(job)) readCarousel(directory)?.let { post ->
                        return@runInterruptible collectCarousel(
                            post, output, failure?.message.orEmpty(), maxBytes,
                            savePhoto = { item, limit -> photoDownloader.downloadPhoto(item.photoUrls, directory, item.number, limit, PhotoSource.INSTAGRAM) },
                            verifyVideo = { file, metadata -> verifyNativeOutput(file, false, maxBytes, metadata, "", job.container) },
                            cookiesPaused = cookiesPaused,
                            confirmTotal = { runBlocking { InstagramPhotoPost.countItems(job.url) } },
                        )
                    }
                    failure?.let { throw it }
                    val file = resolveDownloadedMediaFile(directory, job)
                    val info = File(directory, "${stagedName(directory)}.info.json")
                    val metadata = runCatching { JSONObject(info.readText()) }.getOrNull()
                    verifyNativeOutput(file, job.audioOnly, maxBytes, metadata, output, job.container)
                    val title = metadata?.optString("title")?.takeUnless { it == "null" }?.take(160).orEmpty().ifBlank { "Video" }
                    val creator = metadata?.optString("uploader")?.takeUnless { it == "null" }.orEmpty().take(200)
                    val caption = metadata?.optString("description")?.takeUnless { it == "null" }.orEmpty().take(4000)
                    val sourceId = metadata?.let { json ->
                        val provider = json.optString("extractor_key").takeUnless { it.isBlank() || it == "null" }
                        val identity = json.optString("id").takeUnless { it.isBlank() || it == "null" }
                        if (provider != null && identity != null) "$provider:$identity" else ""
                    }.orEmpty()
                    val subtitles = if (job.downloadSubtitles) {
                        directory.listFiles().orEmpty()
                            .filter { it.isFile && it.length() > 0 && it.extension.lowercase() in setOf("srt", "vtt") }
                            .sortedBy { it.name }
                            .take(2)
                            .map { subFile ->
                                DownloadedVideo(
                                    file = subFile,
                                    title = "$title (${subFile.extension.uppercase()})",
                                    creator = creator,
                                    caption = caption,
                                    sourceId = sourceId,
                                    subtitle = true,
                                    place = subtitlePlace(ItemPlace(sourceId, sourceId, 1, 1), subFile),
                                )
                            }
                    } else {
                        emptyList()
                    }
                    DownloadedVideo(
                        file = file,
                        title = title,
                        creator = creator,
                        caption = caption,
                        sourceId = sourceId,
                        audioOnly = job.audioOnly,
                        extraOutputs = subtitles,
                        verified = true,
                        place = ItemPlace(sourceId, sourceId, 1, 1),
                    )
                }
            }

            withCookies(job.url, job.useCookies, cookieVault, context.cacheDir, cookiesEnabled, runWithCookie)
        }

    suspend fun inspect(url: String, playlistCap: Int = 50, useCookies: Boolean = false): AvailableQualities =
        inspectMutex.withLock {
            val isPlaylist = VideoLink.isPlaylistUrl(url)
            val wholePost = InstagramPhotoPost.isSource(url)
            val boundedCap = playlistCap.coerceIn(1, 100)
            val runInspect: (File?) -> AvailableQualities = { cookieFile ->
                PublicNetworkGuard.requirePublicUrl(url)
                val request = buildList {
                    add("--dump-single-json")
                    add("--skip-download")
                    if (isPlaylist) {
                        add("--flat-playlist")
                        add("--yes-playlist")
                        addAll(listOf("--playlist-end", boundedCap.toString()))
                    } else {
                        add("--no-playlist")
                        addAll(listOf("--playlist-end", boundedCap.toString()))
                    }
                    // Photos in a mixed post have no formats and would otherwise fail the whole check.
                    if (wholePost) add("--ignore-no-formats-error")
                    addAll(listOf("--socket-timeout", "20", "--retries", "1"))
                    cookieFile?.let { addAll(listOf("--cookies", it.absolutePath)) }
                    addAll(listOf("--", url))
                }
                val info = JSONObject(extractor.execute(request))
                val entries = info.optJSONArray("entries")
                if (isPlaylist && entries != null) {
                    val choices = (0 until entries.length()).mapNotNull { i ->
                        val entry = entries.optJSONObject(i) ?: return@mapNotNull null
                        val entryUrl = resolvePlaylistEntryUrl(url, entry).takeIf { it.isNotBlank() } ?: return@mapNotNull null
                        MediaChoice(
                            index = i + 1,
                            title = entry.optString("title").takeUnless { it.isBlank() || it == "null" } ?: "Item ${i + 1}",
                            url = entryUrl,
                        )
                    }
                    val playlistTitle = info.optString("title").takeUnless { it.isBlank() || it == "null" } ?: "Playlist"
                    AvailableQualities(
                        url = url,
                        title = playlistTitle,
                        heights = VideoQuality.defaults.filter { it > 0 },
                        items = choices,
                        isPlaylist = true,
                        capReached = entries.length() >= boundedCap,
                    )
                } else {
                    val posts = (0 until (entries?.length() ?: 0)).mapNotNull { entries?.optJSONObject(it) }
                    val video = posts.firstOrNull { (it.optJSONArray("formats")?.length() ?: 0) > 0 } ?: posts.firstOrNull() ?: info
                    val formats = video.optJSONArray("formats")
                    if (wholePost && (formats?.length() ?: 0) == 0) throw NativeExtractorException("No video formats found!")
                    val available = (0 until (formats?.length() ?: 0)).map { index ->
                        val format = formats!!.getJSONObject(index)
                        VideoQuality.format(
                            format.optString("ext"),
                            format.optInt("height"),
                            format.optInt("width"),
                            format.optString("vcodec").takeIf { it.isNotBlank() && it != "null" },
                            format.optString("acodec").takeIf { it.isNotBlank() && it != "null" },
                        )
                    }
                    val choices = if (entries == null) {
                        listOf(MediaChoice(1, video.optString("title", "Video"), url))
                    } else if (wholePost) {
                        wholePostChoices(entries, url)
                    } else {
                        (0 until entries.length()).mapNotNull { i ->
                            entries.optJSONObject(i)?.let {
                                val resolved = resolvePlaylistEntryUrl(url, it).ifBlank { url }
                                MediaChoice(i + 1, it.optString("title", "Video ${i + 1}"), resolved)
                            }
                        }
                    }
                    AvailableQualities(
                        url = url,
                        title = video.optString("title", "Video"),
                        heights = VideoQuality.heights(available),
                        items = choices,
                        isPlaylist = false,
                    )
                }
            }

            withTimeout(90_000L) {
                withCookies(url, useCookies, cookieVault, context.cacheDir, cookiesEnabled) { cookieFile ->
                    runInterruptible(Dispatchers.IO) { runInspect(cookieFile) }
                }
            }
        }

    suspend fun update(): String = gate.withExclusiveLock {
        inspectMutex.withLock {
            withTimeout(120_000L) { runInterruptible(Dispatchers.IO) { extractor.update() } }
        }
    }

    override fun isStale() = DownloadDiagnostics.isStale(extractor.version(), java.time.LocalDate.now())
    fun engineAgeDays(): Long? = DownloadDiagnostics.ageDays(extractor.version(), java.time.LocalDate.now())
    fun rawVersion(): String = extractor.version()
    fun caRootCount(): Int = extractor.systemCaRootCount()
    fun version(): String = versionLabel(extractor.version())

    internal data class Health(val version: String, val ageDays: Long?, val caRootCount: Int)

    internal fun health(): Health {
        val version = extractor.version()
        return Health(
            versionLabel(version),
            DownloadDiagnostics.ageDays(version, java.time.LocalDate.now()),
            extractor.systemCaRootCount(),
        )
    }

    private fun versionLabel(version: String) =
        if (version == BundledExtractor.VERSION) "Engine $version (built-in)" else "Engine $version"

    private companion object {
        const val PHOTO_TIMEOUT_MS = 10 * 60 * 1_000L
    }
}

internal class ConcurrencyGate(private val maxPermits: () -> Int) {
    private val lock = Mutex()
    private var active = 0
    private var exclusive = false
    private val waiters = ArrayDeque<CompletableDeferred<Unit>>()

    suspend fun <T> withDownloadPermit(block: suspend () -> T): T {
        while (true) {
            val gate = lock.withLock {
                if (!exclusive && active < maxPermits().coerceIn(1, 3)) {
                    active++
                    null
                } else {
                    CompletableDeferred<Unit>().also(waiters::addLast)
                }
            } ?: break
            gate.await()
        }
        return try {
            block()
        } finally {
            release { active-- }
        }
    }

    suspend fun <T> withExclusiveLock(block: suspend () -> T): T {
        while (true) {
            val gate = lock.withLock {
                if (!exclusive && active == 0) {
                    exclusive = true
                    null
                } else {
                    CompletableDeferred<Unit>().also(waiters::addLast)
                }
            } ?: break
            gate.await()
        }
        return try {
            block()
        } finally {
            release { exclusive = false }
        }
    }

    /** A cancelled download must still give its permit back when the lock is busy. */
    private suspend fun release(change: () -> Unit) = withContext(NonCancellable) {
        lock.withLock {
            change()
            while (waiters.isNotEmpty()) waiters.removeFirst().complete(Unit)
        }
    }
}

/** An Instagram post is saved whole unless one of its videos is picked. Photos on their own cannot be picked. */
internal fun wholePostChoices(entries: JSONArray, url: String): List<MediaChoice> {
    val videos = (0 until entries.length()).mapNotNull { index ->
        val entry = entries.optJSONObject(index)?.takeIf { (it.optJSONArray("formats")?.length() ?: 0) > 0 } ?: return@mapNotNull null
        val position = index + 1
        MediaChoice(if (position == 1) FIRST_ITEM_ONLY else position, entry.optString("title", "Video"), url, position)
    }
    val whole = MediaChoice(1, "Whole post", url, position = null)
    return if (entries.length() > 1) listOf(whole) + videos else listOf(whole)
}

private fun resolvePlaylistEntryUrl(parentUrl: String, entry: JSONObject): String {
    val direct = entry.optString("webpage_url").takeUnless { it.isBlank() || it == "null" }
        ?: entry.optString("url").takeUnless { it.isBlank() || it == "null" }
    if (direct != null && direct.startsWith("https://", ignoreCase = true)) {
        runCatching { VideoLink.parse(direct, allowAnyHttps = true, allowPlaylists = false).url }.getOrNull()?.let { return it }
    }
    val id = entry.optString("id").takeUnless { it.isBlank() || it == "null" } ?: direct.orEmpty()
    val parentHost = runCatching { URI(parentUrl).host?.lowercase() }.getOrNull().orEmpty()
    if (id.matches(Regex("[A-Za-z0-9_-]{11}")) && hostMatches(parentHost, "youtube.com")) {
        return "https://www.youtube.com/watch?v=$id"
    }
    return ""
}

internal fun resolveDownloadedMediaFile(directory: File, job: DownloadJob): File {
    val name = stagedName(directory)
    val preferred = when {
        job.audioOnly && job.audioFormat == "m4a" -> File(directory, "$name.m4a")
        job.audioOnly -> null
        job.container == "auto" -> File(directory, "$name.webm").takeIf(File::isFile) ?: File(directory, "$name.mp4")
        else -> File(directory, "$name.${job.container}")
    }
    if (preferred != null && preferred.isFile) return preferred

    val ignoredExtensions = setOf("json", "part", "ytdl", "srt", "vtt", "jpg", "jpeg", "png", "webp", "txt")
    return directory.listFiles().orEmpty()
        // A second dot marks a stream that was never merged, such as video.f137.mp4.
        .filter { it.isFile && it.nameWithoutExtension == name && it.extension.lowercase() !in ignoredExtensions }
        .maxByOrNull { it.length() }
        ?: preferred
        ?: File(directory, if (job.audioOnly) "$name.m4a" else "$name.mp4")
}

internal fun nativeDownloadOptions(job: DownloadJob, directory: File, cookieFile: File? = null): List<String> = buildList {
    // Tunable network defaults come before optional allowlisted user flags.
    addAll(listOf("--socket-timeout", "20", "--retries", "2", "--fragment-retries", "2"))
    if (job.customArgs.isNotBlank()) {
        when (val parsed = CustomArgsPolicy.parse(job.customArgs)) {
            is CustomArgsPolicy.Result.Valid -> addAll(parsed.tokens)
            is CustomArgsPolicy.Result.Rejected -> throw CustomArgsRejectedException(parsed.reason)
        }
    }
    // SnapTok-enforced security and media contracts follow optional user flags so they cannot be overridden.
    val wholePost = savesWholePost(job)
    addAll(listOf("--no-playlist", "--match-filter", "!is_live", "--playlist-items", if (wholePost) "1:" else maxOf(1, job.itemIndex).toString()))
    // Record the photos of a mixed post, and let one failed item leave the others intact.
    if (wholePost) addAll(listOf("--ignore-no-formats-error", "--no-abort-on-error"))
    addAll(listOf("--no-mtime", "--newline", "--abort-on-unavailable-fragments", "--downloader", "native", "--max-filesize", "${job.maxSizeMb}M"))
    addAll(listOf("--write-info-json", "--no-write-playlist-metafiles"))
    if (job.audioOnly) {
        if (job.audioFormat == "original") {
            addAll(listOf("-f", "bestaudio/best"))
        } else {
            addAll(listOf("-f", "bestaudio/best", "--extract-audio", "--audio-format", "m4a"))
        }
    } else {
        val (merged, remuxed) = when (job.container) {
            // VP9 and Opus belong in WebM. Android documents no MP4 support for VP9.
            "auto" -> "webm/mp4" to "webm>webm/mp4"
            else -> job.container to job.container
        }
        addAll(listOf("-f", VideoQuality.SELECTOR, "--merge-output-format", merged, "--remux-video", remuxed))
    }
    addAll(listOf("--use-postprocessor", "SnapTokPlan:when=pre_process;" +
        if (job.audioOnly) "container=audio" else "container=${job.container};height=${job.qualityHeight}"))
    if (job.embedMetadata) {
        add("--embed-metadata")
    }
    if (job.downloadSubtitles && !job.audioOnly) {
        addAll(listOf("--write-subs", "--write-auto-subs", "--sub-langs", "en.*,en", "--sub-format", "srt/vtt"))
    }
    when {
        !job.audioOnly -> addAll(listOf("--format-sort-force", "-S", VideoQuality.sort(job.qualityHeight)))
        job.qualityHeight > 0 -> addAll(listOf("-S", "res:${job.qualityHeight}"))
    }
    cookieFile?.let { addAll(listOf("--cookies", it.absolutePath)) }
    // A post with several items gets video-001=ID, video-002=ID and so on, and a chosen item video=ID. The snaptok_plan
    // plugin gives the id. A single video keeps its plain name.
    val stem = (if (wholePost) "video%(playlist_index&-{:03d}|)s" else "video") + "%(snaptok_item|)s"
    addAll(listOf("-o", File(directory, "$stem.%(ext)s").absolutePath))
}

private val providerError = Regex("ERROR: \\[([A-Za-z]+)\\] ([A-Za-z0-9_-]+): (.+)", RegexOption.IGNORE_CASE)
private const val noVideoFormatsReport = "No video formats found!; please report this issue on  https://github.com/yt-dlp/yt-dlp/issues?q= , filling out the appropriate issue template. Confirm you are on the latest version using  yt-dlp -U"

private fun terminalProviderError(stderr: String?): MatchResult? {
    val line = stderr?.lineSequence()?.map(String::trim)?.filter { it.startsWith("ERROR:", ignoreCase = true) }?.singleOrNull()
    return line?.let(providerError::matchEntire)
}

internal fun nativeTikTokPhotoAliasId(job: DownloadJob, stderr: String?): String? {
    if (job.itemIndex != 1 || job.audioOnly) return null
    val (provider, id, reason) = terminalProviderError(stderr)?.destructured ?: return null
    if (!provider.equals("TikTok", ignoreCase = true) || !id.matches(Regex("[0-9]{6,}"))) return null
    return when (reason) {
        "Requested format is not available. Use --list-formats for a list of available formats",
        "No video formats found!", noVideoFormatsReport -> id
        else -> null
    }
}

/** The snaptok_instagram plugin says this when it got none of the items, with their number if Instagram stated it. */
private val itemsNotReturned = Regex("Instagram did not return the items of this post(?: \\(([0-9]{1,3}) expected\\))?")

/**
 * Saves the photo album that a public page shows for a post that the engine could not read. If the engine knew of more
 * items than the album has, the result is incomplete. [save] is told whether the album is whole.
 */
internal suspend fun albumInsteadOf(
    error: NativeExtractorException,
    load: suspend () -> PhotoPost?,
    save: suspend (album: PhotoPost, whole: Boolean) -> DownloadedVideo,
): DownloadedVideo {
    val withheld = itemsNotReturned.find(error.message.orEmpty())
    val album = try { load() } catch (failure: IOException) {
        currentCoroutineContext().ensureActive()
        // Signing in is what helps here, whatever the public page answered.
        throw if (withheld != null && error is CookiesPausedException) error else failure
    } ?: throw error
    val expected = withheld?.groupValues?.get(1)?.toIntOrNull() ?: 0
    val found = album.images.size
    if (found >= expected) return save(album, true)
    return save(album, false).copy(incomplete = IncompletePost(
        "$found of $expected items were saved. ${FailurePolicy.classify(error).message}", error))
}

/** A photo probe follows a definite native no-video result for a post with no selected video index. */
internal fun nativeAlbumFallback(job: DownloadJob, stderr: String?): PhotoSource? {
    if (job.itemIndex != 1) return null
    val (provider, _, reason) = terminalProviderError(stderr)?.destructured ?: return null
    return when {
        // The error names another post if this one links to it. The photo lookup only ever reads the post in the job's link.
        provider.equals("twitter", ignoreCase = true) && XPhotoPost.isUnselectedStatus(job.url) &&
            reason == "No video could be found in this tweet" -> PhotoSource.X
        provider.equals("instagram", ignoreCase = true) && InstagramPhotoPost.isSource(job.url) &&
            (reason == "There is no video in this post" || itemsNotReturned.matches(reason) ||
                reason == "No video formats found!" ||
                reason.startsWith("No video formats found!; please report this issue")) -> PhotoSource.INSTAGRAM
        else -> null
    }
}
