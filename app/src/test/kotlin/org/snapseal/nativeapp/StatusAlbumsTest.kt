package org.snapseal.nativeapp

import org.junit.Assert.*
import org.junit.Test

/** Pure selection and album checks, without a provider, account or device. */
class StatusAlbumsTest {
    private fun item(id: String, ext: String) = Transfer(id, "Título $id", "", Format(ext.uppercase(), "", false),
        Stage.DONE, 100, uri = "content://status.invalid/$id", size = 64L, extension = ext)
    private val photo = item("a", "png")
    private val movie = item("b", "mp4")
    private val newest = item("c", "jpg")
    private val backup = item("saved", "png")

    @Test fun onlyVisiblePhotoAndVideoCandidatesAreListed() {
        assertEquals("jpg", statusExtension("Foto.JPG", "image/jpeg", 5))
        assertEquals("mp4", statusExtension("Película.MP4", "video/mp4", 20))
        assertEquals("webm", statusExtension("A.webm", "application/octet-stream", null))
        assertEquals("webp", statusExtension("A.webp", null, null))
        assertNull(statusExtension(".miniatura.jpg", "image/jpeg", 4))
        assertNull(statusExtension("../otro.mp4", "video/mp4", 4))
        assertNull(statusExtension("Foto.jpg", "video/mp4", 4))
        assertNull(statusExtension("HTML.mp4", "text/html", 4))
        assertNull(statusExtension("Vacío.png", "image/png", 0))
        assertNull(statusExtension("Voz.mp3", "audio/mpeg", 25))
        assertNull(statusExtension("Trabajo.mp4.tmp", null, 25))
    }

    @Test fun independentMediaFiltersSurviveAlbumNavigation() {
        val page = StatusAlbums()
        page.updateRecent(listOf(photo, movie))
        page.updateSaved(linkedMapOf(photo.id to backup, movie.id to movie.copy(id = "cinema")))
        page.filter(StatusAlbums.Kind.VIDEOS)
        page.toggle(movie)
        page.openSaved(true)
        assertFalse(page.selecting)
        assertEquals(2, page.rows.size)
        assertTrue(page.pending.isEmpty())
        page.filter(StatusAlbums.Kind.PHOTOS)
        assertEquals(listOf(backup), page.rows)
        page.openSaved(false)
        assertEquals(listOf(movie), page.rows)
        page.openSaved(true)
        assertEquals(listOf(backup), page.rows)
    }

    @Test fun selectedItemsRemainSelectedWhenReorderedOrRefreshed() {
        val page = StatusAlbums()
        page.updateRecent(listOf(photo, movie, movie))
        page.selectAll()
        assertEquals(2, page.selectedCount)
        assertEquals(1, page.updateRecent(listOf(newest, movie, photo)))
        assertEquals(listOf(movie, photo), page.selection)
        page.sort(false)
        assertEquals(listOf(photo, movie, newest), page.rows)
        assertEquals(listOf(photo, movie), page.selection)
        page.updateRecent(listOf(newest, photo))
        assertEquals(listOf(photo), page.selection)
        page.toggle(movie)
        assertEquals(listOf(photo), page.selection)
    }

    @Test fun partialBatchKeepsOnlyUnsavedCandidatesForRetry() {
        val page = StatusAlbums()
        page.updateRecent(listOf(photo, movie, newest))
        page.updateSaved(mapOf(photo.id to backup))
        page.selectAll(unsavedOnly = true)
        assertEquals(listOf(movie, newest), page.selection)
        page.updateSaved(mapOf(photo.id to backup, newest.id to newest.copy(id = "saved-new")), afterSave = true)
        assertEquals(listOf(movie), page.selection)
        assertEquals(backup, page.existingCopy(photo))
        assertFalse(page.saved(movie))
        page.updateRecent(emptyList())
        page.openSaved(true)
        assertEquals(2, page.rows.size)
        assertFalse(page.selecting)
    }

    @Test fun freshCountOnlyIncludesVisibleOriginals() {
        val page = StatusAlbums()
        page.filter(StatusAlbums.Kind.PHOTOS)
        assertEquals(1, page.updateRecent(listOf(movie, photo)))
        assertEquals(0, page.updateRecent(listOf(photo, movie)))
        page.openSaved(true)
        assertEquals(0, page.updateRecent(listOf(newest, photo, movie)))
        assertTrue(page.rows.isEmpty())
    }
}
