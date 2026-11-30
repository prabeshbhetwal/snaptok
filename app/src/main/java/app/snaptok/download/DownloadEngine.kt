package app.snaptok.download

import android.content.Context
import app.snaptok.data.DownloadJob
import app.snaptok.core.DownloadDiagnostics
import app.snaptok.core.VideoQuality
import app.snaptok.core.AvailableQualities
import app.snaptok.core.MediaChoice
import com.yausername.ffmpeg.FFmpeg
import java.util.UUID
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLException
import com.yausername.youtubedl_android.YoutubeDLRequest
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
    private val mutex = Mutex()
    // "Check post" only reads metadata, so it must not queue behind an hour-long download.
    private val inspectMutex = Mutex()
    override suspend fun download(job: DownloadJob, directory: File, progress: (Int) -> Unit): DownloadedVideo = mutex.withLock {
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
        } catch (error: YoutubeDLException) {
            currentCoroutineContext().ensureActive()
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
            BundledExtractor.initialize(context)
            FFmpeg.init(context)
            check(context.cacheDir.usableSpace > 16 * 1024 * 1024) { "No space left for staging" }
            check(directory.isDirectory || directory.mkdirs()) { "Could not create download folder" }
            clearPreviousNativeOutput(directory)
            val request = publicPostRequest(job.url).apply {
                addOption("--no-playlist")
                addOption("--match-filter", "!is_live")
                addOption("--playlist-items", job.itemIndex.toString())
                addOption("--no-mtime")
                addOption("--newline")
                addOption("--socket-timeout", 20)
                addOption("--retries", 2)
                addOption("--fragment-retries", 2)
                addOption("--max-filesize", "${job.maxSizeMb}M")
                addOption("--write-info-json")
                addOption("--no-write-playlist-metafiles")
                if (job.audioOnly) {
                    addOption("-f", "bestaudio/best")
                    addOption("--extract-audio")
                    addOption("--audio-format", "m4a")
                } else {
                    addOption("-f", VideoQuality.selector())
                    addOption("--merge-output-format", "mp4")
                    addOption("--remux-video", "mp4")
                }
                val quickjs = File(context.applicationInfo.nativeLibraryDir, "libqjs.so")
                if (quickjs.isFile) addOption("--js-runtimes", "quickjs:${quickjs.absolutePath}")
                VideoQuality.sort(job.qualityHeight)?.let { addOption("-S", it) }
                addOption("-o", File(directory, "video.%(ext)s").absolutePath)
            }
            val response = YoutubeDL.execute(request, job.id) { value, _, _ -> progress(value.toInt().coerceIn(0, 100)) }
            val file = File(directory, if (job.audioOnly) "video.m4a" else "video.mp4")
            val info = File(directory, "video.info.json")
            val metadata = runCatching { JSONObject(info.readText()) }.getOrNull()
            verifyNativeOutput(file, job.audioOnly, job.maxSizeMb.toLong() * 1024 * 1024, metadata, response.out)
            val title = metadata?.optString("title")?.takeUnless { it == "null" }?.take(160).orEmpty().ifBlank { "Video" }
            DownloadedVideo(file, title, metadata?.optString("uploader")?.takeUnless { it == "null" }.orEmpty().take(200), metadata?.optString("description")?.takeUnless { it == "null" }.orEmpty().take(4000),
                metadata?.let { info ->
                    val provider = info.optString("extractor_key").takeUnless { it.isBlank() || it == "null" }
                    val identity = info.optString("id").takeUnless { it.isBlank() || it == "null" }
                    if (provider != null && identity != null) "$provider:$identity" else ""
                }.orEmpty(), job.audioOnly)
        } }

    suspend fun inspect(url: String): AvailableQualities = inspectMutex.withLock {
        withTimeout(90_000L) { runInterruptible(Dispatchers.IO) {
            BundledExtractor.initialize(context)
            val request = publicPostRequest(url).apply {
                addOption("--dump-single-json")
                addOption("--skip-download")
                addOption("--no-playlist")
                addOption("--playlist-end", "50")
                addOption("--socket-timeout", 20)
                addOption("--retries", 1)
            }
            val info = JSONObject(YoutubeDL.execute(request, "inspect-${UUID.randomUUID()}", null).out)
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
        runInterruptible(Dispatchers.IO) {
            BundledExtractor.initialize(context)
            YoutubeDL.updateYoutubeDL(context, YoutubeDL.UpdateChannel.STABLE)
            YoutubeDL.versionName(context) ?: "Latest stable engine"
        }
    }
    override fun isStale() = DownloadDiagnostics.isStale(YoutubeDL.versionName(context) ?: BundledExtractor.VERSION, java.time.LocalDate.now())
    fun version(): String = YoutubeDL.versionName(context) ?: "Bundled · ${BundledExtractor.VERSION}"

    private fun publicPostRequest(url: String) = YoutubeDLRequest(url).apply {
        addOption("--ignore-config")
        addOption("--no-plugin-dirs")
        addOption("--no-allow-unplayable-formats")
    }

    private companion object { const val PHOTO_TIMEOUT_MS = 10 * 60 * 1_000L }
}

private val providerError = Regex("ERROR: \\[([A-Za-z]+)\\] ([A-Za-z0-9_-]+): (.+)", RegexOption.IGNORE_CASE)

/** A photo probe follows a definite native no-video result for a post with no selected video index. */
internal fun nativeAlbumFallback(job: DownloadJob, stderr: String?): PhotoSource? {
    if (job.itemIndex != 1 || stderr == null) return null
    val terminal = stderr.lineSequence().map(String::trim).filter { it.startsWith("ERROR:", ignoreCase = true) }.singleOrNull() ?: return null
    val (provider, id, reason) = providerError.matchEntire(terminal)?.destructured ?: return null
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
