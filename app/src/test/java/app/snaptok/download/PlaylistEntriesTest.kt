package app.snaptok.download

import android.app.Application
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PlaylistEntriesTest {
    private val set = "https://soundcloud.com/artist/sets/album"
    private val showcase = "https://vimeo.com/showcase/1234567"
    private val youTube = "https://www.youtube.com/playlist?list=PL0123456789"

    private fun entry(url: String? = null, page: String? = null, id: String? = null) =
        JSONObject().putOpt("url", url).putOpt("webpage_url", page).putOpt("id", id)

    @Test fun findsThePageOfAnEntry() {
        val track = "https://soundcloud.com/artist/track"
        for ((parent, item, expected) in listOf(
            Triple(set, entry(track), track),
            Triple(set, entry("http://soundcloud.com/artist/track"), track),
            Triple(set, entry("/artist/track"), track),
            Triple(set, entry("../track"), track),
            Triple(set, entry("//soundcloud.com/artist/track"), track),
            Triple(set, entry(url = track, page = "javascript:void(0)"), track),
            Triple(showcase, entry("/987654"), "https://vimeo.com/987654"),
            Triple(showcase, entry(url = "987654", id = "987654"), "https://vimeo.com/987654"),
            Triple(youTube, entry("/watch?v=abcdefghijk"), "https://www.youtube.com/watch?v=abcdefghijk"),
            Triple(youTube, entry(url = "abcdefghijk", id = "abcdefghijk"), "https://www.youtube.com/watch?v=abcdefghijk"),
        )) assertEquals("$item", expected, resolvePlaylistEntryUrl(parent, item))
    }

    @Test fun refusesAddressesThatAreNotPublicPages() {
        for (url in listOf(
            "https://127.0.0.1/track", "//192.168.1.1/track", "http://localhost/track", "https://user:pass@soundcloud.com/artist/track",
            "https://soundcloud.com:8443/artist/track", "file:///data/data/app/files", "javascript:https://soundcloud.com/artist/track",
            "/../../../artist/track", "/artist/%2e%2e/track", "track", "", "null",
        )) assertEquals(url, "", resolvePlaylistEntryUrl(set, entry(url)))
    }

    @Test fun countsWhatCouldNotBeRead() {
        fun playlist(stated: Int?, vararg entries: Any) =
            JSONObject().put("title", "Album").putOpt("playlist_count", stated).put("entries", JSONArray(entries.toList()))
        val good = entry("/artist/track").put("title", "Track")

        val whole = playlistChoices(playlist(2, good, entry("/artist/other")), set, 50)
        assertEquals(listOf("Track", "Item 2"), whole.items.map { it.title })
        assertEquals(0, whole.unreadable)
        assertFalse(whole.capReached)
        assertTrue(whole.isPlaylist)

        val gaps = playlistChoices(playlist(null, good, JSONObject.NULL, entry("track"), good), set, 50)
        assertEquals("Items keep their place", listOf(1, 4), gaps.items.map { it.index })
        assertEquals(2, gaps.unreadable)

        val short = playlistChoices(playlist(5, good, good), set, 50)
        assertEquals(3, short.unreadable)
        assertFalse(short.capReached)

        val capped = playlistChoices(playlist(120, good, good), set, 2)
        assertEquals("Items above the cap were never asked for", 0, capped.unreadable)
        assertTrue(capped.capReached)

        val cappedWithGap = playlistChoices(playlist(120, good), set, 2)
        assertEquals(1, cappedWithGap.unreadable)
        assertTrue(cappedWithGap.capReached)
    }

    @Test fun anAnswerWithoutAListOfItemsIsAnIncompleteRead() {
        for ((stated, unreadable) in listOf(null to 1, 0 to 1, 7 to 7, 120 to 50)) {
            for (entries in listOf(null, JSONObject.NULL)) {
                val found = playlistChoices(JSONObject().putOpt("playlist_count", stated).putOpt("entries", entries), set, 50)
                assertTrue("The playlist itself is not an item", found.items.isEmpty())
                assertTrue(found.isPlaylist)
                assertEquals(unreadable, found.unreadable)
                assertEquals(stated == 120, found.capReached)
            }
        }
        val empty = playlistChoices(JSONObject().put("entries", JSONArray()), set, 50)
        assertEquals("An empty playlist was read completely", 0, empty.unreadable)
    }
}
