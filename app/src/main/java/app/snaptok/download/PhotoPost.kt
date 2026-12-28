package app.snaptok.download

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import app.snaptok.data.DownloadJob
import app.snaptok.data.ItemPlace
import app.snaptok.security.PublicNetworkGuard
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URL

open class PhotoPostException(message: String, cause: Throwable? = null) : IOException(message, cause)
internal class PhotoHttpException(val status: Int, private val source: String = "TikTok", val soundtrack: Boolean = false) :
    IOException("HTTP Error $status: $source could not deliver the requested resource.") {
    val blocked get() = status == 401 || status == 403 || status == 429 || status == 451
    fun forSoundtrack() = PhotoHttpException(status, source, soundtrack = true)
}
internal const val RETRY_WITHOUT_MUSIC_GUIDANCE = "Open Download details and choose Retry without music."
internal const val PHOTO_BROWSER_USER_AGENT =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/135.0.0.0 Safari/537.36"

internal class PhotoSoundtrackException(description: String, val retryable: Boolean = false, cause: Throwable? = null) :
    PhotoPostException("$description $RETRY_WITHOUT_MUSIC_GUIDANCE", cause)

internal class PhotoSoundtrackTimeoutException(cause: SocketTimeoutException) :
    SocketTimeoutException("The slideshow soundtrack download timed out.") {
    init { initCause(cause) }
}

/** [itemIds] holds the source id of each image, if the source gives its images ids of their own. */
data class PhotoPost(val id: String, val title: String, val creator: String, val caption: String, val images: List<List<String>>,
    val soundtrackUrls: List<String> = emptyList(), val itemIds: List<String> = emptyList())

private class PhotoPostNotIdentified(message: String) : PhotoPostException(message)
private class IncompletePhotoAlbum(val imageCount: Int, index: Int) :
    PhotoPostException("Image $index is unavailable. The album was not saved.")

internal enum class PhotoSource(val title: String, val referer: String) {
    TIKTOK("TikTok", "https://www.tiktok.com/"),
    X("X", "https://x.com/"),
    INSTAGRAM("Instagram", "https://www.instagram.com/"),
    YOUTUBE("YouTube", "https://www.youtube.com/");

    fun acceptsMedia(value: String): Boolean = when (this) {
        TIKTOK -> PhotoMetadata.mediaURL(value)
        X -> XPhotoPost.mediaUrl(value)
        INSTAGRAM -> isInstagramPhotoMedia(value)
        YOUTUBE -> YouTubePhotoPost.mediaUrl(value)
    }
}

internal fun isInstagramPhotoMedia(value: String): Boolean = runCatching {
    val uri = URI(value)
    val host = uri.host?.lowercase().orEmpty()
    uri.scheme == "https" && uri.port == -1 && uri.rawUserInfo == null && uri.rawFragment == null &&
        uri.rawPath.startsWith("/v/") && (host.endsWith(".cdninstagram.com") ||
            Regex("instagram\\.[a-z0-9-]+(?:\\.fna)?\\.fbcdn\\.net").matches(host))
}.getOrDefault(false)

object PhotoMetadata {
    private val script = Regex("<script[^>]+id=[\"']__UNIVERSAL_DATA_FOR_REHYDRATION__[\"'][^>]*>(.*?)</script>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    fun parse(html: String, expectedId: String): PhotoPost {
        val raw = script.find(html)?.groupValues?.get(1) ?: throw PhotoPostNotIdentified("TikTok did not return this photo post. It may be unavailable or temporarily restricted. Try again later.")
        val detail = JSONObject(raw).optJSONObject("__DEFAULT_SCOPE__")?.optJSONObject("webapp.video-detail")
        if (detail != null && detail.has("statusCode") && detail.optInt("statusCode", -1) != 0) {
            throw PhotoPostException("TikTok marked this post unavailable. Open the original link to check access.")
        }
        val item = detail?.optJSONObject("itemInfo")?.optJSONObject("itemStruct")
            ?: throw PhotoPostNotIdentified("TikTok did not return this photo post. Open the original link to check availability.")
        if (item.optString("id") != expectedId) throw PhotoPostNotIdentified("The source returned a different post. Nothing was saved.")
        if (item.optBoolean("privateItem") || (item.optBoolean("isContentClassified") && item.optJSONObject("video") == null)) {
            throw PhotoPostException("TikTok restricted access to this post. Open the original link to check access.")
        }
        val images = item.optJSONObject("imagePost")?.optJSONArray("images") ?: throw PhotoPostNotIdentified("The post did not contain downloadable images.")
        val urls = orderedImages(images) { it?.optJSONObject("imageURL")?.optJSONArray("urlList") }
        val caption = item.optString("desc").take(4000)
        return PhotoPost(expectedId, caption.take(100).ifBlank { "TikTok photos" }, item.optJSONObject("author")?.optString("uniqueId").orEmpty(), caption,
            urls, mediaCandidates(item.optJSONObject("music")?.opt("playUrl")))
    }
    fun parseEmbed(html: String, expectedId: String): PhotoPost {
        val script = Regex("<script[^>]+id=[\"']__FRONTITY_CONNECT_STATE__[\"'][^>]*>(.*?)</script>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
        val raw = script.find(html)?.groupValues?.get(1) ?: throw PhotoPostException("TikTok did not return this photo post. Open the original link and try again later.")
        val data = JSONObject(raw).optJSONObject("source")?.optJSONObject("data")?.optJSONObject("/embed/v2/$expectedId")?.optJSONObject("videoData")
            ?: throw PhotoPostException("The photo post is not publicly available right now.")
        val item = data.optJSONObject("itemInfos")
        if (item?.optString("id") != expectedId) throw PhotoPostException("The source returned a different post. Nothing was saved.")
        val images = data.optJSONObject("imagePostInfo")?.optJSONArray("displayImages") ?: throw PhotoPostException("No public images were returned.")
        val urls = orderedImages(images) { it?.optJSONArray("urlList") }
        val sound = data.optJSONObject("musicInfos")?.opt("playUrl")
        val caption = item.optString("text").take(4000)
        return PhotoPost(expectedId, caption.take(100).ifBlank { "TikTok photos" }, data.optJSONObject("authorInfos")?.optString("uniqueId").orEmpty(), caption, urls, mediaCandidates(sound))
    }

    private fun orderedImages(images: JSONArray, variants: (JSONObject?) -> JSONArray?): List<List<String>> {
        if (images.length() !in 1..50) throw PhotoPostException("Photo posts must contain between 1 and 50 images.")
        return (0 until images.length()).map { index ->
            mediaCandidates(variants(images.optJSONObject(index))).ifEmpty { throw IncompletePhotoAlbum(images.length(), index + 1) }
        }
    }

    private fun mediaCandidates(value: Any?): List<String> {
        val candidates = when (value) {
            is String -> sequenceOf(value)
            is JSONArray -> (0 until value.length()).asSequence().mapNotNull { value.opt(it) as? String }
            else -> emptySequence()
        }
        return candidates.filter(::mediaURL).distinct().take(4).toList()
    }
    fun mediaURL(value: String): Boolean = runCatching {
        val uri = URI(value); val host = uri.host?.lowercase().orEmpty()
        uri.scheme == "https" && uri.userInfo == null && uri.port == -1 &&
            listOf(
                "tiktokcdn.com", "tiktokcdn-us.com", "tiktokcdn-eu.com", "tiktokv.com", "tiktokw.us",
                "ttwstatic.com", "byteoversea.com", "bytefcdn-oversea.com", "ibytedtos.com", "byteimg.com", "musical.ly",
            ).any { host == it || host.endsWith(".$it") }
    }.getOrDefault(false)
}

/** Public post metadata only. No account, cookies, third-party API or profile scraping. */
class PhotoDownloader internal constructor(
    private val context: Context,
    private val resolver: (String) -> Array<InetAddress>,
    private val openConnection: (URL) -> HttpURLConnection
) {
    constructor(context: Context) : this(context, InetAddress::getAllByName, { it.openConnection() as HttpURLConnection })

    suspend fun downloadIfPhoto(job: DownloadJob, directory: File, progress: (Int) -> Unit): DownloadedVideo? =
        downloadTikTokPost(job, directory, null, progress)

    internal suspend fun downloadTikTokVideoAlias(job: DownloadJob, directory: File, expectedId: String, progress: (Int) -> Unit): DownloadedVideo? =
        downloadTikTokPost(job, directory, expectedId, progress)

    private suspend fun downloadTikTokPost(job: DownloadJob, directory: File, nativeId: String?, progress: (Int) -> Unit): DownloadedVideo? {
        val original = URI(job.url)
        val shortHost = original.host in setOf("vt.tiktok.com", "vm.tiktok.com")
        if (!shortHost && original.host !in tiktokPostHosts) return null
        val canonical = if (shortHost || original.rawPath.startsWith("/t/")) {
            resolvePhotoShortLink { resolveTikTokLink(job.url) }?.let(::URI) ?: return null
        } else original
        if (canonical.host !in tiktokPostHosts) return null
        val (kind, id) = tiktokPostPath.matchEntire(canonical.rawPath)?.destructured ?: return null
        if (nativeId == null && kind != "photo" || nativeId != null && id != nativeId) return null
        if (job.audioOnly) throw PhotoPostException("This is a photo post. Turn off Audio only and choose Images or Slideshow.")
        val page = "https://www.tiktok.com" + canonical.rawPath.replace("/photo/", "/video/")
        val post = photoIo {
            val html = readPage(page)
            val embed = "https://www.tiktok.com/embed/v2/$id"
            val primary = try {
                PhotoMetadata.parse(html, id)
            } catch (incomplete: IncompletePhotoAlbum) {
                return@photoIo PhotoMetadata.parseEmbed(readPage(embed), id).also {
                    if (it.images.size != incomplete.imageCount) throw incomplete
                }
            } catch (missing: PhotoPostNotIdentified) {
                return@photoIo if (kind == "photo") PhotoMetadata.parseEmbed(readPage(embed), id) else null
            } catch (_: JSONException) {
                return@photoIo if (kind == "photo") PhotoMetadata.parseEmbed(readPage(embed), id) else null
            }
            if (job.photoMode == "images" || !job.slideMusic || primary.soundtrackUrls.isNotEmpty()) return@photoIo primary
            // Some public pages expose the soundtrack only in the embed. Keep the original ordered photos.
            val alternate = try {
                PhotoMetadata.parseEmbed(readPage(embed), id)
            } catch (error: PhotoHttpException) {
                throw error.forSoundtrack()
            } catch (error: SocketTimeoutException) {
                throw PhotoSoundtrackTimeoutException(error)
            } catch (_: PhotoPostException) {
                null
            } catch (_: JSONException) {
                null
            }
            if (alternate?.images?.size == primary.images.size) primary.copy(soundtrackUrls = alternate.soundtrackUrls) else primary
        } ?: return null
        return downloadAlbum(job, post, directory, PhotoSource.TIKTOK, progress)
    }

    private fun readPage(address: String): String {
        val c = connection(address, page = true)
        try {
            return readPhotoPage(c, 2 * 1024 * 1024, "TikTok")
        } finally { c.disconnect() }
    }

    internal suspend fun downloadAlbum(job: DownloadJob, post: PhotoPost, directory: File, source: PhotoSource, progress: (Int) -> Unit): DownloadedVideo {
        if (job.audioOnly) throw PhotoPostException("This is a photo post. Turn off Audio only and choose Images or Slideshow.")
        if (post.images.size !in 1..50 || post.images.any { it.isEmpty() }) {
            throw PhotoPostException("The source did not provide a complete photo album.")
        }
        val soundtrack = if (job.photoMode != "images" && job.slideMusic) {
            post.soundtrackUrls.ifEmpty { throw PhotoSoundtrackException("This post has no accessible music.") }
        } else null
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Could not create photo download folder.")
        val maximum = job.maxSizeMb.toLong() * 1024 * 1024
        var used = 0L
        val images = post.images.mapIndexed { index, candidates ->
            currentCoroutineContext().ensureActive()
            val image = photoIo { downloadPhoto(candidates, directory, index + 1, maximum - used, source) }
            used += image.length()
            progress(5 + ((index + 1) * 65 / post.images.size))
            image
        }
        var slideshow: File? = null
        if (job.photoMode != "images") {
            val music = soundtrack?.let { urls ->
                File(directory, "soundtrack.audio").also { file ->
                    try {
                        photoIo { fetch(urls, file, maximum - used, source, PhotoSlideshow::verifySourceSoundtrack) }
                        used += file.length()
                    } catch (error: PhotoPostException) {
                        if (error.message == PHOTO_SIZE_LIMIT || error is PhotoSoundtrackException) throw error
                        throw PhotoSoundtrackException("The photos are available, but the music could not be downloaded.", cause = error)
                    } catch (error: PhotoHttpException) {
                        throw error.forSoundtrack()
                    } catch (error: SocketTimeoutException) {
                        throw PhotoSoundtrackTimeoutException(error)
                    } catch (error: InterruptedIOException) {
                        throw error
                    } catch (error: IOException) {
                        throw PhotoSoundtrackException("The slideshow soundtrack download was interrupted.", retryable = true, cause = error)
                    }
                }
            }
            slideshow = File(directory, "slideshow.mp4")
            PhotoSlideshow.render(context, images, music, slideshow, job.slideSeconds, job.qualityHeight, progress)
            if (used + slideshow.length() > maximum) throw PhotoPostException("The photo post and slideshow exceed the chosen size limit.")
        }
        val sourceId = "${source.title}:${post.id}"
        val outputs = mutableListOf<DownloadedVideo>()
        // An Instagram album can follow an attempt that saved only some of its photos, so both name the files alike.
        val instagram = source == PhotoSource.INSTAGRAM
        val fileTitle = post.title.takeIf { instagram }
        slideshow?.let { outputs += DownloadedVideo(it, "Slideshow · ${post.title}", post.creator, post.caption, sourceId, fileTitle = fileTitle,
            // Made from exactly these photos. One made from others may show a photo that is gone.
            place = ItemPlace(sourceId, if (post.itemIds.size == images.size) "slideshow:${post.itemIds.joinToString(",")}" else "", 0, images.size)) }
        if (job.photoMode != "slideshow") images.forEachIndexed { index, file ->
            outputs += DownloadedVideo(file, "${index + 1}/${images.size} · ${post.title}", post.creator, post.caption, sourceId, photo = true,
                position = if (instagram) index + 1 else null, fileTitle = fileTitle,
                place = ItemPlace(sourceId, post.itemIds.getOrElse(index) { "" }, index + 1, images.size))
        }
        progress(100)
        return outputs.first().copy(title = "${images.size} photos${if (slideshow != null) " · Slideshow" else ""} · ${post.title}", extraOutputs = outputs.drop(1))
    }

    /** Blocking, so call it from an interruptible IO block. */
    internal fun downloadPhoto(candidates: List<String>, directory: File, number: Int, limit: Long, source: PhotoSource): File {
        val part = File(directory, "photo-${number.toString().padStart(3, '0')}.image")
        val extension = fetch(candidates, part, minOf(40L * 1024 * 1024, limit), source) { verifyPhoto(it, number) }
        val typed = File(directory, "${part.nameWithoutExtension}.$extension")
        try {
            if (!part.renameTo(typed)) throw IOException("Could not stage the downloaded image.")
            return typed
        } finally { part.delete() }
    }

    private fun <T> fetch(urls: List<String>, file: File, limit: Long, source: PhotoSource, verify: (File) -> T): T {
        if (limit <= 0) throw PhotoPostException(PHOTO_SIZE_LIMIT)
        var failure: IOException? = null
        var transient: IOException? = null
        for (url in urls) {
            var keep = false
            try {
                val c = connection(url, page = false, source = source)
                try {
                    if (c.contentLengthLong > limit) throw PhotoPostException(PHOTO_SIZE_LIMIT)
                    c.inputStream.use { input -> file.outputStream().use { out ->
                        val buffer = ByteArray(64 * 1024); var total = 0L
                        while (true) {
                            if (Thread.currentThread().isInterrupted) throw InterruptedException()
                            val count = input.read(buffer); if (count < 0) break
                            total += count; if (total > limit) throw PhotoPostException(PHOTO_SIZE_LIMIT)
                            out.write(buffer, 0, count)
                        }
                        if (total == 0L) throw IOException("Empty ${source.title} media response")
                        if (c.contentLengthLong >= 0 && total != c.contentLengthLong) throw IOException("Incomplete ${source.title} media transfer")
                    } }
                } finally { c.disconnect() }
                val result = verify(file)
                keep = true
                return result
            } catch (error: IOException) {
                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                if (error is InterruptedIOException && error !is SocketTimeoutException) throw error
                if (error is PhotoHttpException && error.blocked) throw error
                if (error !is PhotoPostException) transient = error
                failure = error
            } finally { if (!keep) file.delete() }
        }
        throw transient ?: failure ?: PhotoPostException("The photo media could not be downloaded.")
    }

    private fun verifyPhoto(file: File, number: Int): String {
        val failed = "Image $number did not pass validation."
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0 || bounds.outWidth.toLong() * bounds.outHeight > 80_000_000) {
            throw PhotoPostException(failed)
        }
        val extension = when (bounds.outMimeType) {
            "image/jpeg" -> "jpg"
            "image/png" -> "png"
            "image/webp" -> "webp"
            else -> throw PhotoPostException("Image $number uses an unsupported format.")
        }
        // A valid header can still describe a truncated image. Decode a small sample without changing the original bytes.
        try {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setTargetSampleSize(maxOf(1, maxOf(info.size.width, info.size.height) / 512))
            }.recycle()
        } catch (_: ImageDecoder.DecodeException) { throw PhotoPostException(failed) }
        return extension
    }
    private fun resolveTikTokLink(start: String): String = request(start, page = true, source = PhotoSource.TIKTOK,
        onRedirect = { uri ->
            uri.takeIf { it.host.lowercase() in tiktokPostHosts && tiktokPostPath.matches(it.rawPath.orEmpty()) }?.toString()
        }, onSuccess = { link ->
            try { link.url.toString() } finally { link.disconnect() }
        })

    private fun connection(start: String, page: Boolean, source: PhotoSource = PhotoSource.TIKTOK): HttpURLConnection =
        request(start, page, source, onRedirect = { null }, onSuccess = { it })

    private fun <T> request(
        start: String,
        page: Boolean,
        source: PhotoSource,
        onRedirect: (URI) -> T?,
        onSuccess: (HttpURLConnection) -> T
    ): T {
        var value = start
        repeat(6) { hop ->
            val uri = URI(value); val host = uri.host?.lowercase().orEmpty()
            val valid = if (page) uri.scheme == "https" && uri.port == -1 && uri.userInfo == null && (host == "tiktok.com" || host.endsWith(".tiktok.com")) else source.acceptsMedia(value)
            if (!valid) throw PhotoPostException("The source redirected outside its supported media hosts.")
            // A validated canonical post location identifies the post without another GET to its landing page.
            if (hop > 0) onRedirect(uri)?.let { return it }
            // A supported host name can still resolve to a local address, on every hop.
            PublicNetworkGuard.requirePublicHost(host, resolver)
            val c = openConnection(URL(value))
            c.connectTimeout = 15000; c.readTimeout = 20000; c.instanceFollowRedirects = false
            val userAgent = if (source == PhotoSource.INSTAGRAM) "Mozilla/5.0" else PHOTO_BROWSER_USER_AGENT
            c.setRequestProperty("User-Agent", userAgent)
            if (!page) c.setRequestProperty("Referer", source.referer)
            val code = try { c.responseCode } catch (error: IOException) { c.disconnect(); throw error }
            if (code in 300..399) {
                val location = c.getHeaderField("Location"); c.disconnect()
                val rawLocation = location ?: throw IOException("Missing redirect")
                value = try {
                    uri.resolve(rawLocation).toString()
                } catch (_: IllegalArgumentException) {
                    throw PhotoPostException("The source returned an invalid redirect.")
                }
            } else if (code == 200) return onSuccess(c)
            else {
                c.disconnect()
                if (code in setOf(401, 403, 408, 429, 451, 500, 502, 503, 504)) throw PhotoHttpException(code, source.title)
                throw PhotoPostException("${source.title} could not deliver this post right now. Try again later.")
            }
        }
        throw PhotoPostException("The post redirected too many times.")
    }

    private companion object {
        val tiktokPostHosts = setOf("tiktok.com", "www.tiktok.com", "m.tiktok.com")
        val tiktokPostPath = Regex("/@[A-Za-z0-9_][A-Za-z0-9._-]*/(photo|video)/([0-9]{6,})/?")
    }
}

private const val PHOTO_SIZE_LIMIT = "The photo post exceeds the chosen size limit."

internal fun readPhotoPage(connection: HttpURLConnection, limit: Int, source: String): String {
    val expected = connection.contentLengthLong
    if (expected > limit) throw PhotoPostException("The $source post response was too large.")
    return connection.inputStream.use { input ->
        val body = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            val count = input.read(buffer, 0, minOf(buffer.size, limit - body.size() + 1))
            if (count < 0) break
            if (body.size() + count > limit) throw PhotoPostException("The $source post response was too large.")
            body.write(buffer, 0, count)
        }
        if (expected >= 0 && expected != body.size().toLong()) throw IOException("Incomplete $source post response.")
        body.toString(Charsets.UTF_8.name())
    }
}

internal suspend fun <T> photoIo(block: () -> T): T = try {
    runInterruptible(Dispatchers.IO, block)
} catch (error: IOException) {
    currentCoroutineContext().ensureActive()
    throw error
}

internal suspend fun resolvePhotoShortLink(resolve: () -> String): String? = try {
    runInterruptible(Dispatchers.IO, resolve)
} catch (error: IOException) {
    currentCoroutineContext().ensureActive()
    if (error is PhotoHttpException && error.blocked) throw error
    if (error is InterruptedIOException && error !is SocketTimeoutException) throw error
    null
}
