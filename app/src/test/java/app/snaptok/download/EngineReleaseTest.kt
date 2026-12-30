package app.snaptok.download

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.snaptok.ui.engineUpdateFailure
import kotlinx.coroutines.test.runTest
import org.bouncycastle.bcpg.HashAlgorithmTags
import org.bouncycastle.openpgp.PGPSignature
import org.bouncycastle.util.encoders.Hex
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class EngineReleaseTest : FakeEngineRelease() {
    @get:Rule val directory = TemporaryFolder()

    @Test fun upgradeReportsTheBundledEngineBeforeTheFirstDownload() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val installed = File(context.noBackupFilesDir, "snaptok-extractor/ytdlp")
        installed.parentFile!!.mkdirs()
        zip("2026.11.23").copyTo(installed)
        val extractor = NativeExtractor(context)
        assertEquals(BundledExtractor.VERSION, extractor.versionForHealth())
        assertEquals(BundledExtractor.VERSION, extractor.version())
        assertEquals("Checking health does not change the file", "2026.11.23", BundledExtractor.readVersion(installed))
        BundledExtractor.recordVerifiedUpdate(installed, BundledExtractor.digest(installed))
        assertEquals(BundledExtractor.VERSION, NativeExtractor(context).versionForHealth())
        assertEquals(BundledExtractor.VERSION, BundledExtractor.install(context, installed))
    }

    @Test fun healthRecognisesOnlyAVerifiedNewerEngine() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val installed = File(context.noBackupFilesDir, "snaptok-extractor/ytdlp")
        installed.parentFile!!.mkdirs()
        zip(latest).copyTo(installed)
        assertEquals(BundledExtractor.VERSION, NativeExtractor(context).versionForHealth())
        BundledExtractor.recordVerifiedUpdate(installed, BundledExtractor.digest(installed))
        assertEquals(latest, NativeExtractor(context).versionForHealth())
        assertEquals(latest, BundledExtractor.install(context, installed))
    }

    @Test fun runsTheVerifiedArchiveBeforeAtomicallyReplacingTheInstalledEngine() {
        val installed = zip(BundledExtractor.VERSION)
        val installedBytes = installed.readBytes()
        val archive = zip(latest)
        var smokeRuns = 0
        val version = offer(archive).update(installed) { staged ->
            smokeRuns++
            assertEquals(listOf(metadata, sums, sumsCdn, signature, asset, cdn), requests)
            assertEquals(installed.parentFile, staged.parentFile)
            assertArrayEquals(archive.readBytes(), staged.readBytes())
            assertArrayEquals(installedBytes, installed.readBytes())
            "$latest\n"
        }
        assertEquals(1, smokeRuns)
        assertEquals(latest, version)
        assertArrayEquals(archive.readBytes(), installed.readBytes())
        prepareInstalled(installed)
        assertArrayEquals(archive.readBytes(), installed.readBytes())
        assertNoStagedArchive()
    }

    /** Desktop Java's ZipFile accepts the line before the zip data and Android's does not. NativeEngineTest covers Android. */
    @Test fun installsAnOfficialFileWithALauncherLineAndKeepsItAfterARestart() {
        val installed = zip(BundledExtractor.VERSION)
        val archive = zip(latest, launcher = LAUNCHER)
        assertEquals(latest, offer(archive).update(installed) { latest })
        assertArrayEquals(archive.readBytes(), installed.readBytes())
        assertEquals(latest, BundledExtractor.readVersion(installed))
        prepareInstalled(installed)
        assertArrayEquals(archive.readBytes(), installed.readBytes())

        requests.clear()
        assertEquals("The same release is not offered again", latest, offer(archive).update(installed, unexpectedSmokeTest))
        assertEquals(listOf(metadata), requests)
        assertNoStagedArchive()
    }

    @Test fun readsTheBundledEngineThroughItsLauncherLine() {
        val bundled = directory.newFile()
        prepareInstalled(bundled)
        assertEquals("#!", bundled.inputStream().use { input -> String(ByteArray(2) { input.read().toByte() }) })
        assertEquals(BundledExtractor.ReleaseMetadata(BundledExtractor.VERSION, "stable", "yt-dlp/yt-dlp"),
            BundledExtractor.readReleaseMetadata(bundled))
    }

    @Test fun acceptsOnlyOneShortLauncherLineBeforeTheZipData() {
        assertEquals(latest, BundledExtractor.readVersion(zip(latest, launcher = "#!" + "x".repeat(125) + "\n")))
        for (prefix in listOf("#!" + "x".repeat(126) + "\n", "\n", "python\n", "$LAUNCHER\n", LAUNCHER + LAUNCHER, "#!python", "MZ")) {
            assertNull(prefix, BundledExtractor.readReleaseMetadata(zip(latest, launcher = prefix)))
        }
        for (content in listOf("", "#", "#!", LAUNCHER, "PK")) {
            assertNull(content, BundledExtractor.readReleaseMetadata(directory.newFile().apply { writeText(content) }))
        }
        val error = assertRejected(offer(zip(latest, launcher = "MZ")))
        assertTrue(error.message.orEmpty().contains("could not be read"))
    }

    @Test fun rejectsAnOversizedOrDamagedVersionFile() {
        assertNull(BundledExtractor.readReleaseMetadata(zip(latest, origin = "x".repeat(4096))))
        val whole = zip(latest).readBytes()
        assertNull(BundledExtractor.readReleaseMetadata(directory.newFile().apply { writeBytes(whole.copyOf(60)) }))
    }

    @Test fun treatsAnAlreadyCurrentOrNewerEngineAsANoOp() {
        val installed = zip(latest)
        val installedBytes = installed.readBytes()
        assertEquals(latest, offer(zip(latest)).update(installed, unexpectedSmokeTest))
        assertEquals(listOf(metadata), requests)

        val oldVersion = BundledExtractor.VERSION
        for (rateLimited in listOf(false, true)) {
            requests.clear()
            val older = offer(zip(oldVersion), tag = oldVersion, rateLimited = rateLimited)
            assertEquals(latest, older.update(installed, unexpectedSmokeTest))
            assertEquals(if (rateLimited) listOf(metadata, latestRedirect) else listOf(metadata), requests)
            assertArrayEquals(installedBytes, installed.readBytes())
        }
    }

    @Test fun updateAndRetryContinuesWhenNoNewerEngineIsOffered() = runTest {
        val installed = zip(latest)
        val archive = zip(BundledExtractor.VERSION)
        val engine = offer(archive, tag = BundledExtractor.VERSION)
        var retries = 0
        val failure = engineUpdateFailure(onSuccess = { retries++ }) {
            assertEquals(latest, engine.update(installed, unexpectedSmokeTest))
        }
        assertNull(failure)
        assertEquals(1, retries)
        assertEquals(listOf(metadata), requests)
    }

    @Test fun recordsTheVerifiedArchiveBeforeAnAtomicMoveFails() {
        val target = directory.newFolder("installed")
        val marker = File(target, "keep").apply { writeText("keep") }
        val record = File(target.parentFile, target.name + ".sha256")
        val archive = zip(latest)
        val error = assertThrows(FileSystemException::class.java) {
            offer(archive).update(target) {
                assertTrue(!record.exists())
                latest
            }
        }
        assertEquals(target.path, error.otherFile)
        assertEquals(BundledExtractor.digest(archive) + "\n", record.readText())
        assertEquals("keep", marker.readText())
        assertNoStagedArchive()
    }

    @Test fun replacesANewerLegacyEngineWithTheBundledEngine() {
        val installed = zip(latest)
        prepareInstalled(installed)
        assertEquals(BundledExtractor.SHA256, BundledExtractor.digest(installed))
    }

    @Test fun aLegacyEngineWithAHighClaimedVersionCannotBlockVerifiedUpdates() {
        val installed = zip("9999.99.99")
        prepareInstalled(installed)
        assertEquals(BundledExtractor.VERSION, BundledExtractor.readVersion(installed))
        assertEquals(latest, offer(zip(latest)).update(installed) { latest })
    }

    @Test fun replacesAVerifiedEngineIfItsLocalRecordIsMissingOrCorrupt() {
        val installed = zip(BundledExtractor.VERSION)
        val archive = zip(latest)
        val record = File(installed.parentFile, installed.name + ".sha256")
        for (loseRecord in listOf(true, false)) {
            offer(archive).update(installed) { latest }
            if (loseRecord) {
                assertTrue(record.delete())
            } else {
                record.appendText("z".repeat(64) + "\n")
            }
            prepareInstalled(installed)
            assertEquals(BundledExtractor.SHA256, BundledExtractor.digest(installed))
        }
    }

    @Test fun keepsTheWorkingEngineIfTheProcessStopsBetweenWritingTheRecordAndMovingTheArchive() {
        val installed = zip(BundledExtractor.VERSION)
        val archive = zip(latest)
        val nextArchive = zip("2027.01.12")
        offer(archive).update(installed) { latest }
        BundledExtractor.recordVerifiedUpdate(installed, BundledExtractor.digest(nextArchive))

        prepareInstalled(installed)
        assertArrayEquals(archive.readBytes(), installed.readBytes())

        val nextBytes = nextArchive.readBytes()
        Files.move(nextArchive.toPath(), installed.toPath(), REPLACE_EXISTING)
        prepareInstalled(installed)
        assertArrayEquals(nextBytes, installed.readBytes())

        zip("9999.99.99").copyTo(installed, overwrite = true)
        prepareInstalled(installed)
        assertEquals(BundledExtractor.SHA256, BundledExtractor.digest(installed))
    }

    @Test fun clearsStaleUpdaterFilesEvenWhenNoUpdateIsOffered() {
        val installed = zip(latest)
        val unrelated = directory.newFile("other.zip")
        directory.newFile("yt-dlp-update-stale.zip")
        directory.newFile("yt-dlp-update-record-stale.tmp")
        assertEquals(latest, offer(zip(latest)).update(installed, unexpectedSmokeTest))
        assertNoStagedArchive()
        assertTrue(unrelated.isFile)
    }

    @Test fun rejectsTamperedChecksumsBeforeDownloadingTheEngine() {
        val archive = zip(latest)
        val original = checksum(archive)
        val altered = original.copyOf()
        altered[0] = (if (original[0] == '0'.code.toByte()) '1' else '0').code.toByte()
        assertSignatureRejected(offer(archive, checksums = altered, signedSums = sign(original)))
    }

    @Test fun rejectsACandidateThatDoesNotMatchTheSignedChecksum() {
        val archive = zip(latest)
        val corrupted = archive.readBytes().also { it[4] = (it[4].toInt() xor 1).toByte() }
        val error = assertRejected(offer(archive, candidate = corrupted))
        assertTrue(error.message.orEmpty().contains("signed checksum"))
        assertTrue(cdn in requests)
    }

    @Test fun rejectsAnUntrustedAssetRedirect() {
        assertRejected(offer(zip(latest), assetLocation = "https://example.org/update.zip"))
        assertTrue(cdn !in requests)
    }

    @Test fun rejectsASignatureFromAnUnknownKey() {
        val archive = zip(latest)
        assertSignatureRejected(offer(archive, signedSums = sign(checksum(archive), otherKey)))
    }

    @Test fun rejectsAnInvalidPinnedFingerprintEvenWithAValidSignature() {
        assertSignatureRejected(offer(zip(latest), fingerprint = Hex.toHexString(otherKey.publicKey.fingerprint)))
    }

    @Test fun rejectsAMissingSignatureOnBothReleaseLookupPaths() {
        val archive = zip(latest)
        assertSignatureRejected(offer(archive, signedSums = null))
        requests.clear()
        assertSignatureRejected(offer(archive, signedSums = null, rateLimited = true))
    }

    @Test fun rejectsAMalformedSignature() {
        val archive = zip(latest)
        val signed = sign(checksum(archive))
        assertSignatureRejected(offer(archive, signedSums = signed.copyOf(signed.size - 1)))
    }

    @Test fun rejectsASignatureWithTrailingData() {
        val archive = zip(latest)
        assertSignatureRejected(offer(archive, signedSums = sign(checksum(archive)) + byteArrayOf(0)))
    }

    @Test fun rejectsASignatureUsingAWeakHash() {
        val archive = zip(latest)
        assertSignatureRejected(offer(archive, signedSums = sign(checksum(archive), hash = HashAlgorithmTags.SHA1)))
    }

    @Test fun rejectsASignatureOfTheWrongType() {
        val archive = zip(latest)
        val textSignature = sign(checksum(archive), type = PGPSignature.CANONICAL_TEXT_DOCUMENT)
        assertSignatureRejected(offer(archive, signedSums = textSignature))
    }

    @Test fun rejectsASecondSignaturePacket() {
        val archive = zip(latest)
        val signed = sign(checksum(archive))
        assertSignatureRejected(offer(archive, signedSums = signed + signed))
    }

    @Test fun rejectsSignedChecksumsWithDuplicateEntriesForTheArchive() {
        val archive = zip(latest)
        val sum = checksum(archive)
        val error = assertRejected(offer(archive, checksums = sum + sum))
        assertTrue(error.message.orEmpty().contains("signed checksums"))
        assertTrue(asset !in requests)
    }

    @Test fun reportsServerErrorsAndDroppedConnectionsWhileFetchingVerificationFiles() {
        val archive = zip(latest)
        for (failedAsset in listOf(sumsCdn, signature)) {
            for (serverError in listOf(true, false)) {
                requests.clear()
                val engine = offer(archive) { url ->
                    when {
                        url.toString() != failedAsset -> null
                        serverError -> reply(url, 503)
                        else -> reply(url, 200, readFailure = IOException("Connection dropped"))
                    }
                }
                val error = assertRejected(engine)
                assertTrue(error.message.orEmpty().contains("Check your connection"))
                assertTrue(asset !in requests)
            }
        }
    }

    @Test fun reportsConnectionProblemsDuringReleaseLookupAndArchiveDownload() {
        val archive = zip(latest)
        for (failedAsset in listOf(metadata, cdn)) {
            val engine = offer(archive) { url ->
                when (url.toString()) {
                    metadata -> if (failedAsset == metadata) reply(url, 503) else null
                    cdn -> reply(url, 200, readFailure = IOException("Connection dropped"))
                    else -> null
                }
            }
            val error = assertRejected(engine)
            assertTrue(error.message.orEmpty().contains("Check your connection and try again."))
        }
    }

    @Test fun rejectsASignedArchiveThatClaimsADifferentVersion() {
        val error = assertRejected(offer(zip(BundledExtractor.VERSION)))
        assertTrue(error.message.orEmpty().contains("version did not match"))
    }

    @Test fun rejectsASignedArchiveOutsideTheOfficialStableChannel() {
        for (archive in listOf(zip(latest, channel = "nightly"), zip(latest, origin = "yt-dlp/yt-dlp-nightly-builds"))) {
            val error = assertRejected(offer(archive))
            assertTrue(error.message.orEmpty().contains("stable release channel"))
        }
    }

    @Test fun preservesTheInstalledEngineWhenTheVerifiedCandidateFailsItsSmokeTest() {
        val installed = zip(BundledExtractor.VERSION)
        val bytes = installed.readBytes()
        val engine = offer(zip(latest))
        val error = assertThrows(EngineUpdateException::class.java) {
            engine.update(installed) { "2026.12.04\n" }
        }
        assertTrue(error.message.orEmpty().contains("reported the wrong version"))
        assertArrayEquals(bytes, installed.readBytes())
        val incompatible = assertThrows(EngineUpdateException::class.java) {
            engine.update(installed) { throw EngineUpdateException("Does not work with SnapTok") }
        }
        assertEquals("The reason reaches the user", "Does not work with SnapTok", incompatible.message)
        assertArrayEquals(bytes, installed.readBytes())
        assertNoStagedArchive()
    }

    @Test fun rejectsATruncatedDownload() {
        val archive = zip(latest)
        val bytes = archive.readBytes()
        val error = assertRejected(offer(archive, candidate = bytes.copyOf(bytes.size - 1)))
        assertTrue(error.message.orEmpty().contains("incomplete"))
    }

    @Test fun rejectsAnOversizedDownloadWithoutAnAdvertisedSize() {
        val archive = zip(latest)
        val oversized = ByteArray(EngineRelease.MAX_ENGINE_BYTES.toInt() + 1)
        val error = assertRejected(offer(archive, candidate = oversized, rateLimited = true))
        assertTrue(error.message.orEmpty().contains("size limit"))
    }

    @Test fun fallsBackToTagRedirectAndOfficialChecksumsWhenGitHubApiIsRateLimited() {
        val archive = zip(latest)
        val installed = zip(BundledExtractor.VERSION)
        assertEquals(latest, offer(archive, rateLimited = true).update(installed) { latest })
        assertArrayEquals(archive.readBytes(), installed.readBytes())
        assertEquals(listOf(metadata, latestRedirect, sums, sumsCdn, signature, asset, cdn), requests)
    }

    private fun assertSignatureRejected(engine: EngineRelease) {
        val error = assertRejected(engine)
        assertTrue(error.message.orEmpty().contains("publisher’s signature"))
        assertTrue(asset !in requests)
    }

    private fun assertRejected(
        engine: EngineRelease,
        installed: File = zip(BundledExtractor.VERSION),
    ): IOException {
        val bytes = installed.readBytes()
        val error = assertThrows(IOException::class.java) { engine.update(installed, unexpectedSmokeTest) }
        assertArrayEquals(bytes, installed.readBytes())
        assertNoStagedArchive()
        return error
    }

    private fun assertNoStagedArchive() {
        assertTrue(directory.root.listFiles().orEmpty().none { it.name.startsWith("yt-dlp-update-") })
    }

    private fun prepareInstalled(target: File) {
        BundledExtractor.install(ApplicationProvider.getApplicationContext<Application>(), target)
    }

    private fun zip(version: String, channel: String = "stable", origin: String = "yt-dlp/yt-dlp", launcher: String = ""): File =
        directory.newFile().apply { writeEngineArchive(this, version, channel, origin, launcher) }

    private companion object {
        val unexpectedSmokeTest: (File) -> String = { error("The candidate ran before it passed verification") }
    }
}
