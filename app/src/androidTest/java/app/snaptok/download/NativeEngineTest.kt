package app.snaptok.download

import androidx.test.platform.app.InstrumentationRegistry
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Test

class NativeEngineTest {
    @Test fun bundledPythonAndExtractorCanExecute() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        // A clean install must use the pinned app payload, not the wrapper's older copy.
        val bundledBytes = context.resources.openRawResource(app.snaptok.R.raw.ytdlp).use { it.readBytes() }
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(bundledBytes).joinToString("") { "%02x".format(it) }
        assertEquals(BundledExtractor.SHA256, digest)
        BundledExtractor.initialize(context)
        val request = YoutubeDLRequest(emptyList<String>()).addOption("--version")
        val response = YoutubeDL.execute(request, "native-smoke-test", null)
        if (YoutubeDL.version(context) == null) assertEquals(BundledExtractor.VERSION, response.out.trim())
        assertTrue(response.out.trim().matches(Regex("[0-9]{4}\\.[0-9]{2}\\.[0-9]{2}.*")))
    }
}
