package app.snaptok.ui

import app.snaptok.data.MediaOutput
import org.junit.Assert.*
import org.junit.Test

class AlbumMediaTest {
    private fun photo(name: String) = MediaOutput(name, "image/jpeg", name)
    private fun video(name: String, type: String = "video/mp4") = MediaOutput(name, type, name)

    @Test fun mixedPostShowsEveryItemInOrderAndHasNoSlideshow() {
        val outputs = listOf(video("3 items · Post"), photo("2/3 · Post"), video("3/3 · Post", "video/webm"))
        assertEquals(outputs, AlbumMedia(outputs).pages)
        assertNull(AlbumMedia(outputs).slideshow)
        val oneVideo = listOf(video("2 items · Post"), photo("2/2 · Post"))
        assertEquals(oneVideo, AlbumMedia(oneVideo).pages)
        assertNull("A video of the post is not a slideshow", AlbumMedia(oneVideo).slideshow)
    }

    @Test fun aRepairedVideoOpensBeforeItsOlderCopy() {
        val current = video("New")
        val kept = video("Edited earlier").copy(kept = true)
        val clips = AlbumMedia(listOf(current, kept))
        assertNull(clips.slideshow)
        assertEquals(listOf(current, kept), clips.pages)
        assertEquals("2 videos", clips.countLabel)
        assertEquals(current, AlbumMedia(listOf(current, photo("Earlier").copy(kept = true))).pages.first())
    }

    @Test fun postOfVideosOpensAsAnAlbumAndIgnoresSubtitles() {
        val videos = listOf(video("2 items · Post"), video("2/2 · Post"))
        val album = AlbumMedia(videos + MediaOutput("subtitle", "application/x-subrip", "2/2 · Post (SRT)"))
        assertTrue(album.isAlbum)
        assertEquals(videos, album.pages)
        assertEquals(listOf("2 videos", "Open album", "Album actions"), listOf(album.countLabel, album.openLabel, album.actionsLabel))
        val mixed = AlbumMedia(videos + photo("3/3 · Post"))
        assertEquals(listOf("3 items", "Open album"), listOf(mixed.countLabel, mixed.openLabel))
        assertFalse(AlbumMedia(listOf(video("Clip"), MediaOutput("subtitle", "text/vtt", "Clip (VTT)"))).isAlbum)
    }

    @Test fun slideshowOfAPhotoPostStaysApartFromItsPhotos() {
        val photos = listOf(photo("1/2 · Post"), photo("2/2 · Post"))
        val album = AlbumMedia(listOf(video("2 photos · Slideshow · Post")) + photos)
        assertEquals("2 photos · Slideshow · Post", album.slideshow?.label)
        assertEquals(photos, album.pages)
        assertEquals(listOf("2 photos", "Open photos", "Photo album actions"), listOf(album.countLabel, album.openLabel, album.actionsLabel))
        assertEquals("Photo", AlbumMedia(photos.take(1)).countLabel)
        assertTrue(AlbumMedia(photos.take(1)).isAlbum)

        val kept = video("3 photos · Slideshow · Post").copy(kept = true)
        val changed = AlbumMedia(listOf(video("2 photos · Slideshow · Post")) + photos + kept)
        assertEquals("2 photos · Slideshow · Post", changed.slideshow?.label)
        assertEquals("The slideshow of the longer post stays reachable", photos + kept, changed.pages)
    }

    @Test fun shareAllLeavesOutSubtitlesAndFilesKeptFromAnEarlierSave() {
        val latest = listOf(video("2 items · Post"), photo("2/2 · Post"))
        val kept = photo("Earlier").copy(kept = true)
        val subtitle = MediaOutput("subtitle", "application/x-subrip", "1/2 · Post (SRT)")
        val choices = shareChoices(latest + subtitle + kept)
        assertEquals(latest, defaultShareFiles(choices))
        assertEquals(latest + subtitle + kept, choices)
        assertEquals(emptyList<MediaOutput>(), defaultShareFiles(listOf(kept)))
    }
}
