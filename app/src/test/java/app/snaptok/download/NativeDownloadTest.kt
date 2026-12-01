package app.snaptok.download

import app.snaptok.data.DownloadJob
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NativeDownloadTest {
    @Test fun progressDoesNotConsumeTheNativeOutputBudgetOrDiscardSkipReasons() {
        val progress = mutableListOf<Int>()
        val skip = "[download] File is larger than max-filesize"
        val stdout = NativeExtractor.ProcessLog(
            "[download]   0.1% of 2MiB\n[download] 100% of 2MiB\n$skip\n".byteInputStream(),
            progress::add,
        )
        try {
            stdout.join()
            assertEquals(listOf(0, 100), progress)
            assertEquals("$skip\n", stdout.collect())
        } finally {
            stdout.close()
        }
    }

    @Test fun tiktokPhotoProbeRequiresAnUnselectedVideoWithAnExplicitNoFormatError() {
        val id = "123456789"
        val job = DownloadJob("fixture", "https://www.tiktok.com/@fixture/video/$id")
        val noFormats = "ERROR: [TikTok] $id: No video formats found!"
        assertEquals(id, nativeTikTokPhotoAliasId(job, noFormats))
        assertEquals(id, nativeTikTokPhotoAliasId(job, "ERROR: [TikTok] $id: Requested format is not available. Use --list-formats for a list of available formats"))
        assertNull(nativeTikTokPhotoAliasId(job.copy(itemIndex = 2), noFormats))
        assertNull(nativeTikTokPhotoAliasId(job.copy(audioOnly = true), noFormats))
        for (message in listOf(
            "ERROR: [TikTok] $id: HTTP Error 403: Forbidden",
            "ERROR: [TikTok] $id: No video formats found! This video is private",
            "ERROR: [TikTok] $id: This video is DRM protected",
            "ERROR: [Instagram] $id: No video formats found!",
            "ERROR: [TikTok] invalid: No video formats found!",
            "$noFormats\nERROR: [TikTok] $id: Login required",
        )) {
            assertNull(message, nativeTikTokPhotoAliasId(job, message))
        }
    }
}
