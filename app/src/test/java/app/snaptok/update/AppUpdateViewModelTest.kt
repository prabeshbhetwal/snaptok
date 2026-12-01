package app.snaptok.update

import android.app.Application
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import app.snaptok.BuildConfig
import java.io.ByteArrayInputStream
import java.net.HttpURLConnection
import java.util.concurrent.atomic.AtomicInteger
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
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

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
}
