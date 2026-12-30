package app.snaptok.update

import android.app.Application
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import app.snaptok.BuildConfig
import java.io.ByteArrayInputStream
import java.net.HttpURLConnection
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.InputStream
import java.util.concurrent.CountDownLatch

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AppUpdateViewModelTest {
    @Test fun notNowLeavesTheUpdateAvailableForTheNextManualCheck() = runBlocking {
        val notes = "• First change\n• Second change"
        val expectedBuild = BuildConfig.VERSION_CODE + 1L
        val manifest = JSONObject()
            .put("versionCode", expectedBuild)
            .put("versionName", "0.7.0")
            .put("minSdk", 29)
            .put("size", 100)
            .put("sha256", "a".repeat(64))
            .put("url", "https://github.com/prabeshbhetwal/snaptok/releases/download/v0.7.0-preview/update.apk")
            .put("releaseNotes", notes)
            .toString().toByteArray(Charsets.UTF_8)
        val checks = AtomicInteger()
        val feed = PreviewUpdateFeed { url ->
            assertEquals("https://raw.githubusercontent.com/prabeshbhetwal/snaptok/master/updates/preview.json", url.toString())
            checks.incrementAndGet()
            object : HttpURLConnection(url) {
                override fun getResponseCode() = HttpURLConnection.HTTP_OK
                override fun getInputStream() = ByteArrayInputStream(manifest)
                override fun connect() = Unit
                override fun disconnect() = Unit
                override fun usingProxy() = false
            }
        }

        Dispatchers.setMain(Dispatchers.Unconfined)
        val model = AppUpdateViewModel(ApplicationProvider.getApplicationContext(), feed)
        try {
            model.check()
            val offer = withTimeout(5_000) { model.state.filterIsInstance<AppUpdateState.Available>().first() }
            assertEquals(expectedBuild, offer.update.versionCode)
            assertEquals(notes, offer.update.releaseNotes)
            assertEquals(1, checks.get())

            model.deferUpdate()
            model.download()
            assertEquals(AppUpdateState.Check(), model.state.value)
            assertEquals(1, checks.get())

            model.check()
            val secondOffer = withTimeout(5_000) { model.state.filterIsInstance<AppUpdateState.Available>().first() }
            assertEquals(offer.update, secondOffer.update)
            assertEquals(2, checks.get())
        } finally {
            model.viewModelScope.cancel()
            Dispatchers.resetMain()
        }
    }

    @Test fun missingCachedApkRevertsReadyStateBackToAvailable() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val expectedBuild = BuildConfig.VERSION_CODE + 1L
        val manifest = JSONObject()
            .put("versionCode", expectedBuild)
            .put("versionName", "1.1.0")
            .put("minSdk", 29)
            .put("size", 100)
            .put("sha256", "a".repeat(64))
            .put("url", "https://github.com/prabeshbhetwal/snaptok/releases/download/v1.1.0-preview/update.apk")
            .put("releaseNotes", "Notes")
            .toString().toByteArray(Charsets.UTF_8)
        val feed = PreviewUpdateFeed { url ->
            object : HttpURLConnection(url) {
                override fun getResponseCode() = HttpURLConnection.HTTP_OK
                override fun getInputStream() = ByteArrayInputStream(manifest)
                override fun connect() = Unit
                override fun disconnect() = Unit
                override fun usingProxy() = false
            }
        }
        Dispatchers.setMain(Dispatchers.Unconfined)
        val model = AppUpdateViewModel(app, feed)
        try {
            model.check()
            val offer = withTimeout(5_000) { model.state.filterIsInstance<AppUpdateState.Available>().first() }
            val stateField = AppUpdateViewModel::class.java.getDeclaredField("current").apply { isAccessible = true }
            @Suppress("UNCHECKED_CAST")
            val flow = stateField.get(model) as kotlinx.coroutines.flow.MutableStateFlow<AppUpdateState>
            val missing = File(app.cacheDir, "app-updates/missing.apk")
            missing.delete()
            flow.value = AppUpdateState.Ready(offer.update, missing)

            val intent = model.installIntent()
            assertEquals(null, intent)
            assertTrue(model.state.value is AppUpdateState.Available)
        } finally {
            model.viewModelScope.cancel()
            Dispatchers.resetMain()
        }
    }

    @Test fun cancelledDownloadCannotOverwriteASubsequentDownloadState() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val expectedBuild = BuildConfig.VERSION_CODE + 1L
        val manifest = JSONObject()
            .put("versionCode", expectedBuild)
            .put("versionName", "1.1.0")
            .put("minSdk", 29)
            .put("size", 100)
            .put("sha256", "a".repeat(64))
            .put("url", "https://github.com/prabeshbhetwal/snaptok/releases/download/v1.1.0-preview/update.apk")
            .put("releaseNotes", "Notes")
            .toString().toByteArray(Charsets.UTF_8)
        val startedFirst = CompletableDeferred<Unit>()
        val startedSecond = CompletableDeferred<Unit>()
        val releaseBoth = CountDownLatch(1)
        val requests = AtomicInteger()
        val feed = PreviewUpdateFeed { url ->
            if (url.toString().endsWith("preview.json")) {
                object : HttpURLConnection(url) {
                    override fun getResponseCode() = HttpURLConnection.HTTP_OK
                    override fun getInputStream() = ByteArrayInputStream(manifest)
                    override fun connect() = Unit
                    override fun disconnect() = Unit
                    override fun usingProxy() = false
                }
            } else {
                val n = requests.incrementAndGet()
                object : HttpURLConnection(url) {
                    override fun getResponseCode() = HttpURLConnection.HTTP_OK
                    override fun getInputStream() = object : InputStream() {
                        override fun read(): Int = -1
                        override fun read(b: ByteArray, off: Int, len: Int): Int {
                            if (n == 1) startedFirst.complete(Unit) else startedSecond.complete(Unit)
                            releaseBoth.await()
                            return -1
                        }
                    }
                    override fun connect() = Unit
                    override fun disconnect() = Unit
                    override fun usingProxy() = false
                }
            }
        }
        Dispatchers.setMain(Dispatchers.Unconfined)
        val model = AppUpdateViewModel(app, feed)
        try {
            model.check()
            withTimeout(5_000) { model.state.filterIsInstance<AppUpdateState.Available>().first() }
            model.download()
            withTimeout(5_000) { startedFirst.await() }
            model.cancelDownload()
            val afterCancel = withTimeout(5_000) { model.state.filterIsInstance<AppUpdateState.Available>().first() }
            assertEquals("Update download cancelled.", afterCancel.message)
            model.download()
            withTimeout(5_000) { startedSecond.await() }
            assertTrue(model.state.value is AppUpdateState.Downloading)
        } finally {
            releaseBoth.countDown()
            model.viewModelScope.cancel()
            Dispatchers.resetMain()
        }
    }

    @Test fun missingFeedOffersRetryAndOnlyValidManifestCanConfirmUpToDate() = runBlocking {
        val requests = AtomicInteger()
        val manifest = JSONObject()
            .put("versionCode", BuildConfig.VERSION_CODE)
            .put("versionName", "2.1.1")
            .put("minSdk", 29)
            .put("size", 100)
            .put("sha256", "a".repeat(64))
            .put("url", "https://github.com/prabeshbhetwal/snaptok/releases/download/v2.1.1-preview/update.apk")
            .put("releaseNotes", "Notes")
            .toString().toByteArray(Charsets.UTF_8)
        val feed = PreviewUpdateFeed { url ->
            val status = if (requests.getAndIncrement() == 0) HttpURLConnection.HTTP_NOT_FOUND else HttpURLConnection.HTTP_OK
            object : HttpURLConnection(url) {
                override fun getResponseCode() = status
                override fun getInputStream() = ByteArrayInputStream(manifest)
                override fun connect() = Unit
                override fun disconnect() = Unit
                override fun usingProxy() = false
            }
        }
        Dispatchers.setMain(Dispatchers.Unconfined)
        val model = AppUpdateViewModel(ApplicationProvider.getApplicationContext(), feed)
        try {
            model.check()
            val failed = withTimeout(5_000) {
                model.state.filterIsInstance<AppUpdateState.Check>().first { it.message != null }
            }
            assertTrue(failed.canRetry)
            assertTrue(failed.message.orEmpty().contains("feed is unavailable"))

            model.check()
            val recovered = withTimeout(5_000) {
                model.state.filterIsInstance<AppUpdateState.Check>().first { it.message != null && !it.canRetry }
            }
            assertEquals("You’re up to date.", recovered.message)
            assertEquals(2, requests.get())
        } finally {
            model.viewModelScope.cancel()
            Dispatchers.resetMain()
        }
    }
}
