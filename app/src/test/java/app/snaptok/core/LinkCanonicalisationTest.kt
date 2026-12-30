package app.snaptok.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Build 25 audit regressions: each accepted form has one canonical dedup key; lookalikes stay rejected. */
class LinkCanonicalisationTest {
    private fun url(value: String, allowAnyHttps: Boolean = false) = VideoLink.parse(value, allowAnyHttps = allowAnyHttps).url
    private fun reject(value: String, allowAnyHttps: Boolean = false) {
        assertThrows(value, IllegalArgumentException::class.java) { VideoLink.parse(value, allowAnyHttps = allowAnyHttps) }
    }

    @Test fun instagramShareTokenIsNeverTreatedAsAPostCode() {
        val share = url("https://www.instagram.com/share/reel/testToken/")
        assertNotEquals("https://www.instagram.com/p/testToken/", share)
        assertEquals("https://www.instagram.com/share/reel/testToken/", share)
        assertEquals("https://www.instagram.com/share/p/BAxyz_1-2/", url("https://instagram.com/share/p/BAxyz_1-2?igsh=abc"))
        assertEquals("https://www.instagram.com/share/BAxyz12/", url("https://m.instagram.com/share/BAxyz12"))
        assertFalse(canContainPhotoPost(share))
        assertTrue(canContainPhotoPost("https://www.instagram.com/share/ABCDEF/"))
        assertTrue(canContainPhotoPost("https://www.instagram.com/share/p/ABCDEF/"))
        listOf("https://www.instagram.com/share/tv/testToken/", "https://www.instagram.com/share/", "https://www.instagram.com/share/reel/").forEach(::reject)
        val reel = url("https://www.instagram.com/reel/Chunk8-jurw/")
        assertFalse(canContainPhotoPost(reel))
        assertEquals("https://www.instagram.com/p/Chunk8-jurw/", PlatformRoutes.requestIdentity(reel))
        assertEquals(share, PlatformRoutes.requestIdentity(share))
    }

    @Test fun onlySpecificInstagramStoryLinksAreEligible() {
        val story = "https://www.instagram.com/stories/creator.name/1234567890123456789/"
        assertEquals(story, url("https://instagram.com/stories/Creator.Name/1234567890123456789?igsh=tracking"))
        assertFalse(canContainPhotoPost(story))
        assertFalse(isPlaylistUrl(story))
        listOf("creator", "highlights/1234567890", "creator/1234567890/extra", "creator/0000000",
            "creator/abc123", "creator../1234567890", "creator/1234", "a..b/1234567890").forEach {
            reject("https://www.instagram.com/stories/$it/", true)
        }
    }

    @Test fun safePercentEncodedSlugsAreAcceptedOnKnownPlatforms() {
        assertEquals("https://www.reddit.com/comments/abc123/", url("https://www.reddit.com/r/example/comments/abc123/caf%C3%A9/"))
        assertEquals("https://www.facebook.com/page/videos/caf%C3%A9/12345/", url("https://www.facebook.com/page/videos/caf%C3%A9/12345/"))
        assertEquals("https://www.youtube.com/post/UgkxXPs1pCv4IffpPA9NY_pEiDgK6vsUZub1",
            url("https://www.youtube.com/@caf%C3%A9/community?lb=UgkxXPs1pCv4IffpPA9NY_pEiDgK6vsUZub1"))
    }

    @Test fun unsafeEncodedSeparatorsDotsAndControlsAreRejected() {
        val base = "https://www.reddit.com/r/example/comments/abc123/"
        listOf("%2F", "%2f", "%2E", "%5C", "%252E", "%00", "%0A", "%C0%AE", "%E0%80%AE", "%EF%BC%8E", "%E2%88%95", "%E2%80%AE", "%C3", "%G1", "%")
            .forEach { reject("${base}x$it") }
        reject("https://example.org/a%C0%AEb", allowAnyHttps = true)
        reject("https://example.org/a%EF%BC%8F/b", allowAnyHttps = true)
        assertEquals("https://example.org/caf%C3%A9", url("https://example.org/caf%C3%A9", allowAnyHttps = true))
    }

    @Test fun redditHostsGalleriesCaseAndCommentPermalinksShareOnePostKey() {
        val expected = "https://www.reddit.com/comments/abc123/"
        listOf(
            "https://sh.reddit.com/r/videos/comments/abc123/title/",
            "https://m.reddit.com/r/videos/comments/abc123/",
            "https://np.reddit.com/r/videos/comments/abc123/",
            "https://www.reddit.com/gallery/abc123",
            "https://www.reddit.com/R/Videos/Comments/ABC123/Title/",
            "https://redd.it/ABC123",
            "https://www.reddit.com/r/videos/comments/abc123/title/def456/",
            "https://www.reddit.com/r/videos/comments/abc123/comment/def456/?context=3",
            "https://www.reddit.com/u/someone/comments/abc123/",
        ).forEach { assertEquals(it, expected, url(it)) }
        listOf("https://new.reddit.com/r/videos/comments/abc123/", "https://evil.reddit.com/comments/abc123/",
            "https://www.reddit.com/gallery/", "https://www.reddit.com/r/videos/comments/abc123/a/b/c/").forEach(::reject)
    }

    @Test fun facebookPublicPostFormsCanonicalise() {
        assertEquals("https://www.facebook.com/share/p/1AbCdEf/", url("https://www.facebook.com/share/p/1AbCdEf/?mibextid=x"))
        val group = "https://www.facebook.com/groups/123456/posts/7890/"
        assertEquals(group, url("https://m.facebook.com/groups/123456/permalink/7890/"))
        assertEquals(group, url("https://web.facebook.com/groups/123456/posts/7890"))
        val permalink = "https://www.facebook.com/permalink.php?story_fbid=pfbid02AbCdEfGhIjKlMn&id=100064"
        assertEquals(permalink, url("https://www.facebook.com/story.php?story_fbid=pfbid02AbCdEfGhIjKlMn&id=100064&rdid=x"))
        assertEquals(permalink, url("https://m.facebook.com/permalink.php?id=100064&story_fbid=pfbid02AbCdEfGhIjKlMn"))
        assertEquals("https://www.facebook.com/SomePage/posts/pfbid02AbCdEfGhIjKlMn/", url("https://www.facebook.com/SomePage/posts/pfbid02AbCdEfGhIjKlMn"))
        listOf("https://www.facebook.com/share/1AbCdEf/", "https://www.facebook.com/groups/123456/", "https://www.facebook.com/groups/posts/7890/",
            "https://www.facebook.com/permalink.php?story_fbid=1", "https://www.facebook.com/story.php?story_fbid=x%20y&id=1",
            "https://www.facebook.com/SomePage/posts/").forEach(::reject)
    }

    @Test fun youtubeClipsCommunityPostsAndTrailingSlashes() {
        val clip = "https://www.youtube.com/clip/UgkxU2HSeGL_NvmDJ-nQJrlLwllwMDBdGZFs"
        assertEquals(clip, url("https://youtube.com/clip/UgkxU2HSeGL_NvmDJ-nQJrlLwllwMDBdGZFs/?si=x"))
        assertFalse(canContainPhotoPost(clip))
        val post = "https://www.youtube.com/post/UgkxXPs1pCv4IffpPA9NY_pEiDgK6vsUZub1"
        assertEquals(post, url("https://www.youtube.com/channel/UC_x5XG1OV2P6uZZ5FSM9Ttw/community?lb=UgkxXPs1pCv4IffpPA9NY_pEiDgK6vsUZub1"))
        assertEquals(post, url("https://m.youtube.com/@GoogleDevelopers/community/?lb=UgkxXPs1pCv4IffpPA9NY_pEiDgK6vsUZub1"))
        assertEquals(post, url("$post/"))
        val watch = "https://www.youtube.com/watch?v=BaW_jenozKc"
        assertEquals(watch, url("https://www.youtube.com/watch/?v=BaW_jenozKc"))
        assertEquals(watch, url("https://www.youtube.com/shorts/BaW_jenozKc/"))
        assertEquals(watch, url("https://youtu.be/BaW_jenozKc/"))
        listOf("https://www.youtube.com/@GoogleDevelopers/community", "https://www.youtube.com/@GoogleDevelopers/community?lb=nope",
            "https://www.youtube.com/clip/short", "https://youtu.be/clip/UgkxU2HSeGL_NvmDJ-nQJrlLwllwMDBdGZFs").forEach(::reject)
    }

    @Test fun tiktokIdFormsAndXStatusesPlural() {
        val video = "https://www.tiktok.com/@_/video/7312345678901234567"
        assertEquals(video, url("https://www.tiktok.com/embed/v2/7312345678901234567"))
        assertEquals(video, url("https://www.tiktok.com/embed/7312345678901234567/"))
        assertEquals(video, url("https://tiktok.com/v/7312345678901234567.html"))
        assertEquals("https://vt.tiktok.com/ZSabc123/", url("https://vt.tiktok.com/ZSabc123"))
        listOf("https://vm.tiktok.com/t/ZSabc123/", "https://www.tiktok.com/embed/v2/abc", "https://tiktok.com.evil.test/embed/v2/7312345678901234567").forEach(::reject)
        assertEquals("https://x.com/i/status/1234567890", url("https://twitter.com/user/statuses/1234567890"))
        assertEquals("https://x.com/i/status/1234567890/photo/1", url("https://x.com/user/statuses/1234567890/photo/1"))
        reject("https://x.com/user/statusez/1234567890")
    }

    @Test fun tiktokShortCodesKeepHyphenAndUnderscore() {
        assertEquals("https://vm.tiktok.com/ZM-ab_c1/", url("https://vm.tiktok.com/ZM-ab_c1"))
        assertEquals("https://vt.tiktok.com/_ZS-abc/", url("https://vt.tiktok.com/_ZS-abc/"))
        assertEquals("https://www.tiktok.com/t/ZT-ab_c1/", url("https://m.tiktok.com/t/ZT-ab_c1"))
        listOf("https://vm.tiktok.com/ZM.abc/", "https://vm.tiktok.com/${"a".repeat(65)}/", "https://www.tiktok.com/t/a~b/").forEach(::reject)
    }

    @Test fun youtubeClipsUseTheirOwnIdGrammar() {
        // Fixture from the bundled yt-dlp YouTube clip extractor.
        assertEquals("https://www.youtube.com/clip/UgytZKpehg-hEMBSn3F4AaABCQ", url("https://www.youtube.com/clip/UgytZKpehg-hEMBSn3F4AaABCQ"))
        listOf("https://www.youtube.com/clip/Ugshort", "https://www.youtube.com/post/UgytZKpehg-hEMBSn3F4AaABCQ").forEach(::reject)
    }

    @Test fun equivalentEscapesShareOneKey() {
        assertEquals(url("https://www.tiktok.com/@author/video/1234567890"), url("https://www.tiktok.com/@%61uthor/video/1234567890"))
        assertEquals(url("https://vm.tiktok.com/ZM_abc/"), url("https://vm.tiktok.com/ZM%5Fabc/"))
        assertEquals(url("https://www.facebook.com/page/videos/caf%C3%A9/12345/"), url("https://www.facebook.com/page/videos/caf%c3%a9/12345/"))
        assertEquals(url("https://www.facebook.com/page/videos/abc/12345/"), url("https://www.facebook.com/page/videos/%61bc/12345/"))
        reject("https://www.tiktok.com/%40author/video/1234567890")
    }

    @Test fun conflictingIdentifyingQueryValuesAreAmbiguous() {
        assertEquals("https://www.youtube.com/watch?v=BaW_jenozKc", url("https://www.youtube.com/watch?%76=BaW_jenozKc&id=11&id=22"))
        assertEquals("https://www.youtube.com/watch?v=BaW_jenozKc", url("https://www.youtube.com/watch?v=BaW_jenozKc&v=BaW_jenozKc"))
        listOf(
            "https://www.youtube.com/watch?v=BaW_jenozKc&v=dQw4w9WgXcQ",
            "https://www.youtube.com/watch?v=BaW_jenozKc&%76=dQw4w9WgXcQ",
            "https://www.facebook.com/permalink.php?story_fbid=111&id=1&%69d=2",
            "https://www.youtube.com/@x/community?lb=UgkxXPs1pCv4IffpPA9NY_pEiDgK6vsUZub1&lb=UgkxXPs1pCv4IffpPA9NY_pEiDgK6vsUZub2",
            "https://www.facebook.com/permalink.php?story_fbid=111&story_fbid=222&id=1",
            "https://www.facebook.com/permalink.php?story_fbid=111&id=1&id=2",
            "https://www.facebook.com/watch/?v=1&v=2",
        ).forEach(::reject)
        assertThrows(IllegalArgumentException::class.java) {
            VideoLink.parse("https://www.youtube.com/playlist?list=PLrAXtmErZgOeiKm4sgNOknGvNjby9efdf&list=PLrAXtmErZgOeiKm4sgNOknGvNjby9efdg", allowPlaylists = true)
        }
    }

    @Test fun reservedRoutesAreNeverTokensPagesOrCodes() {
        listOf("https://www.instagram.com/share/stories/", "https://www.instagram.com/share/reels/", "https://www.instagram.com/share/tv/",
            "https://www.instagram.com/share/explore/", "https://www.instagram.com/share/p/abcd/", "https://www.instagram.com/share/x/",
            "https://www.instagram.com/p/${"a".repeat(41)}/").forEach(::reject)
        assertEquals("https://www.instagram.com/share/ABCDE/", url("https://www.instagram.com/share/ABCDE"))
        listOf("https://www.facebook.com/Groups/posts/123/", "https://www.facebook.com/watch/posts/123/",
            "https://www.facebook.com/events/posts/123/", "https://www.facebook.com/SHARE/posts/123/").forEach(::reject)
    }

    @Test fun repeatedSlashesAndEmptySegmentsAreRejected() {
        listOf("https://www.youtube.com/watch//?v=BaW_jenozKc", "https://youtu.be//BaW_jenozKc", "https://www.youtube.com/playlist//?list=PLrAXtmErZgOeiKm4sgNOknGvNjby9efdf",
            "https://www.facebook.com/permalink.php//?story_fbid=1&id=1", "https://www.facebook.com/watch//?v=1",
            "https://www.reddit.com/r/videos/comments/abc123//", "https://www.reddit.com/r/videos/comments/abc123//def456/").forEach(::reject)
    }

    @Test fun compatibilityFormsOfDotsAndSlashesAreRejected() {
        val base = "https://www.reddit.com/r/example/comments/abc123/x"
        listOf("%E2%80%A4", "%E2%80%A5", "%EF%B9%92", "%EF%B9%A8", "%EF%BD%A1").forEach { reject("$base$it") }
        reject("https://example.org/a%E2%80%A5b", allowAnyHttps = true)
    }

    @Test fun platformLabelNeverGuessesFromABlankHost() {
        assertEquals("Other HTTPS", videoPlatform(""))
        assertEquals("Other HTTPS", videoPlatform("not a url"))
        assertEquals("Imported", videoPlatform(IMPORTED_MEDIA_URL))
        assertEquals("TikTok", videoPlatform("https://www.tiktok.com/@a/video/1234567890"))
        assertEquals("Reddit", videoPlatform(url("https://sh.reddit.com/r/videos/comments/abc123/")))
    }

    @Test fun playlistsStayExplicitAndUnknownHttpsStaysOptIn() {
        reject("https://www.youtube.com/playlist?list=PLrAXtmErZgOeiKm4sgNOknGvNjby9efdf")
        val playlist = VideoLink.parse("https://www.youtube.com/playlist/?list=PLrAXtmErZgOeiKm4sgNOknGvNjby9efdf", allowPlaylists = true).url
        assertEquals("https://www.youtube.com/playlist?list=PLrAXtmErZgOeiKm4sgNOknGvNjby9efdf", playlist)
        assertTrue(isPlaylistUrl(playlist))
        assertEquals("https://www.youtube.com/watch?v=dQw4w9WgXcQ", url("https://www.youtube.com/watch?v=dQw4w9WgXcQ&list=PLrAXtmErZgOeiKm4sgNOknGvNjby9efdf"))
        reject("https://media.example.org/watch/clip-42")
        assertEquals("https://media.example.org/watch/clip-42", url("https://media.example.org/watch/clip-42", allowAnyHttps = true))
    }
}
