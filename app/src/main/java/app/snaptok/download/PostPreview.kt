package app.snaptok.download

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import app.snaptok.core.PostPreview
import app.snaptok.core.videoPlatform
import app.snaptok.security.PublicNetworkGuard
import app.snaptok.security.shareClient
import java.io.ByteArrayOutputStream
import java.net.URI
import java.nio.ByteBuffer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import okhttp3.Request
import org.json.JSONObject

private const val MAX_POSTER_BYTES = 2 * 1024 * 1024

/** Use a poster supplied by the inspected post, with no cookies, redirects, disk cache or third-party preview service. */
internal fun postPreview(source: String, video: JSONObject): PostPreview {
    val thumbnail = video.optString("thumbnail").takeIf { value ->
        if (value.length !in 1..4096) return@takeIf false
        val uri = runCatching { URI(value) }.getOrNull() ?: return@takeIf false
        val host = uri.host?.lowercase() ?: return@takeIf false
        if (uri.scheme != "https" || uri.rawUserInfo != null || uri.port != -1 || uri.rawFragment != null) return@takeIf false
        when (videoPlatform(source)) {
            "YouTube" -> host.endsWith(".ytimg.com") || PhotoSource.YOUTUBE.acceptsMedia(value)
            "Instagram" -> PhotoSource.INSTAGRAM.acceptsMedia(value)
            "TikTok" -> PhotoSource.TIKTOK.acceptsMedia(value)
            "X" -> host == "pbs.twimg.com"
            "Twitch" -> host.endsWith(".ttvnw.net") || host.endsWith(".twitchcdn.net")
            "Reddit" -> host == "i.redd.it" || host == "preview.redd.it"
            "Facebook" -> host.endsWith(".fbcdn.net")
            else -> false
        }
    }
    fun field(key: String) = video.optString(key).trim().takeIf { it.isNotEmpty() && it != "null" }?.take(100)
    return PostPreview(
        field("uploader") ?: field("creator") ?: field("channel"),
        video.optLong("duration").takeIf { it in 1..604_800L },
        video.optLong("filesize").takeIf { it > 0 } ?: video.optLong("filesize_approx").takeIf { it > 0 },
        thumbnail,
    )
}

internal suspend fun readPreviewImage(url: String): Bitmap? = runInterruptible(Dispatchers.IO) {
    val approved = PublicNetworkGuard.requirePublicUrl(url)
    val request = Request.Builder().url(url).header("Accept", "image/*").header("Connection", "close").build()
    val client = shareClient(request.url.host, approved)
    client.newCall(request).execute().use { response ->
        val body = response.body ?: return@use null
        if (!response.isSuccessful || body.contentType()?.type != "image" || body.contentLength() > MAX_POSTER_BYTES) return@use null
        val data = ByteArrayOutputStream()
        val stream = body.byteStream()
        val buffer = ByteArray(16 * 1024)
        while (true) {
            val count = stream.read(buffer)
            if (count < 0) break
            if (data.size() + count > MAX_POSTER_BYTES) return@use null
            data.write(buffer, 0, count)
        }
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(data.toByteArray()))) { decoder, info, _ ->
            require(info.size.width.toLong() * info.size.height <= 32_000_000L)
            decoder.setTargetSampleSize((maxOf(info.size.width, info.size.height) + 319) / 320)
        }
    }
}
