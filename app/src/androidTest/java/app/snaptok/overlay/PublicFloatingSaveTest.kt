package app.snaptok.overlay

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import app.snaptok.BuildConfig
import app.snaptok.SnapTokApplication
import app.snaptok.ui.MainActivity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

class PublicFloatingSaveTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val device get() = UiDevice.getInstance(instrumentation)
    private val service get() = Intent(context, FloatingSaveService::class.java)
    private val preferences get() = context.getSharedPreferences(FloatingSaveService.PREFS, Context.MODE_PRIVATE)
    private val selector = By.descStartsWith("Bring copied link to Save")

    @Before fun showFloatingButton() {
        assumeTrue(BuildConfig.PUBLIC_PREVIEW)
        assertEquals("1", device.executeShellCommand("getprop ro.kernel.qemu").trim())
        context.stopService(service)
        device.wait(Until.gone(selector), 5_000)
        device.executeShellCommand("appops set ${context.packageName} SYSTEM_ALERT_WINDOW allow")
        // Verify that saved preferences from an older installation never enable capture here.
        preferences.edit().putInt("size", 56).putBoolean("right", true)
            .putBoolean("holdMenu", false).putBoolean("restoreNotice", false)
            .putBoolean(CurrentPostRules.MODE, true).putBoolean(CurrentPostRules.CONSENT, true).commit()
        context.startActivity(Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        assertTrue(device.wait(Until.hasObject(By.pkg(context.packageName).text("Save")), 10_000))
        instrumentation.runOnMainSync { ContextCompat.startForegroundService(context, service) }
        assertTrue(device.wait(Until.hasObject(selector), 10_000))
    }

    @After fun hideFloatingButton() {
        if (!BuildConfig.PUBLIC_PREVIEW) return
        context.stopService(service)
        device.wait(Until.gone(selector), 5_000)
    }

    @Test fun tapPrefillsSaveButDoesNotQueueOrOpenThePost() = runBlocking {
        val dao = (context.applicationContext as SnapTokApplication).container.dao
        val before = dao.all().map { it.id to it.status }.toSet()
        val link = "https://www.tiktok.com/@example/video/1234567890123456789"
        instrumentation.runOnMainSync {
            context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Fixture", link))
        }
        device.pressHome()
        requireNotNull(device.wait(Until.findObject(selector), 10_000)).click()
        assertTrue(device.wait(Until.hasObject(By.pkg(context.packageName).text(link)), 10_000))
        assertTrue(device.hasObject(By.pkg(context.packageName).text("Open original post")))
        assertEquals(context.packageName, device.currentPackageName)
        assertEquals(before, dao.all().map { it.id to it.status }.toSet())
    }

    @Test fun floatingButtonCanResizeDockAndHide() {
        val originalWidth = device.findObject(selector).visibleBounds.width()
        instrumentation.runOnMainSync { preferences.edit().putInt("size", 80).putFloat("opacity", .25f).commit() }
        device.waitForIdle()
        val bounds = device.findObject(selector).visibleBounds
        assertTrue(bounds.width() > originalWidth)
        device.swipe(bounds.centerX(), bounds.centerY(), 60, 450, 30)
        device.waitForIdle()
        assertTrue(device.findObject(selector).visibleBounds.left < device.displayWidth / 2)
        assertFalse(preferences.getBoolean("right", true))
        device.findObject(selector).longClick()
        assertTrue(device.wait(Until.gone(selector), 5_000))
    }
}
