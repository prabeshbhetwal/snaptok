package app.snaptok.download

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.test.platform.app.InstrumentationRegistry
import app.snaptok.SnapTokApplication
import app.snaptok.data.DownloadJob
import app.snaptok.ui.FolderFixtureTest
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

class CustomFolderTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val resolver = context.contentResolver
    private val job = DownloadJob(UUID.randomUUID().toString(), "https://www.tiktok.com/@test/video/1234567890", destinationLabel = "Test folder")
    /** The name every attempt used before each one got its own. */
    private val fixedPartialName = ".SnapTok-${job.id}.partial.mp4"
    private val finalName = "SnapTok-${job.id}.mp4"

    private inner class Folder(val tree: Uri, val fixture: File) {
        val job = this@CustomFolderTest.job.copy(destinationTreeUri = tree.toString())
        val video = DownloadedVideo(fixture, "Test")
        private val rootId = DocumentsContract.getTreeDocumentId(tree)

        fun create(name: String, content: ByteArray): Uri {
            val parent = DocumentsContract.buildDocumentUriUsingTree(tree, rootId)
            val uri = DocumentsContract.createDocument(resolver, parent, "video/mp4", name)!!
            resolver.openOutputStream(uri, "w")!!.use { it.write(content) }
            return uri
        }
        fun read(uri: Uri): ByteArray = resolver.openInputStream(uri)!!.use { it.readBytes() }
        /** Every document in the folder that belongs to this test's job. */
        fun documents(): Map<String, Uri> = buildMap {
            resolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, rootId),
                arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_DOCUMENT_ID), null, null, null)!!.use {
                while (it.moveToNext()) if (job.id in it.getString(0)) {
                    put(it.getString(0), DocumentsContract.buildDocumentUriUsingTree(tree, it.getString(1)))
                }
            }
        }
    }

    /** Runs against a real user-selected, persistently granted folder. */
    private fun inChosenFolder(test: suspend Folder.() -> Unit) = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val preferences = (context.applicationContext as SnapTokApplication).container.preferences
        val previous = preferences.snapshot()
        var folder: Folder? = null
        try {
            fun chosen() = InstrumentationRegistry.getArguments().getString("folderTree")
                ?: preferences.snapshot().options.destinationTreeUri
                ?: resolver.persistedUriPermissions.firstOrNull {
                    it.isWritePermission && DocumentsContract.getTreeDocumentId(it.uri) == "primary:Documents/SnapTokCI"
                }?.uri?.toString()
            if (chosen() == null) FolderFixtureTest().chooseIsolatedFolderThroughSystemPicker()
            val tree = Uri.parse(requireNotNull(chosen()) { "Choose an isolated, persistently granted folder before the SAF suite." })
            assertTrue(resolver.persistedUriPermissions.any { it.uri == tree && it.isWritePermission })
            val fixture = File(context.cacheDir, "custom-folder-test.mp4")
            instrumentation.context.assets.open("sample.mp4").use { input -> fixture.outputStream().use { input.copyTo(it) } }
            Folder(tree, fixture).also { folder = it }.test()
        } finally {
            try {
                folder?.run {
                    documents().values.forEach { runCatching { DocumentsContract.deleteDocument(resolver, it) } }
                    fixture.delete()
                }
            } finally {
                withContext(NonCancellable) { preferences.update { previous } }
            }
        }
    }

    @Test fun chosenFolderPublishesOneVerifiedFile() = inChosenFolder {
        val publisher = GalleryPublisher(context)
        val published = publisher.publishFile(job, video)
        assertTrue(published.created)
        assertEquals(PublishedFile(published.uri, created = false), publisher.publishFile(job, video))
        assertEquals(setOf(finalName), documents().keys)
        assertArrayEquals(fixture.readBytes(), read(Uri.parse(published.uri)))
    }

    /** Publishes with finishing and cleanup both refused, and returns the one document that leaves. */
    private suspend fun Folder.leavePartial(): Map.Entry<String, Uri> {
        try {
            FolderStorage(context, rename = { _, _, _ -> null }, delete = { _, _ -> false }).publish(job, video)
            fail("A partial file that cannot be removed must be reported")
        } catch (error: DestinationUnavailableException) {
            assertTrue(error.message!!, "temporary file" in error.message!!)
        }
        return documents().entries.single().also { assertTrue(it.key, it.key.startsWith(".SnapTok-${job.id}.partial-")) }
    }

    /** Neither the partial name nor matching content shows that SnapTok created a document. */
    @Test fun documentsSnapTokDidNotCreateAreKept() = inChosenFolder {
        val content = fixture.readBytes()
        for (existing in listOf(ByteArray(0), content.copyOf(1000), content, byteArrayOf(1, 2, 3))) {
            val unknown = create(fixedPartialName, existing)
            val published = GalleryPublisher(context).publishFile(job, video)
            assertTrue(published.created)
            assertArrayEquals("${existing.size} bytes", existing, read(unknown))
            assertArrayEquals(content, read(Uri.parse(published.uri)))
            assertEquals("Only the unknown document and the finished file", 2, documents().size)
            documents().values.forEach { DocumentsContract.deleteDocument(resolver, it) }
        }
    }

    /** A local folder gives a new document the address of a removed one with the same name. */
    @Test fun recordOfARemovedPartialNeverMatchesAnotherFile() = inChosenFolder {
        val first = leavePartial()
        DocumentsContract.deleteDocument(resolver, first.value)
        val other = create(fixedPartialName, byteArrayOf(1, 2, 3))
        val published = FolderStorage(context).publish(job, video)
        assertTrue(published.created)
        assertArrayEquals(byteArrayOf(1, 2, 3), read(other))
        assertEquals(setOf(fixedPartialName, finalName), documents().keys)

        documents().values.forEach { DocumentsContract.deleteDocument(resolver, it) }
        assertNotEquals("Each attempt has its own name", first.key, leavePartial().key)
    }

    @Test fun retriesReuseTheirOwnPartialUntilItCanBeRemoved() = inChosenFolder {
        val partial = leavePartial()
        repeat(2) { assertEquals("No further copies", partial, leavePartial()) }
        val published = FolderStorage(context).publish(job, video)
        assertTrue(published.created)
        assertEquals(setOf(finalName), documents().keys)

        // An Error skips cleanup, as process death just after the rename would. The finished file must survive the rerun.
        DocumentsContract.deleteDocument(resolver, Uri.parse(published.uri))
        val interrupted = FolderStorage(context, rename = { resolver, uri, name ->
            DocumentsContract.renameDocument(resolver, uri, name)
            throw AssertionError("Process died")
        })
        val died = runCatching { interrupted.publish(job, video) }.exceptionOrNull()
        assertEquals("Process died", died?.message)
        assertFalse(FolderStorage(context).publish(job, video).created)
        assertEquals(setOf(finalName), documents().keys)
    }
}
