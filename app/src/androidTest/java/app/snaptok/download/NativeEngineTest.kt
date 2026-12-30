package app.snaptok.download

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

class NativeEngineTest : FakeEngineRelease() {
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

    /** Android's ZipFile refuses an official release file because of its first line. Desktop Java accepts it. */
    @Test fun updatesToAnOfficialFileWithALauncherLineAndKeepsItAfterARestart() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(context.cacheDir, "engine-update-fixture").apply { deleteRecursively(); check(mkdirs()) }
        try {
            val installed = File(directory, "ytdlp")
            BundledExtractor.install(context, installed)
            assertThrows(java.util.zip.ZipException::class.java) { java.util.zip.ZipFile(installed).close() }
            assertEquals(BundledExtractor.ReleaseMetadata(BundledExtractor.VERSION, "stable", "yt-dlp/yt-dlp"),
                BundledExtractor.readReleaseMetadata(installed))

            val archive = File(directory, "release").apply { writeEngineArchive(this, latest, launcher = LAUNCHER) }
            assertEquals(latest, offer(archive).update(installed) { staged ->
                assertArrayEquals(archive.readBytes(), staged.readBytes())
                latest
            })
            assertEquals(latest, BundledExtractor.readVersion(installed))
            // The app does this once after every start.
            BundledExtractor.install(context, installed)
            assertArrayEquals(archive.readBytes(), installed.readBytes())
            assertEquals(latest, offer(archive).update(installed) { error("The same release was offered again") })
            assertEquals(setOf("ytdlp", "ytdlp.sha256", "release"), directory.list()!!.toSet())

            archive.writeText("$LAUNCHER$LAUNCHER")
            assertNull(BundledExtractor.readReleaseMetadata(archive))
        } finally { directory.deleteRecursively() }
    }

    @Test fun verifiesAnUpstreamEngineReleaseWithThePackagedKey() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val assets = instrumentation.context.assets
        // Unmodified detached signature and checksums from yt-dlp 2026.12.12.
        val checksums = assets.open("engine-signature/SHA2-256SUMS").use { it.readBytes() }
        val signature = assets.open("engine-signature/SHA2-256SUMS.sig").use { it.readBytes() }
        EngineSignature.upstream(instrumentation.targetContext).verify(checksums, signature)
        assertTrue(checksums.decodeToString().lineSequence().any { it == "${BundledExtractor.SHA256}  yt-dlp" })
    }
}
