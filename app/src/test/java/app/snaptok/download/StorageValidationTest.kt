package app.snaptok.download

import android.app.Application
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class StorageValidationTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun matchesPublishedFileChecksEveryByteIncludingTailChunks() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val source = folder.newFile("source.bin")
        val matching = folder.newFile("matching.bin")
        val modifiedTail = folder.newFile("modified-tail.bin")
        val payload = ByteArray(70_000) { (it % 251).toByte() }
        source.writeBytes(payload)
        matching.writeBytes(payload)
        modifiedTail.writeBytes(payload.copyOf().also { it[it.lastIndex] = (it[it.lastIndex] + 1).toByte() })

        assertTrue(app.contentResolver.matchesPublishedFile(Uri.fromFile(matching), source))
        assertFalse(app.contentResolver.matchesPublishedFile(Uri.fromFile(modifiedTail), source))
    }

    @Test fun nonTreeSafUriFailsWithDestinationUnavailableException() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        assertThrows(DestinationUnavailableException::class.java) {
            runBlocking {
                FolderStorage(app).labelAndValidate(Uri.parse("content://com.android.externalstorage.documents/document/primary:Movies"))
            }
        }
    }
}
