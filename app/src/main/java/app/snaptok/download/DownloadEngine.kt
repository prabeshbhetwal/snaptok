package app.snaptok.download

import android.content.Context
import app.snaptok.data.DownloadJob
import app.snaptok.core.DownloadDiagnostics
import app.snaptok.core.VideoQuality
import app.snaptok.core.AvailableQualities
import app.snaptok.core.MediaChoice
import app.snaptok.core.PublicPreviewPolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.io.File
import java.net.URI

/** Native extraction stays behind this boundary so the provider can be replaced. */
interface DownloadEngine {
    suspend fun download(job: DownloadJob, directory: File, progress: (Int) -> Unit): DownloadedVideo
    /** True when the extractor is old enough that updating it is a likely cure for extraction failures. */
    fun isStale(): Boolean = false
}
data class DownloadedVideo(val file: File, val title: String, val creator: String = "", val caption: String = "", val sourceId: String = "", val audioOnly: Boolean = false,
    val photo: Boolean = false, val extraOutputs: List<DownloadedVideo> = emptyList()) {
    val mimeType: String get() = if (photo) when (file.extension) { "png" -> "image/png"; "webp" -> "image/webp"; else -> "image/jpeg" } else if (audioOnly) "audio/mp4" else "video/mp4"
    val extension: String get() = if (photo) file.extension else if (audioOnly) "m4a" else "mp4"
}

class YtDlpEngine(private val context: Context) : DownloadEngine {
    private val extractor = NativeExtractor(context)
    private val mutex = Mutex()
    // Video format inspection only reads metadata, so it must not queue behind an hour-long download.
    private val inspectMutex = Mutex()
    override suspend fun download(job: DownloadJob, directory: File, progress: (Int) -> Unit): DownloadedVideo = mutex.withLock {
        PublicPreviewPolicy.requireDirectLinksEnabled()
        val photoDownloader = PhotoDownloader(context)
        val explicitSource = when {
            XPhotoPost.isExplicit(job.url) -> PhotoSource.X
            job.url.startsWith("https://www.youtube.com/post/") -> PhotoSource.YOUTUBE
            else -> null
        }
        if (explicitSource != null) {
            return@withLock downloadSocialAlbum(photoDownloader, explicitSource, job, directory, progress)
                ?: throw PhotoPostException("${explicitSource.title} did not return a complete photo post for this link.")
        }
        withTimeout(PHOTO_TIMEOUT_MS) { photoDownloader.downloadIfPhoto(job, directory, progress) }?.let { return@withLock it }
        try {
            downloadStandard(job, directory, progress)
        } catch (error: NativeExtractorException) {
            currentCoroutineContext().ensureActive()
            nativeTikTokPhotoAliasId(job, error.message)?.let { id ->
                return@withLock withTimeout(PHOTO_TIMEOUT_MS) {
                    photoDownloader.downloadTikTokVideoAlias(job, directory, id, progress)
                } ?: throw error
            }
            val source = nativeAlbumFallback(job, error.message) ?: throw error
            downloadSocialAlbum(photoDownloader, source, job, directory, progress) ?: throw error
        }
    }

    private suspend fun downloadSocialAlbum(
        downloader: PhotoDownloader,
        source: PhotoSource,
        job: DownloadJob,
        directory: File,
        progress: (Int) -> Unit,
    ): DownloadedVideo? = withTimeout(PHOTO_TIMEOUT_MS) {
        val album = when (source) {
            PhotoSource.X -> XPhotoPost.load(job.url)
            PhotoSource.INSTAGRAM -> InstagramPhotoPost.load(job.url)
            PhotoSource.YOUTUBE -> YouTubePhotoPost.load(job.url)
            PhotoSource.TIKTOK -> error("TikTok albums use the dedicated photo route")
        }
        album?.let { downloader.downloadAlbum(job, it, directory, source, progress) }
    }

    private suspend fun downloadStandard(job: DownloadJob, directory: File, progress: (Int) -> Unit): DownloadedVideo =
        withTimeout(60 * 60 * 1000L) { runInterruptible(Dispatchers.IO) {
            @Suppress("UsableSpace")
            val freeBytes = context.cacheDir.usableSpace
            check(freeBytes > 16 * 1024 * 1024) { "No space left for staging" }
            check(directory.isDirectory || directory.mkdirs()) { "Could not create download folder" }
            clearPreviousNativeOutput(directory)
            val request = nativeDownloadOptions(job, directory) + listOf("--", job.url)
            val output = extractor.execute(request, progress)
            val file = File(directory, if (job.audioOnly) "video.m4a" else "video.mp4")
            val info = File(directory, "video.info.json")
            val metadata = runCatching { JSONObject(info.readText()) }.getOrNull()
            verifyNativeOutput(file, job.audioOnly, job.maxSizeMb.toLong() * 1024 * 1024, metadata, output)
            val title = metadata?.optString("title")?.takeUnless { it == "null" }?.take(160).orEmpty().ifBlank { "Video" }
            DownloadedVideo(file, title, metadata?.optString("uploader")?.takeUnless { it == "null" }.orEmpty().take(200), metadata?.optString("description")?.takeUnless { it == "null" }.orEmpty().take(4000),
                metadata?.let { info ->
                    val provider = info.optString("extractor_key").takeUnless { it.isBlank() || it == "null" }
                    val identity = info.optString("id").takeUnless { it.isBlank() || it == "null" }
                    if (provider != null && identity != null) "$provider:$identity" else ""
                }.orEmpty(), job.audioOnly)
        } }

    suspend fun inspect(url: String): AvailableQualities = inspectMutex.withLock {
        PublicPreviewPolicy.requireDirectLinksEnabled()
        withTimeout(90_000L) { runInterruptible(Dispatchers.IO) {
            val request = listOf(
                "--dump-single-json", "--skip-download", "--no-playlist", "--playlist-end", "50",
                "--socket-timeout", "20", "--retries", "1", "--", url,
            )
            val info = JSONObject(extractor.execute(request))
            val video = info.optJSONArray("entries")?.optJSONObject(0) ?: info
            val formats = video.optJSONArray("formats")
            val available = (0 until (formats?.length() ?: 0)).map { index ->
                val format = formats!!.getJSONObject(index)
                VideoQuality.format(format.optString("ext"), format.optInt("height"), format.optInt("width"),
                    format.optString("vcodec").takeIf { it.isNotBlank() && it != "null" },
                    format.optString("acodec").takeIf { it.isNotBlank() && it != "null" })
            }
            val entries = info.optJSONArray("entries")
            val choices = if (entries == null) listOf(MediaChoice(1, video.optString("title", "Video"))) else
                (0 until entries.length()).mapNotNull { i -> entries.optJSONObject(i)?.let { MediaChoice(i + 1, it.optString("title", "Video ${i + 1}")) } }
            AvailableQualities(url, video.optString("title", "Video"), VideoQuality.heights(available), choices)
        } }
    }

    suspend fun update(): String = mutex.withLock {
        PublicPreviewPolicy.requireDirectLinksEnabled()
        inspectMutex.withLock {
            withTimeout(120_000L) { runInterruptible(Dispatchers.IO) { extractor.update() } }
        }
    }
    override fun isStale() = DownloadDiagnostics.isStale(extractor.version(), java.time.LocalDate.now())
    fun version(): String = extractor.version().let { if (it == BundledExtractor.VERSION) "Bundled · $it" else it }

    private companion object { const val PHOTO_TIMEOUT_MS = 10 * 60 * 1_000L }
}

internal fun nativeDownloadOptions(job: DownloadJob, directory: File): List<String> = buildList {
    addAll(listOf("--no-playlist", "--match-filter", "!is_live", "--playlist-items", job.itemIndex.toString()))
    addAll(listOf("--no-mtime", "--newline", "--socket-timeout", "20", "--retries", "2", "--fragment-retries", "2"))
    addAll(listOf("--abort-on-unavailable-fragments", "--downloader", "native", "--max-filesize", "${job.maxSizeMb}M"))
    addAll(listOf("--write-info-json", "--no-write-playlist-metafiles"))
    if (job.audioOnly) {
        addAll(listOf("-f", "bestaudio/best", "--extract-audio", "--audio-format", "m4a"))
    } else {
        addAll(listOf("-f", VideoQuality.selector(), "--merge-output-format", "mp4", "--remux-video", "mp4"))
    }
    VideoQuality.sort(job.qualityHeight)?.let { addAll(listOf("-S", it)) }
    addAll(listOf("-o", File(directory, "video.%(ext)s").absolutePath))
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

/** A photo probe follows a definite native no-video result for a post with no selected video index. */
internal fun nativeAlbumFallback(job: DownloadJob, stderr: String?): PhotoSource? {
    if (job.itemIndex != 1) return null
    val (provider, id, reason) = terminalProviderError(stderr)?.destructured ?: return null
    return when {
        provider.equals("twitter", ignoreCase = true) && XPhotoPost.isUnselectedStatus(job.url) &&
            id == URI.create(job.url).rawPath.trimEnd('/').substringAfterLast('/') &&
            reason == "No video could be found in this tweet" -> PhotoSource.X
        provider.equals("instagram", ignoreCase = true) && InstagramPhotoPost.isSource(job.url) &&
            (reason == "There is no video in this post" || reason == "No video formats found!" ||
                reason.startsWith("No video formats found!; please report this issue")) -> PhotoSource.INSTAGRAM
        else -> null
    }
}
