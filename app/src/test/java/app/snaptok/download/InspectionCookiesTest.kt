package app.snaptok.download

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.snaptok.security.CookieVault
import app.snaptok.security.PublicNetworkBlockedException
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class InspectionCookiesTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun inspectionThatWaitedHonoursAPauseMadeMeanwhile() = runBlocking(Dispatchers.Default) {
        val reads = AtomicInteger()
        val holdRead = AtomicBoolean()
        val reading = CountDownLatch(1)
        val finishReading = CountDownLatch(1)
        val vault = CookieVault(temp.newFolder("vault"), object : CookieVault.CipherBackend {
            override fun encrypt(plain: ByteArray) = ByteArray(16) + plain
            override fun decrypt(blob: ByteArray): ByteArray {
                reads.incrementAndGet()
                if (holdRead.compareAndSet(true, false)) { reading.countDown(); finishReading.await(10, TimeUnit.SECONDS) }
                return blob.copyOfRange(16, blob.size)
            }
        }, nowSeconds = { 1_750_000_000L })
        vault.importCookies("# Netscape HTTP Cookie File\n.youtube.com\tTRUE\t/\tTRUE\t1893456000\tSID\ttest-token\n")
        reads.set(0)
        holdRead.set(true)
        val enabled = AtomicBoolean(true)
        val engine = YtDlpEngine(ApplicationProvider.getApplicationContext<Context>(), vault, { enabled.get() })
        // Numeric hosts are refused after the cookie step and before the extractor, so nothing is contacted.
        suspend fun inspect() = runCatching { engine.inspect("https://8.8.8.8/watch", useCookies = true) }.exceptionOrNull()
        withTimeout(30_000) {
            val first = async { inspect() }
            withContext(Dispatchers.IO) { reading.await() }
            val second = async(start = CoroutineStart.UNDISPATCHED) { inspect() }
            enabled.set(false)
            finishReading.countDown()
            assertTrue(first.await() is PublicNetworkBlockedException)
            assertTrue(second.await() is PublicNetworkBlockedException)
        }
        assertEquals("Only the inspection that began before the pause reads the vault", 1, reads.get())
    }
}
