package app.snaptok.core

import app.snaptok.download.CookiesPausedException
import app.snaptok.download.NativeExtractorException
import app.snaptok.download.PhotoHttpException
import app.snaptok.download.PhotoSoundtrackException
import app.snaptok.download.PhotoSoundtrackTimeoutException
import app.snaptok.download.RETRY_WITHOUT_MUSIC_GUIDANCE
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException

class FailurePolicyTest {
    @Test fun rateLimitsAndAccessBlocksDoNotRetryOrSuggestUpdating() {
        listOf("HTTP Error 429", "anonymous rate-limit reached", "HTTP 403 Forbidden", "captcha required").forEach {
            val failure = FailurePolicy.classify(IOException(it))
            assertFalse(failure.retryable)
            assertFalse(failure.message.contains("updating"))
        }
    }
    @Test fun statusDigitsInsidePostIdsDoNotLookLikeBlocks() {
        listOf("ERROR: [TikTok] 7312403555123456789: Connection reset", "ERROR: [TikTok] 7312429555123456789: Unable to download webpage").forEach {
            assertTrue(it, FailurePolicy.classify(IOException(it)).retryable)
        }
        assertFalse(FailurePolicy.classify(IOException("ERROR: [TikTok] 123: HTTP Error 403: Forbidden")).retryable)
        assertFalse(FailurePolicy.classify(IOException("ERROR: [TikTok] 123: HTTP Error 429: Too Many Requests")).retryable)
    }
    @Test fun temporaryHttpFailuresRetryEvenWhenTheSourceSaysUnavailable() {
        listOf(
            "HTTP Error 408: Request Timeout",
            "HTTP 500: Internal Server Error",
            "HTTP Error: 502 Bad Gateway",
            "HTTP Error 503: Service Unavailable",
            "HTTP 504: Gateway Timeout"
        ).forEach { status ->
            val failure = FailurePolicy.classify(IOException("Unable to download webpage: $status"))
            assertTrue(status, FailurePolicy.shouldRetry(failure, 0))
            assertTrue(failure.message.contains("temporarily unavailable"))
        }
        assertFalse(FailurePolicy.classify(IOException("Post 7312503555123456789 is unavailable")).retryable)
    }
    @Test fun accessDenialsStillStopRetriesAfterATemporaryHttpWarning() {
        listOf("HTTP Error 403: Forbidden", "HTTP Error 429: Too Many Requests", "Video is private", "Login required", "This video is unavailable").forEach { error ->
            val failure = FailurePolicy.classify(IOException("WARNING: HTTP Error 503: Service Unavailable\nERROR: $error"))
            assertFalse(error, failure.retryable)
        }
        val failure = FailurePolicy.classify(IOException("WARNING: HTTP Error 403: Forbidden\nERROR: HTTP Error 503: Service Unavailable"))
        assertTrue(failure.retryable)
    }
    @Test fun sourceBotCheckPromptsOpeningTheOriginalPostEvenWithPausedCookies() {
        val error = NativeExtractorException("ERROR: Sign in to confirm you're not a bot")
        for (failure in listOf(error, CookiesPausedException(error)).map { FailurePolicy.classify(it) }) {
            assertFalse(failure.retryable)
            assertTrue(failure.message.startsWith("The source blocked this request."))
            assertTrue(failure.message.contains("bot check may prevent saving"))
            assertTrue(failure.message.contains("open the original post"))
        }
    }
    @Test fun unsupportedLinksAndIncidentalWordsDoNotPromptSignIn() {
        listOf(
            IOException("Unsupported URL: https://example.org/accounts/login/"),
            IllegalArgumentException("https://example.org/authentication"),
            IOException("HTTP 403: catalog index"),
            IOException("DRM-protected video"),
        ).forEach { assertFalse(FailurePolicy.classify(it).message.contains("Cookies Vault")) }
    }

    @Test fun pausedCookiesDoNotOverrideAnExplicitSourceOutage() {
        val error = NativeExtractorException(
            "ERROR: [Instagram] Requested content is not available, rate-limit reached or login required.\n" +
                "ERROR: HTTP Error 503: Service Unavailable",
        )
        assertTrue(FailurePolicy.classify(error).retryable)
        val failure = FailurePolicy.classify(CookiesPausedException(error))
        assertTrue(FailurePolicy.shouldRetry(failure, 0))
        assertTrue(failure.message.startsWith("The source is temporarily unavailable."))
    }
    @Test fun loginRequirementsOfferCookiesVaultAndExplainWhenItWasPaused() {
        val error = NativeExtractorException("ERROR: Sign in to confirm your age")
        val failure = FailurePolicy.classify(error)
        assertFalse(failure.retryable)
        assertTrue(failure.message.contains("Cookies Vault"))

        val paused = FailurePolicy.classify(CookiesPausedException(error))
        assertFalse(paused.retryable)
        assertTrue(paused.message.contains("Cookies Vault is paused"))
        assertTrue(paused.message.contains("Turn on Use cookies with downloads"))
    }
    @Test fun unsupportedAudioMergeHasClearPermanentFailure() {
        val failure = FailurePolicy.classify(IllegalStateException("Separate audio track requires merging"))
        assertFalse(failure.retryable)
        assertTrue(failure.message.contains("sound"))
    }
    @Test fun soundtrackHttpFailuresRetainProviderCooldownsAndOfferLocalRecovery() {
        val limited = FailurePolicy.classify(PhotoHttpException(429).forSoundtrack())
        assertFalse(limited.retryable)
        assertTrue(limited.message.contains("Wait a while"))
        assertTrue(limited.message.endsWith(RETRY_WITHOUT_MUSIC_GUIDANCE))

        val blocked = FailurePolicy.classify(PhotoHttpException(403).forSoundtrack())
        assertFalse(blocked.retryable)
        assertTrue(blocked.message.contains("blocked"))
        assertTrue(blocked.message.endsWith(RETRY_WITHOUT_MUSIC_GUIDANCE))

        val unavailable = FailurePolicy.classify(PhotoHttpException(503).forSoundtrack())
        assertTrue(FailurePolicy.shouldRetry(unavailable, 0))
        assertFalse(FailurePolicy.shouldRetry(unavailable, 2))
        assertTrue(unavailable.message.endsWith(RETRY_WITHOUT_MUSIC_GUIDANCE))
        assertFalse(FailurePolicy.classify(PhotoHttpException(403)).message.contains(RETRY_WITHOUT_MUSIC_GUIDANCE))
        assertFalse(FailurePolicy.classify(PhotoHttpException(503)).message.contains(RETRY_WITHOUT_MUSIC_GUIDANCE))
    }

    @Test fun soundtrackTransferFailuresKeepStorageAndRequestDetailsSeparate() {
        val timeout = PhotoSoundtrackTimeoutException(SocketTimeoutException("signed-url-token"))
        val timeoutFailure = FailurePolicy.classify(timeout)
        assertTrue(timeoutFailure.retryable)
        assertTrue(timeoutFailure.message.endsWith(RETRY_WITHOUT_MUSIC_GUIDANCE))
        assertFalse(timeoutFailure.message.contains("signed-url-token"))

        val storage = PhotoSoundtrackException("The slideshow soundtrack download was interrupted.", retryable = true,
            cause = IOException("ENOSPC: no space left"))
        val storageFailure = FailurePolicy.classify(storage)
        assertFalse(storageFailure.retryable)
        assertTrue(storageFailure.message.contains("free storage"))
        assertFalse(storageFailure.message.contains(RETRY_WITHOUT_MUSIC_GUIDANCE))
    }
    @Test fun networkRetriesAreBounded() {
        val failure = FailurePolicy.classify(IOException("Connection reset"))
        assertTrue(FailurePolicy.shouldRetry(failure, 0))
        assertTrue(FailurePolicy.shouldRetry(failure, 1))
        assertFalse(FailurePolicy.shouldRetry(failure, 2))
    }
    @Test fun permanentFailuresDoNotRetry() {
        listOf("Video is private", "Video not available", "Requested format is not available", "No space left on device").forEach {
            assertFalse(FailurePolicy.shouldRetry(FailurePolicy.classify(IOException(it)), 0))
        }
    }
    @Test fun protectedOrVideoLessPostsFailWithoutPointlessRetries() {
        listOf("This tweet is protected", "Sign in to view this post", "No video could be found in this tweet").forEach {
            assertFalse(FailurePolicy.classify(IOException(it)).retryable)
        }
    }
    @Test fun anXPostWithoutAVideoSaysThatItsPhotosWereNotShownAndNeverSuggestsSigningIn() {
        val stderr = "ERROR: [twitter] 2051361508181856362: No video could be found in this tweet"
        for (error in listOf(NativeExtractorException(stderr), CookiesPausedException(NativeExtractorException(stderr)))) {
            val failure = FailurePolicy.classify(error)
            assertFalse(failure.retryable)
            assertTrue(failure.message, failure.message.startsWith("This post does not contain a downloadable video. If it has photos,"))
            for (advice in listOf("sign in", "login", "cookies", "updat")) assertFalse(advice, failure.message.contains(advice, ignoreCase = true))
        }
    }
    @Test fun extractorErrorsGiveActionableAdviceWithoutLeakingRawLogs() {
        val failure = FailurePolicy.classify(IOException("Unable to extract webpage https://vm.tiktok.com/private-token"))
        assertTrue(failure.retryable)
        assertTrue(failure.message.contains("updating"))
        assertFalse(failure.message.contains("private-token"))
    }

    @Test fun securityVaultTlsAndCustomArgErrorsNeverTriggerPointlessRetries() {
        val ssrf = FailurePolicy.classify(app.snaptok.security.PublicNetworkBlockedException("Blocked 127.0.0.1"))
        assertFalse(ssrf.retryable)
        assertTrue(ssrf.message.contains("blocked for security"))

        val flags = FailurePolicy.classify(app.snaptok.download.CustomArgsRejectedException("Bad flag"))
        assertFalse(flags.retryable)
        assertTrue(flags.message.contains("Custom extractor flags"))

        val keyInvalid = FailurePolicy.classify(app.snaptok.security.CookieVaultKeyInvalidatedException("Key reset"))
        assertFalse(keyInvalid.retryable)
        assertTrue(keyInvalid.message.contains("Cookies Vault"))

        val tls = FailurePolicy.classify(javax.net.ssl.SSLHandshakeException("CERTIFICATE_VERIFY_FAILED"))
        assertFalse(tls.retryable)
        assertTrue(tls.message.contains("HTTPS connection"))

        val ageGate = FailurePolicy.classify(IOException("ERROR: Sign in to confirm your age"))
        assertFalse(ageGate.retryable)
        assertTrue(ageGate.message.contains("requires login"))
    }
}
