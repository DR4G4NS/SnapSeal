package org.snapseal.nativeapp

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class LibrarySearchTest {
    private fun item(id: Int, title: String, ext: String = "mp4") = Transfer(
        id.toString(), title, "", Format(ext, "local", ext == "mp3"),
        stage = Stage.DONE, uri = "content://fixture/$id", size = id.toLong(), extension = ext
    )

    @Test fun latinFoldingPreservesOtherMarksAndLiteralCharacters() = runBlocking {
        assertEquals("cancion manana coracao", librarySearchKey("CANCIO\u0301N Mañana Coração"))
        assertEquals("oeuvre aegis", librarySearchKey("Œuvre Ægis"))
        assertNotEquals(librarySearchKey("क"), librarySearchKey("कु"))
        assertNotEquals(librarySearchKey("س"), librarySearchKey("سَ"))
        assertNotEquals(librarySearchKey("✈"), librarySearchKey("✈️"))
        val data = listOf(item(1, "Mi Canción [*?%_]"), item(2, "Mi Canción 234"))
        val search = LibrarySearch()
        assertEquals(data.take(1), search.find(data, "CANCION [*?%_]").items)
        assertEquals("Mi Canción [*?%_]", data.first().title)
        assertEquals(data, search.find(data, ".MP4 ").items)
        assertTrue(search.find(data, "   ").items.isEmpty())
    }

    @Test fun sectionsFollowTheMediaOrderAndDoNotEnterThePlaybackList() = runBlocking {
        val data = listOf(item(1, "Hoy", "jpg"), item(2, "Hoy B"), item(3, "Hoy", "mp3"),
            item(4, "Hoy A"), item(5, "Hoy 2", "mp3"))
        val result = LibrarySearch().find(data, "hoy")
        val sections = result.sections
        assertEquals(listOf("3", "5", "2", "4", "1"), result.items.map { it.id })
        assertEquals(listOf(LibraryHeading(0, "Música"), LibraryHeading(3, "Vídeo"),
            LibraryHeading(6, "Otros")), sections.headers)
        assertEquals(listOf(1, 2, 4, 5, 7), result.items.indices.map { sections.rowOf(it) })
        for (index in result.items.indices) {
            val row = sections.rowOf(index)
            assertNull(sections.at(row))
            assertEquals(index, sections.itemAt(row))
        }
        for (header in sections.headers) assertEquals(header, sections.at(header.row))
    }

    @Test fun selectingTypesAndOrdersOmitsEmptySections() = runBlocking {
        val data = listOf(item(1, "Hoy", "jpeg"), item(2, "Hoy B"), item(3, "Hoy", "mp3"), item(4, "Hoy a"))
        val index = LibrarySearch()
        val video = index.find(data, "hoy", 1, LibraryOrder.ALPHABETICAL)
        assertEquals(listOf(LibraryHeading(0, "Vídeo")), video.sections.headers)
        assertEquals(listOf("4", "2"), video.items.map { it.id })
        assertEquals(listOf("2", "4"), index.find(data, "hoy", 1, LibraryOrder.REVERSE).items.map { it.id })
        assertEquals(listOf("1"), index.find(data, "hoy", 3).items.map { it.id })
        assertEquals(listOf("3"), index.find(data, "hoy", 2).items.map { it.id })
        val none = index.find(data, "ausente")
        assertTrue(none.items.isEmpty() && none.sections.headers.isEmpty())
    }

    @Test fun playlistsAndFoldersRetainTheirLocalOrder() = runBlocking {
        val data = listOf(item(2, "Peña"), item(1, "Peña", "mp3"), item(3, "Peña", "png"))
        val folders = listOf(LocalFolder("content://fixture/a", "Río"), LocalFolder("content://fixture/b", "Peña 2023"))
        val search = LibrarySearch()
        val found = search.find(data, "pena", grouped = false, folders = folders)
        assertEquals(data, found.items)
        assertEquals(folders.drop(1), found.folders)
        assertTrue(found.sections.headers.isEmpty())
        assertEquals(data.reversed(), search.find(data, "pena", order = LibraryOrder.OLDEST, grouped = false).items)
        assertEquals(listOf("3", "2", "1"),
            search.find(data, "pena", order = LibraryOrder.LARGEST, grouped = false).items.map { it.id })
        assertEquals(listOf("1", "2", "3"),
            search.find(data, "pena", order = LibraryOrder.SMALLEST, grouped = false).items.map { it.id })
    }

    @Test fun publicSnapshotDropsPrivateIncompleteAndNonContentRowsAndPrefersDownloads() = runBlocking {
        val keep = item(1, "Música")
        val hidden = listOf(item(2, "Música").copy(privateDownload = true),
            item(3, "Música").copy(stage = Stage.RUNNING), item(4, "Música").copy(uri = "file:///fixture"))
        val files = listOf(keep) + hidden
        val links = listOf(keep.copy(title = "Viejo"), item(5, "Fichero")) + hidden
        val sources = LibrarySources()
        val snapshot = sources.read(files, links)
        assertSame(snapshot, sources.read(files, links))
        assertEquals(listOf(keep, links[1]), snapshot)
        assertEquals(listOf(keep), LibrarySearch().find(files, "musica").items)
        val replacement = sources.read(listOf(keep.copy(title = "Nuevo")), links)
        assertNotSame(snapshot, replacement)
        assertEquals("Nuevo", replacement.first().title)
    }

    @Test fun cancelledScanCanResumeAndReindexAfterRename() = runBlocking {
        val files = (0 until 50_000).map { item(it, "Canción $it") }
        val search = LibrarySearch()
        val scan = async(start = CoroutineStart.UNDISPATCHED) {
            search.find(files, "can")
        }
        scan.cancelAndJoin()
        assertTrue(scan.isCancelled)
        val found = search.find(files, "cancion 49999")
        assertEquals(listOf(files.last()), found.items)
        assertEquals(11, search.find(files, "cancion 4999").items.size)
        val modified = files.dropLast(1) + files.last().copy(title = "Nueva")
        assertTrue(search.find(modified, "cancion 49999").items.isEmpty())
        assertEquals(listOf(modified.last()), search.find(modified, "nueva").items)
    }

    @Test fun privateIndexAcceptsOnlyUnsealedLibraryRowsAndNeverPublicSources() = runBlocking {
        fun locked(id: Int, ext: String) = item(id, "Vídeo $id", ext).copy(privateDownload = true, uri = "")
        val photo = locked(1, "jpg")
        val song = locked(2, "mp3")
        val video = locked(3, "mp4")
        val sources = listOf(photo, item(4, "Vídeo"), video, song,
            video.copy(stage = Stage.WAITING), song.copy(uri = "content://fixture/bad"))
        val index = VaultSearch<Transfer> { it }
        val result = index.find(sources, "video")
        assertEquals(listOf(song, video, photo), result.items)
        assertEquals(listOf("Música", "Vídeo", "Foto"), result.sections.headers.map { it.name })
        assertEquals(listOf(song), index.find(sources, ".MP3").items)
        assertEquals(result.items, index.find(sources, "").items)
        assertEquals(listOf(item(4, "Vídeo")), LibrarySearch().find(sources, "vídeo").items)
    }
}
