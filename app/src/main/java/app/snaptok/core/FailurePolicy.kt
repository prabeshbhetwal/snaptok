package app.snaptok.core

import app.snaptok.download.CookiesPausedException
import app.snaptok.download.CustomArgsRejectedException
import app.snaptok.download.PhotoHttpException
import app.snaptok.download.PhotoSoundtrackException
import app.snaptok.download.PhotoSoundtrackTimeoutException
import app.snaptok.download.RETRY_WITHOUT_MUSIC_GUIDANCE
import app.snaptok.security.CookieVaultCorruptedException
import app.snaptok.security.CookieVaultKeyInvalidatedException
import app.snaptok.security.PublicNetworkBlockedException
import java.io.FileNotFoundException
import java.security.cert.CertPathValidatorException
import javax.net.ssl.SSLException

data class DownloadFailure(val message: String, val retryable: Boolean)

object FailurePolicy {
    const val MAX_ATTEMPTS = 3
    private const val UNAVAILABLE_POST = "This video is private, removed or unavailable. Open the original post to check availability."
    private const val STORAGE_FAILURE = "Could not save the video. Check free storage, then retry."
    /** Match only real HTTP status text; bare digits also occur inside 19-digit post IDs. */
    private val httpStatusPattern = Regex("""\bhttp(?: error)?(?::[ \t]*|[ \t]+)([0-9]{3})\b""")
    private val temporaryHttpStatuses = setOf(408, 500, 502, 503, 504)
    private val signInText = Regex("""\b(?:sign in|log in|login|authentication|protected)\b""")
    private val unsupported = DownloadFailure("This post has no supported video or photo album. Live streams and inaccessible posts are not supported.", false)

    fun classify(error: Throwable, engineStale: Boolean = false): DownloadFailure {
        val message = error.message.orEmpty().lowercase()
        // The extractor returns stderr, including warnings from requests it may already have recovered from.
        val text = message.lineSequence()
            .filterNot { it.trimStart().startsWith("warning:") }
            .joinToString("\n")
            .ifBlank { message }
        val httpStatuses = httpStatusPattern.findAll(text).map { it.groupValues[1].toInt() }.toSet()
        val outage = 401 !in httpStatuses && 403 !in httpStatuses && httpStatuses.any { it in temporaryHttpStatuses }
        return when {
            error is app.snaptok.download.AudioOnlySourceException -> DownloadFailure(requireNotNull(error.message), false)
            error is ShareLinkException ->
                DownloadFailure("Instagram could not resolve this share link. Open the post and copy its direct link.", error.retryable)
            error is app.snaptok.download.StalledEngineException ->
                DownloadFailure("The download stopped making progress. Check your connection and retry.", true)
            error is PublicNetworkBlockedException ||
                "blocked a connection to a local or private network address" in text ->
                DownloadFailure("Local and private network addresses are blocked for security.", false)
            error is CustomArgsRejectedException ->
                DownloadFailure("Custom extractor flags were rejected for safety. Update or clear them in Advanced settings.", false)
            error is CookieVaultKeyInvalidatedException ->
                DownloadFailure("The Cookies Vault encryption key was reset by Android. Open Cookies Vault to clear and re-import your cookies.", false)
            error is CookieVaultCorruptedException ||
                "no cookies are stored in the cookies vault" in text ||
                "encrypted cookie vault" in text ->
                DownloadFailure("The Cookies Vault could not be read. Open Cookies Vault to re-import your cookies.", false)
            error is SSLException || error is CertPathValidatorException ||
                error.cause is SSLException || error.cause is CertPathValidatorException ||
                "certificate_verify_failed" in text || "sslcertverificationerror" in text ->
                DownloadFailure("A secure HTTPS connection could not be verified. Check your device clock and network, then retry.", false)
            error is app.snaptok.download.MediaVerificationException -> DownloadFailure("The downloaded file could not be verified. SnapTok needs a fresh copy from the source.", true)
            error is PhotoSoundtrackException -> {
                if (error.cause?.let { storageFailure(it, it.message.orEmpty().lowercase()) } == true) DownloadFailure(STORAGE_FAILURE, false)
                else DownloadFailure(error.message ?: RETRY_WITHOUT_MUSIC_GUIDANCE, error.retryable)
            }
            error is PhotoSoundtrackTimeoutException -> soundtrackFailure("The slideshow soundtrack download timed out.", retryable = true)
            error is PhotoHttpException && error.soundtrack -> when (error.status) {
                401, 451 -> soundtrackFailure("The source restricted access to the soundtrack.", retryable = false)
                403 -> soundtrackFailure("The source blocked the soundtrack request.", retryable = false)
                429 -> soundtrackFailure("The source is limiting soundtrack requests. Wait a while before requesting the soundtrack again.", retryable = false)
                in temporaryHttpStatuses -> soundtrackFailure("The source is temporarily unavailable for this soundtrack.", retryable = true)
                else -> soundtrackFailure("The slideshow soundtrack could not be downloaded.", retryable = false)
            }
            error is PhotoHttpException && error.status == 401 ->
                DownloadFailure("This post requires login or is not publicly accessible. Sign in with Cookies Vault or open the original post.", false)
            error is PhotoHttpException && error.status == 451 ->
                DownloadFailure("The source restricted access to this post. Open the original post to check availability.", false)
            error is app.snaptok.download.PhotoPostException -> DownloadFailure(error.message ?: "This photo post could not be saved.", false)
            "live streams are not supported" in text -> DownloadFailure("Live streams cannot be saved. Try again after the stream has ended.", false)
            "no downloadable media returned" in text -> DownloadFailure("No supported media was returned. The post may be live, unavailable or above the file size limit.", false)
            "size limit" in text -> DownloadFailure("The media exceeds your file size limit. Increase the limit in Settings, then choose Retry with current defaults from the video menu.", false)
            "audio verification" in text -> DownloadFailure("The source audio could not be saved correctly. Try another format or update download support.", false)
            error is app.snaptok.download.DestinationUnavailableException -> DownloadFailure(error.message ?: "Choose a writable destination folder.", false)
            storageFailure(error, text) -> DownloadFailure(STORAGE_FAILURE, false)
            error is SecurityException -> DownloadFailure("Storage access was denied. Open SnapTok and retry.", false)
            "separate audio track" in text ->
                DownloadFailure("This video’s audio and video tracks could not be combined with sound. Try another format or open the original post.", false)
            "unsupported url" in text || error is IllegalArgumentException || "drm protected" in text || "drm-protected" in text -> unsupported
            // One source reports "rate-limit reached or login required" for both; with cookies paused, sign-in is the part to fix.
            // That applies to its own line only, so a separate rate limit still counts.
            429 in httpStatuses || "too many requests" in text || text.lineSequence().any { line ->
                ("rate-limit" in line || "rate limit" in line) && !((error is CookiesPausedException || outage) && "or login required" in line)
            } ->
                DownloadFailure("The source is limiting requests. Wait a while before retrying, or open the original post.", false)
            "captcha" in text || "not a bot" in text || "bot check" in text || "bot-check" in text ->
                DownloadFailure("The source blocked this request. Its bot check may prevent saving. Wait before retrying or open the original post.", false)
            outage ->
                DownloadFailure("The source is temporarily unavailable. Try again later.", true)
            error is CookiesPausedException && (signInRequired(text, httpStatuses) || privateMedia(text) || itemsWithheld(text)) ->
                DownloadFailure("This post requires login or is not publicly accessible. Cookies Vault is paused, so this download ran without your sign-in cookies. Turn on Use cookies with downloads, then retry.", false)
            itemsWithheld(text) ->
                DownloadFailure("Instagram did not return the items of this post. Try again later, or open the original post to check it.", true)
            signInRequired(text, httpStatuses) ->
                DownloadFailure("This post requires login or is not publicly accessible. Open the original post to check access, or use Cookies Vault if the source requires sign-in.", false)
            403 in httpStatuses ->
                DownloadFailure("The source blocked this request. Open the original post to check access, then try again later.", false)
            "requested format" in text -> unsupported
            // SnapTok has looked for photos by now, which it does without cookies. Signing in would not show them.
            "no video could be found in this tweet" in text ->
                DownloadFailure("This post does not contain a downloadable video. If it has photos, X did not show them to SnapTok. Open the original post to check it.", false)
            "no video" in text -> DownloadFailure("This post does not contain a downloadable video.", false)
            privateMedia(text) ->
                DownloadFailure(UNAVAILABLE_POST, false)
            "not available" in text || "unavailable" in text || "removed" in text ->
                DownloadFailure(UNAVAILABLE_POST, false)
            "extract" in text || "webpage" in text ->
                DownloadFailure("The source could not provide the video. Try updating the download engine in SnapTok, then retry." +
                    if (engineStale) " The engine is more than ${DownloadDiagnostics.STALE_DAYS} days old, so an update is likely to help." else "", true)
            else -> DownloadFailure("The download was interrupted. Check your connection and retry.", true)
        }
    }
    fun shouldRetry(failure: DownloadFailure, previousAttempts: Int) =
        failure.retryable && previousAttempts < MAX_ATTEMPTS - 1

    private fun signInRequired(text: String, httpStatuses: Set<Int>) =
        signInText.containsMatchIn(text) ||
            "confirm your age" in text || "age-restricted" in text ||
            "cookies are no longer valid" in text || "members-only" in text || 401 in httpStatuses

    private fun privateMedia(text: String) =
        "video is private" in text || "private video" in text || "private account" in text

    private fun itemsWithheld(text: String) = "did not return the items of this post" in text

    private fun storageFailure(error: Throwable, text: String) = error is FileNotFoundException || "no space left" in text || "enospc" in text

    private fun soundtrackFailure(description: String, retryable: Boolean) =
        DownloadFailure("$description $RETRY_WITHOUT_MUSIC_GUIDANCE", retryable)
}
