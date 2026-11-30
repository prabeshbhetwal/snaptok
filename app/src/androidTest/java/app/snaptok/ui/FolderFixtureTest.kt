package app.snaptok.ui

import android.net.Uri
import android.provider.DocumentsContract
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import app.snaptok.SnapTokApplication
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import java.util.regex.Pattern

/** Selects a real SAF grant on a disposable emulator. */
class FolderFixtureTest {
    @Test fun chooseIsolatedFolderThroughSystemPicker(): Unit = runBlocking {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val context = instrument.targetContext
        val device = UiDevice.getInstance(instrument)
        assertEquals("1", device.executeShellCommand("getprop ro.kernel.qemu").trim())
        val container = (context.applicationContext as SnapTokApplication).container
        device.executeShellCommand("mkdir -p /sdcard/Documents/SnapTokCI")
        val launch = device.executeShellCommand(
            "am start -W --activity-clear-task -n ${context.packageName}/.ui.MainActivity"
        )
        assertTrue("SnapTok launch failed: $launch", launch.lineSequence().any { it.trim() == "Status: ok" })
        assertTrue("SnapTok did not display its Save screen after launch",
            device.wait(Until.hasObject(By.pkg(context.packageName).text("Save a post")), 25_000))
        fun tap(text: String) {
            (device.wait(Until.findObject(By.text(Pattern.compile(Pattern.quote(text), Pattern.CASE_INSENSITIVE))), 10_000)
                ?: error("Missing folder-picker control: $text")).click()
        }
        tap("Settings")
        assertTrue("SnapTok did not display Download settings after opening Settings",
            device.wait(Until.hasObject(By.pkg(context.packageName).text("Download settings")), 20_000))
        val settings = device.findObject(By.pkg(context.packageName).scrollable(true))
            ?: error("Settings list is missing")
        settings.setGestureMargin(80)
        for (attempt in 1..20) {
            if (device.hasObject(By.text("Choose folder"))) break
            settings.scroll(Direction.DOWN, .8f)
        }
        tap("Choose folder")
        assertTrue(device.wait(Until.hasObject(By.pkg("com.android.documentsui")), 10_000))
        val selectedFolder = By.res("com.android.documentsui:id/breadcrumb_text").text("SnapTokCI")
        if (!device.hasObject(selectedFolder)) {
            device.findObject(By.res("android:id/title").text("Documents"))?.let {
                it.click()
                assertTrue(device.wait(Until.hasObject(By.res("com.android.documentsui:id/breadcrumb_text").text("Documents")), 10_000))
            }
            (device.wait(Until.findObject(By.res("android:id/title").text("SnapTokCI")), 10_000)
                ?: error("Isolated folder is missing from the system picker")).click()
        }
        assertTrue("Picker should finish entering the isolated folder before granting it",
            device.wait(Until.hasObject(selectedFolder), 10_000))
        tap("Use this folder")
        tap("Allow")
        val tree = withTimeout(10_000) {
            while (container.preferences.snapshot().options.destinationTreeUri == null) delay(100)
            Uri.parse(container.preferences.snapshot().options.destinationTreeUri)
        }
        assertEquals("primary:Documents/SnapTokCI", DocumentsContract.getTreeDocumentId(tree))
        assertTrue(context.contentResolver.persistedUriPermissions.any { it.uri == tree && it.isWritePermission })
        device.pressBack()
    }
}
