package app.snaptok.download

import android.app.Application
import app.snaptok.data.DownloadJob
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class XPhotoPostTest {
    private val id = "894001459754180609"
    private val photoNames = listOf("DGghkJwUwAAM42D", "DGghkJwVYAA8UFT", "DGghkJ8UAAAHrSH", "DGghkJ8VYAAE87W")
    private val urls = photoNames.map { "https://pbs.twimg.com/media/$it.jpg" }

    @Test fun nativeMetadataIsCheckedAgainstTheExactPostAndPhotoOrder() {
        val photos = fixture().getJSONArray("media_entities2")
        val result = JSONObject().put("id", id).put("snaptok_photos", photos).put("uploader", "publicuser")
        assertEquals(urls.map { listOf("$it?name=orig", it) }, XPhotoPost.nativeAlbum(result.toString(), id)?.images)
        assertNull(XPhotoPost.nativeAlbum(result.toString(), "1234567890"))
        photos.getJSONObject(1).put("expanded_url", attachmentUrl("1234567890", 2))
        assertNull(XPhotoPost.nativeAlbum(result.toString(), id))
        photos.getJSONObject(1).put("expanded_url", attachmentUrl(id, 2)).put("type", "video")
        assertNull(XPhotoPost.nativeAlbum(result.toString(), id))
    }

    @Test fun extractsTheExactOrderedPhotoAttachmentsFromTheFocalTweet() {
        val other = "123456789000000000"
        val foreign = fixture(id = other).apply { getJSONArray("media_entities2").getJSONObject(0).put("type", "video") }
        val post = XPhotoPost.parse(page(block(other, foreign), block(id, fixture()), block(id, fixture(indexed = false))), id)

        assertNotNull(post)
        assertEquals(id, post!!.id)
        assertEquals("publicuser", post.creator)
        assertEquals("An album of four photos", post.caption)
        assertEquals(urls.map { listOf("$it?name=orig", it) }, post.images)
        assertTrue(post.soundtrackUrls.isEmpty())
    }

    @Test fun refusesMixedMissingAndContradictoryAttachmentLists() {
        val video = fixture().apply { getJSONArray("media_entities2").getJSONObject(1).put("type", "video") }
        val audio = fixture().apply { getJSONArray("media_entities2").getJSONObject(1).put("audio_info", JSONObject()) }
        val incomplete = fixture().apply { getJSONArray("media_entities2").remove(3) }
        val partialDuplicate = fixture(indexed = false).apply { getJSONArray("media_entities2").remove(3) }
        val offByOne = fixture().apply { getJSONArray("media_entities2").getJSONObject(0).put("expanded_url", attachmentUrl(id, 2)) }
        val untrusted = fixture().apply { getJSONArray("media_entities2").getJSONObject(1).put("media_url_https", "https://pbs.twimg.com.evil.invalid/media/other.jpg") }

        for (invalid in listOf(video, audio, incomplete, offByOne, untrusted, fixture(indexed = false))) {
            assertNull(XPhotoPost.parse(page(block(id, invalid)), id))
        }
        assertNull(XPhotoPost.parse(page(block(id, fixture()), block(id, partialDuplicate)), id))
        assertNull(XPhotoPost.parse(page(block(id, fixture(id = "123456789000000000"))), id))
        assertNull(XPhotoPost.parse(page(block(id, fixture()).dropLast(20)), id))
    }

    @Test fun onlyAcceptsPublicXImageAssetRoutes() {
        assertTrue(XPhotoPost.mediaUrl(urls.first()))
        assertTrue(XPhotoPost.mediaUrl("${urls.first()}?name=orig"))
        assertTrue(XPhotoPost.mediaUrl("${urls.first().removeSuffix(".jpg")}?format=jpg&name=orig"))
        listOf(
            "https://video.twimg.com/media/abc.jpg",
            "https://pbs.twimg.com/profile_images/abc.jpg",
            "https://pbs.twimg.com/media/abc.svg",
            "https://pbs.twimg.com:443/media/abc.jpg",
            "https://token@pbs.twimg.com/media/abc.jpg",
            "http://pbs.twimg.com/media/abc.jpg",
            "https://pbs.twimg.com/media/abc.jpg?name=small",
        ).forEach { assertFalse(it, XPhotoPost.mediaUrl(it)) }
    }

    @Test fun photoFallbackRequiresPositiveNoVideoEvidenceAndKeepsSelectedVideosNative() {
        val x = DownloadJob("fixture", "https://x.com/i/status/$id")
        val noXVideo = "ERROR: [twitter] $id: No video could be found in this tweet"
        assertEquals(PhotoSource.X, nativeAlbumFallback(x, noXVideo))
        assertEquals(PhotoSource.X, nativeAlbumFallback(x, "WARNING: Recovered metadata request\n$noXVideo"))
        assertNull(nativeAlbumFallback(x, "ERROR: [twitter] $id: HTTP Error 429: Too Many Requests"))
        assertEquals("The post links to another post without a video", PhotoSource.X,
            nativeAlbumFallback(x, "ERROR: [twitter] 1000002: No video could be found in this tweet"))
        assertNull(nativeAlbumFallback(x, "ERROR: [twitter:broadcast] 1abc: No video could be found in this tweet"))
        assertNull(nativeAlbumFallback(x.copy(itemIndex = 2), noXVideo))
        assertNull(nativeAlbumFallback(x.copy(url = "${x.url}/video/2"), noXVideo))
        assertNull(nativeAlbumFallback(x, "$noXVideo\nERROR: [twitter] $id: HTTP Error 403: Forbidden"))

        val instagram = x.copy(url = "https://www.instagram.com/p/BoHk1haB5tM/")
        assertEquals(PhotoSource.INSTAGRAM, nativeAlbumFallback(instagram, "ERROR: [Instagram] BoHk1haB5tM: There is no video in this post"))
        assertEquals(PhotoSource.INSTAGRAM, nativeAlbumFallback(instagram, "ERROR: [Instagram] 1234: No video formats found!; please report this issue"))
        assertEquals(PhotoSource.INSTAGRAM, nativeAlbumFallback(instagram, "ERROR: [Instagram] BoHk1haB5tM: Instagram did not return the items of this post"))
        assertEquals(PhotoSource.INSTAGRAM, nativeAlbumFallback(instagram, "ERROR: [Instagram] BoHk1haB5tM: Instagram did not return the items of this post (5 expected)"))
        assertNull(nativeAlbumFallback(instagram, "ERROR: [Instagram] BoHk1haB5tM: Instagram sent an empty media response."))
        assertNull(nativeAlbumFallback(instagram.copy(itemIndex = 2), "ERROR: [Instagram] 1234: No video formats found!"))
    }

    @Test fun readsTheNewerResultNameAndAVisibilityWrapperWithTheSameIdentityChecks() {
        val wrapped = JSONObject().put("__typename", "TweetWithVisibilityResults").put("tweet", fixture())
        assertEquals(4, XPhotoPost.parse(page(block(id, wrapped)), id)?.images?.size)

        // The newer payload name carries no outer id, so the inner post must name the requested one.
        val legacyOnly = fixture().apply {
            remove("details")
            put("legacy", getJSONObject("legacy").put("full_text", "Caption from the earlier field"))
            getJSONObject("core").getJSONObject("user_results").getJSONObject("result").apply {
                remove("core"); put("legacy", JSONObject().put("screen_name", "earlieruser"))
            }
        }
        val renamed = XPhotoPost.parse(page(newerBlock(legacyOnly)), id)
        assertEquals("Caption from the earlier field", renamed?.caption)
        assertEquals("earlieruser", renamed?.creator)
        assertNull(XPhotoPost.parse(page(newerBlock(fixture(id = "123456789000000000"))), id))
        val wrappedOther = JSONObject().put("__typename", "TweetWithVisibilityResults").put("tweet", fixture(id = "123456789000000000"))
        assertNull(XPhotoPost.parse(page(block(id, wrappedOther)), id))
    }

    @Test fun anUnreadablePageExplainsWhyWithoutGuessingAtPhotos() {
        val tombstone = JSONObject().put("__typename", "TweetTombstone").put("tombstone", JSONObject())
        assertTrue(XPhotoPost.unavailable(page(block(id, tombstone)), id).orEmpty().startsWith("X says this post is unavailable"))

        val shell = """<!DOCTYPE html><html dir="ltr" lang="en"><head><meta name="viewport" content="width=device-width">
            <noscript><meta http-equiv="refresh" content="0; url=https://x.com/i/flow/login"></noscript></head>
            <body><div id="react-root"></div><script src="https://abs.twimg.com/responsive-web/client-web/main.js"></script></body></html>"""
        assertTrue(XPhotoPost.unavailable(shell, id).orEmpty().contains("without this post's public data"))
        val preview = shell.replace("<noscript>", """<meta property="og:image" content="${urls.first()}?name=orig"><noscript>""")
        assertTrue(XPhotoPost.unavailable(preview, id).orEmpty().contains("only a preview image"))
        assertNull("The preview never becomes an album", XPhotoPost.parse(preview, id))

        // A readable post that simply has no photo album keeps the generic outcome.
        val textOnly = fixture().apply { remove("media_entities2") }
        assertNull(XPhotoPost.unavailable(page(block(id, textOnly)), id))
    }

    private fun newerBlock(result: JSONObject): String {
        val payload = JSONObject().put("data", JSONObject().put("tweetResult", JSONObject().put("result", result)))
        return "<script>publish({kind:\"Result.Ok\",value:${JSONObject.quote(payload.toString())}})</script>"
    }

    private fun fixture(id: String = this.id, indexed: Boolean = true): JSONObject {
        val media = JSONArray()
        val links = JSONArray()
        urls.forEachIndexed { index, url ->
            val item = JSONObject().put("type", "photo").put("media_url_https", url)
            if (indexed) {
                val attachment = attachmentUrl(id, index + 1)
                item.put("expanded_url", attachment).put("ext_playlists", JSONArray())
                links.put(JSONObject().put("expanded_url", attachment))
            }
            media.put(item)
        }
        return JSONObject().put("__typename", "Tweet").put("rest_id", id).put("media_entities2", media)
            .put("legacy", if (indexed) JSONObject().put("entities", JSONObject().put("media", links)) else JSONObject())
            .put("details", JSONObject().put("full_text", "An album of four photos"))
            .put("core", JSONObject().put("user_results", JSONObject().put("result", JSONObject().put("core", JSONObject().put("screen_name", "publicuser")))))
    }

    private fun block(id: String, result: JSONObject): String {
        val focal = JSONObject().put("rest_id", id).put("result", result)
        val payload = JSONObject().put("data", JSONObject().put("tweet_result_by_rest_id", focal))
        return "<script>publish({kind:\"Result.Ok\",value:${JSONObject.quote(payload.toString())}})</script>"
    }

    private fun page(vararg blocks: String) = "<html><body>${blocks.joinToString("")}</body></html>"

    private fun attachmentUrl(id: String, index: Int) = "https://x.com/publicuser/status/$id/photo/$index"
}
