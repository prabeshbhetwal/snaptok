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
        assertTrue("SnapTok did not display its navigation after launch",
            device.wait(Until.hasObject(By.pkg(context.packageName).text("Settings")), 25_000))
        fun tap(text: String) {
            (device.wait(Until.findObject(By.text(Pattern.compile(Pattern.quote(text), Pattern.CASE_INSENSITIVE))), 10_000)
                ?: error("Missing folder-picker control: $text")).click()
        }
        tap("Settings")
        assertTrue("SnapTok did not display Settings after opening Settings",
            device.wait(Until.hasObject(By.pkg(context.packageName).text("Save location")), 20_000))
        val settings = device.findObject(By.pkg(context.packageName).scrollable(true))
            ?: error("Settings list is missing")
        settings.setGestureMargin(80)
        for (attempt in 1..20) {
            if (device.hasObject(By.text("Choose folder"))) break
            settings.scroll(Direction.DOWN, .8f)
        }
        tap("Choose folder")
        val pickerPackage = """com\.(?:google\.)?android\.documentsui"""
        val picker = Pattern.compile(pickerPackage)
        val breadcrumb = Pattern.compile("$pickerPackage:id/breadcrumb_text")
        assertTrue("Android folder picker did not open", device.wait(Until.hasObject(By.pkg(picker)), 10_000))
        val selectedFolder = By.res(breadcrumb).text("SnapTokCI")
        assertTrue("Picker did not load", device.wait(Until.hasObject(By.res(breadcrumb)), 10_000))
        if (!device.hasObject(selectedFolder)) {
            val documents = By.res(breadcrumb).text("Documents")
            if (!device.hasObject(documents)) {
                requireNotNull(device.wait(Until.findObject(By.pkg(picker).text("Documents")), 10_000)).click()
                assertTrue(device.wait(Until.hasObject(documents), 10_000))
            }
            (device.wait(Until.findObject(By.pkg(picker).text("SnapTokCI")), 10_000)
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
