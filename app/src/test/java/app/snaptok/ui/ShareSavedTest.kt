package app.snaptok.ui

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import app.snaptok.data.DownloadJob
import app.snaptok.data.JobStatus
import app.snaptok.data.MediaOutput
import app.snaptok.data.encodeOutputs
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ShareSavedTest {
    private val first = MediaOutput("content://fixture/current", "video/mp4", "Video")
    private val second = MediaOutput("content://fixture/photo", "image/jpeg", "Photo")
    private val earlier = first.copy(uri = "content://fixture/edited", kept = true)
    private val outputs = listOf(first, MediaOutput("content://fixture/sub", "text/vtt", "English"),
        earlier, second, second.copy(uri = "content://fixture/partial", unfinished = true))
    private val saved = DownloadJob("test", "https://example.com/video", status = JobStatus.SAVED,
        mediaUri = first.uri, outputsJson = encodeOutputs(outputs))

    private fun chooser(share: (Activity) -> Unit): Intent {
        Robolectric.buildActivity(Activity::class.java).setup().use { share(it.get()) }
        val app = ApplicationProvider.getApplicationContext<Application>()
        return shadowOf(app).nextStartedActivity.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)!!
    }

    @Test fun playerGrantsOnlyTheFileOnScreen() {
        for (file in listOf(first, earlier)) {
            val intent = chooser { shareSaved(it, saved.copy(mediaUri = file.uri)) }
            assertEquals(Intent.ACTION_SEND, intent.action)
            assertEquals(file.mimeType, intent.type)
            assertEquals(Uri.parse(file.uri), intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java))
            assertEquals(1, intent.clipData!!.itemCount)
            assertEquals(file.uri, intent.clipData!!.getItemAt(0).uri.toString())
            assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, intent.flags and
                (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION))
        }
    }

    @Test fun bulkShareOmitsRetainedFilesSubtitlesAndUnfinishedItems() {
        val intent = chooser { shareOutputs(it, defaultShareFiles(shareChoices(outputs + outputs))) }
        assertEquals(Intent.ACTION_SEND_MULTIPLE, intent.action)
        val expected = listOf(first, second).map { Uri.parse(it.uri) }
        assertEquals(expected, intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java))
        val clip = intent.clipData!!
        assertEquals(expected, (0 until clip.itemCount).map { clip.getItemAt(it).uri })
    }

    @Test fun onlyExplicitlyCheckedSidecarsAndEarlierCopiesReachTheChooser() {
        val choices = shareChoices(outputs + outputs)
        assertEquals(listOf(first, outputs[1], earlier, second), choices)
        assertEquals(listOf(first, second), defaultShareFiles(choices))
        val picked = listOf(choices[1], choices[2])
        val intent = chooser { shareOutputs(it, picked) }
        assertEquals("*/*", intent.type)
        assertEquals(picked.map { Uri.parse(it.uri) }, intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java))
        assertEquals(2, intent.clipData!!.itemCount)
    }
}
