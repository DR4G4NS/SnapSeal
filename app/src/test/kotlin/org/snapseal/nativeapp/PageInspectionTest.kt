package org.snapseal.nativeapp

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class PageInspectionTest {
    private val page = "https://events.example.org/article"
    private val entry = PageSource("fixture", "https://cdn.example.org/master.m3u8", "Evento", "", "")

    @Test fun parsedDocumentWithoutMediaDoesNotRequireASecondRead(): Unit = runBlocking {
        var count = 0
        val inspection = PageMedia.Inspection(page) { link ->
            count++
            PageMedia.parse("<html><main>Artículo sin reproductor</main></html>", link)
        }
        assertNull(NativeResolver(false, false, inspection = inspection).extract(page))
        assertTrue(inspection.sources(page).isEmpty())
        assertEquals(1, count)
    }

    @Test fun anUnresolvedPlaylistKeepsTheSameCandidateForTheNextReader(): Unit = runBlocking {
        var count = 0
        var manifests = 0
        val rows = listOf(entry)
        val inspection = PageMedia.Inspection(page) { count++; rows }
        val reader = NativeManifests { source ->
            assertEquals(entry.url, source.url)
            manifests++
            emptyList()
        }
        assertNull(NativeResolver(true, false, manifests = reader, inspection = inspection).extract(page))
        assertSame(rows, inspection.sources(page))
        assertEquals(1, count)
        assertEquals(1, manifests)
    }

    @Test fun incompleteResponsesAndOtherAddressesDoNotPopulateTheInspection(): Unit = runBlocking {
        var count = 0
        val inspection = PageMedia.Inspection(page) { link ->
            count++
            if (count == 1) null else listOf(entry.copy(title = link))
        }
        assertTrue(inspection.sources(page).isEmpty())
        val other = "$page/other"
        assertEquals(other, inspection.sources(other).single().title)
        assertEquals(page, inspection.sources(page).single().title)
        assertEquals(other, inspection.sources(other).single().title)
        assertEquals(page, inspection.sources(page).single().title)
        assertEquals(4, count)
        assertTrue(PageMedia.Inspection(page) { emptyList() }.sources(page).isEmpty())
    }

    @Test fun accessAndCancellationAreNeverReducedToMissingFormats() {
        for (error in listOf(ProtectedMedia(), NativeHttpError(403), NativeLimit(), CancellationException())) {
            val inspection = PageMedia.Inspection(page) { throw error }
            val thrown = assertThrows(error.javaClass) {
                runBlocking { NativeResolver(true, false, inspection = inspection).extract(page) }
            }
            assertEquals(error.message, thrown.message)
        }
    }
}
