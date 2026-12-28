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
        val initialRevision = extractor.healthRevision.value
        val version = extractor.execute(listOf("--version")).trim()
        assertEquals(initialRevision + 1, extractor.healthRevision.value)
        assertEquals(extractor.version(), version)
        assertTrue(BundledExtractor.isVersion(version))
        assertTrue(version >= BundledExtractor.VERSION)
        assertTrue("The engine must run SnapTok's plugins", extractor.acceptsPlugins())
    }

    @Test fun verifiesAnUpstreamEngineReleaseWithThePackagedKey() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val assets = instrumentation.context.assets
        // Unmodified detached signature and checksums from yt-dlp 2026.12.12.
        val checksums = assets.open("engine-signature/SHA2-256SUMS").use { it.readBytes() }
        val signature = assets.open("engine-signature/SHA2-256SUMS.sig").use { it.readBytes() }
        EngineSignature.upstream(instrumentation.targetContext).verify(checksums, signature)
    }
}
