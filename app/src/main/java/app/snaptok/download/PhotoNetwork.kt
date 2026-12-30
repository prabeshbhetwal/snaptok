package app.snaptok.download

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import java.io.IOException
import java.io.InterruptedIOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException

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
