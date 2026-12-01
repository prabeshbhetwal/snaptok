package app.snaptok.download

import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.fail
import org.junit.Test

class PhotoShortLinkTest {
    @Test fun timedOutProbeLetsVideoExtractionTryTheLink() = runBlocking {
        assertNull(resolvePhotoShortLink { throw SocketTimeoutException("Read timed out") })
    }

    @Test fun failedProbeLetsVideoExtractionTryTheLink() = runBlocking {
        assertNull(resolvePhotoShortLink { throw PhotoPostException("TikTok could not deliver this post (503).") })
    }

    @Test fun successfulProbePreservesThePhotoUrl() = runBlocking {
        val photo = "https://www.tiktok.com/@creator/photo/123456789"
        assertEquals(photo, resolvePhotoShortLink { photo })
    }

    @Test fun interruptedProbePropagatesTheInterruption() {
        assertThrows(InterruptedIOException::class.java) {
            runBlocking { resolvePhotoShortLink { throw InterruptedIOException("Probe interrupted") } }
        }
    }

    @Test fun blockedProbeKeepsTheResponseWithoutTryingAnotherExtractor() {
        for (status in listOf(401, 403, 429, 451)) {
            val error = assertThrows(PhotoHttpException::class.java) {
                runBlocking { resolvePhotoShortLink { throw PhotoHttpException(status) } }
            }
            assertEquals(status, error.status)
            assertEquals(false, app.snaptok.core.FailurePolicy.classify(error).retryable)
        }
    }

    @Test fun cancelledProbeDoesNotReturnAFallback() = runBlocking {
        for (error in listOf(SocketTimeoutException("Read timed out"), InterruptedIOException("Read interrupted"))) {
            val started = CompletableDeferred<Unit>()
            val release = CountDownLatch(1)
            val probe = launch(Dispatchers.IO) {
                resolvePhotoShortLink {
                    started.complete(Unit)
                    try {
                        release.await()
                    } catch (_: InterruptedException) {
                        throw error
                    }
                    error("Probe ended without interruption")
                }
                fail("A cancelled probe must not continue to extraction")
            }
            try {
                withTimeout(5_000) {
                    started.await()
                    probe.cancelAndJoin()
                }
            } finally {
                release.countDown()
            }
        }
    }
}
