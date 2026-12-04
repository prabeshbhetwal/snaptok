package app.snaptok.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PublicShareValidationTest {
    @Test fun textShareAcceptsMimeParametersAndRejectsSpoofedLinks() {
        val url = "https://www.tiktok.com/@creator/video/1234567890"
        val post = readPublicShare(
            Intent(Intent.ACTION_SEND).setType("text/plain; charset=utf-8").putExtra(Intent.EXTRA_TEXT, url),
            internalPackage = "app.snaptok",
        )
        assertEquals(PublicShare.Post(Uri.parse(url)), post)

        val rejected = readPublicShare(
            Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "http://www.tiktok.com/@creator/video/1234567890"),
            internalPackage = "app.snaptok",
        )
        assertEquals(PublicShare.Invalid, rejected)
        assertNull(publicPostLink("https://www.tiktok.com/@../video/1234567890"))
    }

    @Test fun mediaShareRejectsInternalAuthoritiesMissingGrantsAndExcessFiles() {
        val external = Uri.parse("content://media/external/video/media/42")
        val internal = Uri.parse("content://app.snaptok.preview-updates/app-updates/update.apk")
        val appScoped = Uri.parse("content://app.snaptok/cache/item.mp4")

        assertTrue(isReadableContentUri(external, "app.snaptok"))
        assertFalse(isReadableContentUri(internal, "app.snaptok"))
        assertFalse(isReadableContentUri(appScoped, "app.snaptok"))

        val valid = readPublicShare(
            Intent(Intent.ACTION_SEND).setType("video/mp4; charset=binary")
                .putExtra(Intent.EXTRA_STREAM, external)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
            internalPackage = "app.snaptok",
        )
        assertEquals(PublicShare.Files(listOf(external)), valid)

        val noGrant = readPublicShare(
            Intent(Intent.ACTION_SEND).setType("video/mp4").putExtra(Intent.EXTRA_STREAM, external),
            internalPackage = "app.snaptok",
        )
        assertEquals(PublicShare.Invalid, noGrant)

        val internalShare = readPublicShare(
            Intent(Intent.ACTION_SEND).setType("video/mp4")
                .putExtra(Intent.EXTRA_STREAM, internal)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
            internalPackage = "app.snaptok",
        )
        assertEquals(PublicShare.Invalid, internalShare)

        val tooMany = ArrayList((1..51).map { Uri.parse("content://media/external/images/media/$it") })
        val oversizedBatch = readPublicShare(
            Intent(Intent.ACTION_SEND_MULTIPLE).setType("image/*")
                .putParcelableArrayListExtra(Intent.EXTRA_STREAM, tooMany)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
            internalPackage = "app.snaptok",
        )
        assertEquals(PublicShare.Invalid, oversizedBatch)
    }
}
