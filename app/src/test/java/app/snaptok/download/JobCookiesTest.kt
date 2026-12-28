package app.snaptok.download

import app.snaptok.core.FailurePolicy
import app.snaptok.data.DownloadJob
import app.snaptok.data.JobStatus
import app.snaptok.security.CookieVault
import app.snaptok.ui.DownloadRecoveryAction
import app.snaptok.ui.downloadRecovery
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class JobCookiesTest {
    @get:Rule val temp = TemporaryFolder()
    private var reads = 0
    private lateinit var vault: CookieVault
    private lateinit var cache: File
    private val job = DownloadJob("cookies", "https://www.youtube.com/watch?v=dQw4w9WgXcQ", useCookies = true)

    @Before fun setup() = runBlocking {
        cache = temp.newFolder("cache")
        vault = CookieVault(temp.newFolder("vault"), object : CookieVault.CipherBackend {
            override fun encrypt(plain: ByteArray) = ByteArray(16) + plain
            override fun decrypt(blob: ByteArray): ByteArray { reads++; return blob.copyOfRange(16, blob.size) }
        }, nowSeconds = { 1_750_000_000L })
        vault.importCookies("# Netscape HTTP Cookie File\n.youtube.com\tTRUE\t/\tTRUE\t1893456000\tSID\ttest-token\n")
        reads = 0
    }

    private fun cookiesPassed(job: DownloadJob, enabled: Boolean): Boolean = runBlocking {
        withCookies(job.url, job.useCookies, vault, cache, { enabled }) { file ->
            file != null && "test-token" in nativeDownloadOptions(job, cache, file).let { options ->
                File(options[options.indexOf("--cookies") + 1]).readText()
            }
        }
    }

    @Test fun pausingAppliesToJobsQueuedWithCookiesWithoutReadingTheVault() {
        assertFalse(cookiesPassed(job, enabled = false))
        assertEquals(0, reads)
        assertTrue(cache.walkTopDown().none { it.isFile })
        assertTrue("The stored option is unchanged", job.useCookies)
        // The same job uses cookies again once the vault is turned back on.
        assertTrue(cookiesPassed(job, enabled = true))
        assertEquals(1, reads)
    }

    @Test fun pausingWhileWaitingForTheVaultIsHonouredBeforeItIsRead() = runBlocking {
        var checks = 0
        try {
            withCookies<Unit>(job.url, true, vault, cache, { checks++ == 0 }) { file ->
                assertNull(file)
                throw NativeExtractorException("ERROR: [youtube] abc: Sign in to confirm your age.")
            }
            throw AssertionError("Expected the extractor failure")
        } catch (error: CookiesPausedException) {
            assertEquals(2, checks)
            assertEquals(0, reads)
        }
    }

    private val withheld = "ERROR: [Instagram] abc: Instagram did not return the items of this post"
    private fun album(photos: Int) = PhotoPost("1", "Post", "", "", List(photos) { listOf("https://media.invalid/$it.jpg") })
    private fun instead(error: NativeExtractorException, load: () -> PhotoPost?) = runBlocking {
        var whole = false
        albumInsteadOf(error, { load() }) { album, complete ->
            whole = complete
            DownloadedVideo(File("1.jpg"), "${album.images.size} photos", photo = true)
        }.also { assertEquals("The caller must know", whole, it.incomplete == null) }
    }

    @Test fun publicAlbumWithFewerItemsThanThePostIsIncomplete() {
        val short = requireNotNull(instead(NativeExtractorException("$withheld (5 expected)")) { album(3) }.incomplete)
        assertTrue(short.message, short.message.startsWith("3 of 5 items were saved. Instagram did not return the items"))
        assertTrue("Another attempt may get them all", FailurePolicy.classify(short.cause).retryable)
        assertNull(instead(NativeExtractorException("$withheld (3 expected)")) { album(3) }.incomplete)
        assertNull("The checked public page is the only one to know", instead(NativeExtractorException(withheld)) { album(3) }.incomplete)

        val paused = requireNotNull(instead(CookiesPausedException(NativeExtractorException("$withheld (5 expected)"))) { album(3) }.incomplete)
        assertTrue(paused.message, "Cookies Vault is paused" in paused.message)
    }

    @Test fun failedPublicAlbumKeepsTheReasonThatCookiesArePaused() {
        val paused = CookiesPausedException(NativeExtractorException("$withheld (5 expected)"))
        for (load in listOf<() -> PhotoPost?>({ throw PhotoHttpException(401, "Instagram") }, { null })) {
            val error = assertThrows(CookiesPausedException::class.java) { instead(paused, load) }
            assertTrue("Cookies Vault is paused" in FailurePolicy.classify(error).message)
        }
        assertThrows(PhotoHttpException::class.java) { instead(NativeExtractorException(withheld)) { throw PhotoHttpException(401, "Instagram") } }
        // Turning cookies on would not help here.
        val noVideo = CookiesPausedException(NativeExtractorException("ERROR: [twitter] 1234567890: No video could be found in this tweet"))
        assertThrows(PhotoHttpException::class.java) { instead(noVideo) { throw PhotoHttpException(503, "X") } }
    }

    @Test fun pausedMessageNeverReplacesAnExplicitRateLimit() {
        for (stderr in listOf(
            "ERROR: [youtube] abc: HTTP Error 429: Too Many Requests. Sign in to continue.",
            "ERROR: [youtube] abc: The current session has been rate-limited. Log in or try again later; login may help.",
            "ERROR: [Instagram] abc: Requested content is not available, rate-limit reached or login required.\n" +
                "ERROR: [Instagram] def: Rate limit exceeded",
        )) {
            val result = failure(job, enabled = false, stderr)
            assertTrue(result.message, result.message.startsWith("The source is limiting requests."))
        }
    }

    @Test fun turningCookiesOnDoesNotAddThemToAJobQueuedWithout() {
        assertFalse(cookiesPassed(job.copy(useCookies = false), enabled = true))
        assertEquals(0, reads)
    }

    private fun failure(job: DownloadJob, enabled: Boolean, stderr: String) = runBlocking {
        try {
            withCookies<Unit>(job.url, job.useCookies, vault, cache, { enabled }) { throw NativeExtractorException(stderr) }
            throw AssertionError("Expected the extractor failure")
        } catch (error: NativeExtractorException) {
            assertEquals(stderr, error.message)
            FailurePolicy.classify(error)
        }
    }

    @Test fun pausedJobThatNeedsSignInSaysSo() {
        for (stderr in listOf(
            "ERROR: [youtube] abc: Sign in to confirm your age. This video may be inappropriate for some users.",
            "ERROR: [Instagram] abc: Requested content is not available, rate-limit reached or login required.",
            "ERROR: [youtube] abc: Private video. You need to log in.",
        )) {
            val result = failure(job, enabled = false, stderr)
            assertTrue(result.message, result.message.contains("Cookies Vault is paused"))
            assertFalse(result.retryable)
            val failed = job.copy(status = JobStatus.FAILED, error = result.message)
            assertEquals(DownloadRecoveryAction.SIGN_IN_COOKIES, downloadRecovery(failed, false).action)
        }
    }

    @Test fun incompletePostIsToldThatItRanWithPausedCookies() = runBlocking {
        suspend fun paused(job: DownloadJob, enabled: Boolean) =
            withCookies(job.url, job.useCookies, vault, cache, { enabled }) { file -> ranWithCookiesPaused(job, file) { enabled } }
        assertTrue(paused(job, enabled = false))
        assertFalse(paused(job, enabled = true))
        assertFalse(paused(job.copy(useCookies = false), enabled = false))
        // The vault is on, but it holds nothing for this site.
        assertFalse(paused(job.copy(url = "https://www.instagram.com/p/Fixture/"), enabled = true))
    }

    @Test fun pausedFailureKeepsWhatTheExtractorPrinted() = runBlocking {
        try {
            withCookies<Unit>(job.url, true, vault, cache, { false }) { throw NativeExtractorException("ERROR: fixture", "skip notice") }
            throw AssertionError("Expected the extractor failure")
        } catch (error: CookiesPausedException) {
            assertEquals("skip notice", error.stdout)
        }
    }

    @Test fun postWithoutItemsNamesPausedCookiesOnlyWhenTheyWerePaused() {
        val empty = "ERROR: [Instagram] abc: Instagram did not return the items of this post"
        assertTrue(failure(job, enabled = false, empty).message.contains("Cookies Vault is paused"))
        val other = failure(job, enabled = true, empty)
        assertTrue(other.message, other.message.startsWith("Instagram did not return the items of this post."))
        assertTrue(other.retryable)
    }

    @Test fun pausedMessageIsLimitedToSignInFailuresOfJobsThatAskedForCookies() {
        val signIn = "ERROR: [youtube] abc: Sign in to confirm your age."
        assertFalse(failure(job, enabled = true, signIn).message.contains("paused"))
        assertFalse(failure(job.copy(useCookies = false), enabled = false, signIn).message.contains("paused"))
        assertFalse(failure(job, enabled = false, "ERROR: [youtube] abc: HTTP Error 503: Service Unavailable").message.contains("paused"))
    }
}
