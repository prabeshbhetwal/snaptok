package app.snaptok.download

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import app.snaptok.data.DownloadJob
import app.snaptok.data.ItemPlace
import app.snaptok.security.PublicNetworkGuard
import kotlinx.coroutines.*
import org.json.JSONException
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URL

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
        // The canonical photo page first, then the video alias TikTok also serves, then the public embed.
        val video = "https://www.tiktok.com" + canonical.rawPath.replace("/photo/", "/video/")
        val pages = if (kind == "photo") listOf("https://www.tiktok.com" + canonical.rawPath, video) else listOf(video)
        val embed = "https://www.tiktok.com/embed/v2/$id"
        val post = photoIo {
            val (primary, from) = readTikTokPost(pages, embed, id, allowEmbed = kind == "photo") ?: return@photoIo null
            if (job.photoMode == "images" || !job.slideMusic || primary.soundtrackUrls.isNotEmpty()) return@photoIo primary
            // Some public layouts expose the soundtrack only elsewhere. Keep the original ordered photos.
            // Earlier pages were already read while looking for the first complete album.
            for (address in (pages + embed).dropWhile { it != from }.drop(1)) {
                val alternate = try {
                    if (address == embed) PhotoMetadata.parseEmbed(readPage(address), id) else PhotoMetadata.parse(readPage(address), id)
                } catch (error: PhotoHttpException) {
                    throw error.forSoundtrack()
                } catch (error: SocketTimeoutException) {
                    throw PhotoSoundtrackTimeoutException(error)
                } catch (_: PhotoPostException) {
                    continue
                } catch (_: JSONException) {
                    continue
                }
                if (alternate.images.size == primary.images.size && alternate.soundtrackUrls.isNotEmpty()) {
                    return@photoIo primary.copy(soundtrackUrls = alternate.soundtrackUrls)
                }
            }
            primary
        } ?: return null
        return downloadAlbum(job, post, directory, PhotoSource.TIKTOK, progress)
    }

    /** The first complete album of the exact post, and the address it came from. A partial album is never replaced by a different count. */
    private fun readTikTokPost(pages: List<String>, embed: String, id: String, allowEmbed: Boolean): Pair<PhotoPost, String>? {
        var incomplete: IncompletePhotoAlbum? = null
        for (page in pages) {
            val post = try {
                PhotoMetadata.parse(readPage(page), id)
            } catch (error: IncompletePhotoAlbum) {
                if (incomplete == null) incomplete = error
                continue
            } catch (_: PhotoPostNotIdentified) {
                continue
            } catch (_: JSONException) {
                continue
            }
            if (incomplete == null || post.images.size == incomplete.imageCount) return post to page
        }
        if (incomplete == null && !allowEmbed) return null
        val post = PhotoMetadata.parseEmbed(readPage(embed), id)
        if (incomplete != null && post.images.size != incomplete.imageCount) throw incomplete
        return post to embed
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
            throw PhotoPostException("${source.title} did not provide every photo in this post, so nothing was saved. Open the original post to check it, then try again later.")
        }
        val soundtrack = if (job.photoMode != "images" && job.slideMusic) {
            // Music the source does not offer is never replaced or dropped silently. The person chooses a silent slideshow.
            post.soundtrackUrls.ifEmpty { throw PhotoSoundtrackException(missingSoundtrack(source)) }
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
                // One public layout may be gone while another address for the same post still answers.
                if (page && code in setOf(404, 410)) throw PhotoPostNotIdentified("TikTok did not return this photo post. It may have been removed or made private. Open the original link to check it.")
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

internal fun missingSoundtrack(source: PhotoSource) = when (source) {
    PhotoSource.TIKTOK -> "TikTok did not make this post's music publicly available, so the photos were not saved as a slideshow with music."
    else -> "${source.title} photo posts have no music to add, so the photos were not saved as a slideshow with music."
}
