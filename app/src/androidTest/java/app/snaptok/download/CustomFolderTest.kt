package app.snaptok.download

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
    @Test fun chosenFolderPublishesOneVerifiedFileAndRecoversPartial() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val preferences = (context.applicationContext as SnapTokApplication).container.preferences
        val previous = preferences.snapshot()
        var file: File? = null
        var partial: Uri? = null
        var saved: Uri? = null
        val extras = mutableListOf<Uri>()
        try {
            if (InstrumentationRegistry.getArguments().getString("folderTree") == null &&
                preferences.snapshot().options.destinationTreeUri == null) {
                FolderFixtureTest().chooseIsolatedFolderThroughSystemPicker()
            }
            val treeArgument = InstrumentationRegistry.getArguments().getString("folderTree")
                ?: preferences.snapshot().options.destinationTreeUri
            requireNotNull(treeArgument) { "Choose an isolated, persistently granted folder before the SAF suite." }
            val tree = Uri.parse(treeArgument)
            // The test requires a real user-selected, persistently granted folder.
            assertTrue(context.contentResolver.persistedUriPermissions.any { it.uri == tree && it.isWritePermission })
            val fixture = File(context.cacheDir, "custom-folder-test.mp4").also { file = it }
            instrumentation.context.assets.open("sample.mp4").use { input -> fixture.outputStream().use { input.copyTo(it) } }
            val job = DownloadJob(UUID.randomUUID().toString(), "https://www.tiktok.com/@test/video/1234567890", destinationTreeUri = tree.toString(), destinationLabel = "Test folder")
            val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            val pending = DocumentsContract.createDocument(context.contentResolver, parent, "video/mp4", ".SnapTok-${job.id}.partial.mp4")!!
            partial = pending
            context.contentResolver.openOutputStream(pending)!!.use { it.write(fixture.readBytes().copyOf(1000)) }
            val publisher = GalleryPublisher(context)
            val published = publisher.publishFile(job, DownloadedVideo(fixture, "Test"))
            assertTrue(published.created)
            val complete = Uri.parse(published.uri)
            saved = complete
            assertEquals(PublishedFile(complete.toString(), created = false), publisher.publishFile(job, DownloadedVideo(fixture, "Test")))
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            val names = mutableListOf<String>()
            context.contentResolver.query(children, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)!!.use {
                while (it.moveToNext()) names.add(it.getString(0))
            }
            assertEquals(1, names.count { it == "SnapTok-${job.id}.mp4" })
            assertFalse(names.contains(".SnapTok-${job.id}.partial.mp4"))
            context.contentResolver.openInputStream(complete)!!.use { assertArrayEquals(fixture.readBytes(), it.readBytes()) }

            // A document that only shares the partial name is not proven to be ours, so it stays.
            val other = job.copy(id = UUID.randomUUID().toString())
            val unknown = DocumentsContract.createDocument(context.contentResolver, parent, "video/mp4", ".SnapTok-${other.id}.partial.mp4")!!
            extras += unknown
            context.contentResolver.openOutputStream(unknown)!!.use { it.write(byteArrayOf(1, 2, 3)) }
            val beside = Uri.parse(publisher.publish(other, DownloadedVideo(fixture, "Test")))
            extras += beside
            context.contentResolver.openInputStream(unknown)!!.use { assertArrayEquals(byteArrayOf(1, 2, 3), it.readBytes()) }
            context.contentResolver.openInputStream(beside)!!.use { assertArrayEquals(fixture.readBytes(), it.readBytes()) }
        } finally {
            try {
                saved?.let { runCatching { DocumentsContract.deleteDocument(context.contentResolver, it) } }
                extras.forEach { runCatching { DocumentsContract.deleteDocument(context.contentResolver, it) } }
                partial?.let { runCatching { DocumentsContract.deleteDocument(context.contentResolver, it) } }
                file?.delete()
            } finally {
                withContext(NonCancellable) { preferences.update { previous } }
            }
        }
    }
}
