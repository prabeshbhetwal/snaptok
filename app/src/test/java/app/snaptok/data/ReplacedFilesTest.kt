package app.snaptok.data

import android.app.Application
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ReplacedFilesTest {
    private fun file(label: String, type: String = "image/jpeg") = MediaOutput("content://$label", type, label)
    private fun places(vararg outputs: MediaOutput) =
        DownloadJob("fixture", "https://www.tiktok.com/@author/photo/1234567890", sourceId = POST, outputsJson = encodeOutputs(outputs.toList()))
            .outputsWithPlaces().map { it.place }

    @Test fun recordsKeepThePlaceAndOlderRecordsStayReadable() {
        val outputs = listOf(file("a").copy(place = ItemPlace(POST, "Fixture:a", 1, 2)), file("b").copy(kept = true), file("c").copy(unfinished = true))
        assertEquals(outputs, parseMediaOutputs("", encodeOutputs(outputs), null, false, "", "mp4", "m4a"))
        val older = """[{"uri":"content://a","mimeType":"image/jpeg","label":"a"}]"""
        assertEquals(listOf(file("a")), parseMediaOutputs("", older, null, false, "", "mp4", "m4a"))
        assertEquals(older, encodeOutputs(listOf(file("a"))).replace("\\/", "/"))
    }

    @Test fun olderRecordsGetAPlaceOnlyWhereTheLabelIsClear() {
        assertEquals(listOf(ItemPlace(POST, "", 0, 2), ItemPlace(POST, "", 1, 2), ItemPlace(POST, "", 2, 2)),
            places(file("2 photos · Slideshow · Post", "video/mp4"), file("1/2 · Post"), file("2/2 · Post")))
        assertEquals(listOf(ItemPlace(POST, "", 1, 2), ItemPlace(POST, "", 2, 2)), places(file("2 photos · Post"), file("2/2 · Post")))
        assertEquals("A single video is named by the source id", listOf(ItemPlace(POST, POST, 1, 1), null),
            places(file("Clip", "video/mp4"), file("Clip (SRT)", "application/x-subrip")))
        assertEquals(listOf(null, null), places(file("One"), file("Two")))
        assertEquals(listOf(null), places(file("1/2 · Post").copy(kept = true)))
        val recorded = ItemPlace("Fixture:other", "Fixture:a", 4, 5)
        assertEquals(listOf(recorded), places(file("1/2 · Post").copy(place = recorded)))
    }

    @Test fun onlyTheSameItemOfTheSameKindMatches() {
        fun item(id: String, position: Int, of: Int, post: String = POST) = file("item").copy(place = ItemPlace(post, id, position, of))
        val old = item("", 2, 3)
        assertTrue(item("", 2, 3).sameSourceItem(old))
        assertTrue(item("Fixture:a", 2, 4).sameSourceItem(old))
        assertFalse("The post is shorter", item("", 2, 2).sameSourceItem(old))
        assertFalse(item("", 1, 3).sameSourceItem(old))
        assertFalse(item("", 2, 3, post = "Fixture:other").sameSourceItem(old))
        assertFalse(item("", 2, 3).copy(mimeType = "video/mp4").sameSourceItem(old))
        assertTrue(item("", 2, 3).copy(mimeType = "image/webp").sameSourceItem(old))
        assertFalse(item("", 2, 3).sameSourceItem(old.copy(kept = true)))
        assertFalse(file("item").sameSourceItem(old))
        assertFalse(old.sameSourceItem(file("item")))

        // Another item can take the same place in these posts, even while their number of items stays the same.
        for (source in listOf("Instagram:Fixture", "YouTube:Fixture", "Fixture:post", "")) {
            val earlier = item("", 2, 3, source)
            assertFalse(source, item("", 2, 3, source).sameSourceItem(earlier))
            assertFalse(source, item("Fixture:a", 2, 3, source).sameSourceItem(earlier))
            assertFalse(source, item("", 2, 3, source).sameSourceItem(item("Fixture:a", 2, 3, source)))
            assertFalse("Slideshow of $source", item("", 0, 3, source).sameSourceItem(item("", 0, 3, source)))
            assertTrue(source, item("Fixture:a", 1, 3, source).sameSourceItem(item("Fixture:a", 2, 3, source)))
        }
        assertTrue("An X post cannot change", item("", 2, 3, "X:1234567890").sameSourceItem(item("", 2, 3, "X:1234567890")))

        val known = item("Fixture:a", 2, 3)
        assertTrue("An item keeps its id when it moves", item("Fixture:a", 1, 1).sameSourceItem(known.copy(kept = true)))
        assertFalse("Another item took its place", item("Fixture:b", 2, 3).sameSourceItem(known))
    }

    @Test fun shortcodesMatchTheNumbersTheyStandFor() {
        assertEquals("A", instagramShortcode("0"))
        assertEquals("BA", instagramShortcode("64"))
        assertEquals("Fixture", instagramShortcode("380938676958"))
        assertEquals("BFixtureA-_", instagramShortcode("1252782293139328959"))
    }

    private companion object { const val POST = "TikTok:1234567890" }
}
