package app.snaptok.download

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Test

class NativeEngineTest {
    @Test fun bundledPythonAndExtractorCanExecute() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val bundledBytes = context.resources.openRawResource(app.snaptok.R.raw.ytdlp).use { it.readBytes() }
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(bundledBytes).joinToString("") { "%02x".format(it) }
        assertEquals(BundledExtractor.SHA256, digest)
        val extractor = NativeExtractor(context)
        val version = extractor.execute(listOf("--version")).trim()
        assertEquals(extractor.version(), version)
        assertTrue(BundledExtractor.isVersion(version))
        assertTrue(version >= BundledExtractor.VERSION)
        assertTrue("The engine must run SnapTok's plugins", extractor.acceptsPlugins())
    }
}
