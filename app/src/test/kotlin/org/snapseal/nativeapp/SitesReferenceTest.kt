package org.snapseal.nativeapp

import java.io.File
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

/** Exercises local metadata only. No WebView, network, clipboard or user preferences. */
class SitesReferenceTest {
    private val source = listOf(File("catalog"), File("app/catalog"))
        .map { File(it, "sites_catalog.json") }.first(File::isFile).readText()
    private val catalog = ReferenceCatalog(source)

    @Test fun onlyTheExpectedReferencesReachTheDirectory() {
        val rows = JSONArray(source).items()
        val counts = catalog.entries.groupingBy { it.access }.eachCount()
        assertEquals(36, counts[SiteAccess.MANUAL])
        assertEquals(3, counts[SiteAccess.SHORT])
        assertEquals(6, counts[SiteAccess.HISTORICAL])
        assertEquals(45, catalog.entries.size)
        val visible = catalog.entries.map { it.name }.toSet()
        val statuses = SiteAccess.entries.map { it.code }
        assertEquals(rows.filter { it.text("status") in statuses }.map { it.text("name") }.toSet(), visible)
        assertTrue(rows.filter { it.text("name") in visible }.all { it.text("url").isBlank() })
        assertTrue(rows.filter { it.text("status") == "excluded" }.none { it.text("name") in visible })
        assertTrue(visible.intersect(sites.map { it.name }.toSet()).isEmpty())
    }

    @Test fun aliasesAreSearchTermsAndNeverPreloadedAddresses() {
        for (entry in catalog.entries) {
            assertTrue(entry.name, entry in catalog.search(entry.name))
            for (alias in entry.aliases) {
                assertFalse(alias.contains("://"))
                assertTrue(alias, entry in catalog.search(alias.uppercase()))
            }
        }
        assertEquals("Anime FLV", catalog.search("anime-flv").single().name)
        assertEquals("SAPO Vídeos", catalog.search("sapo videos").single().name)
        assertEquals("Musical.ly", catalog.search("Musically").single().name)
        assertEquals(2, catalog.search("bit.ly", SiteAccess.SHORT).size)
        assertTrue(catalog.search("Vine", SiteAccess.MANUAL).isEmpty())
        assertTrue(catalog.search("Kill Virus").isEmpty())
    }

    @Test fun historicalEntriesExplainChangesAndOfferOnlyAnActiveCatalogName() {
        for (entry in catalog.entries) {
            if (entry.access != SiteAccess.HISTORICAL) {
                assertNull(entry.alternative)
                continue
            }
            assertTrue(entry.name, entry.notice.isNotBlank())
            assertTrue(entry.name, entry.notice in uiCatalog)
            assertTrue(entry.name, entry.alternative in sites)
            assertFalse(entry.notice.contains("://"))
            assertNotEquals(entry.name, entry.alternative?.name)
        }
        assertEquals("TikTok", catalog.search("musical.ly").single().alternative?.name)
    }

    @Test fun submitRequiresAnExplicitPublicUrlButDoesNotDemandTheOriginalDomain() {
        val other = "https://media.example.org/releases/art.mp4?id=7#t=12"
        assertEquals(other, catalog.submittedUrl("  $other  "))
        assertEquals("https://www.youtube.com/watch?v=example",
            catalog.submittedUrl("https://www.youtube.com/watch?v=example"))
        for (invalid in listOf(
            "", "example.org/file.mp3", "http://example.org/file", "javascript:alert(1)",
            "file:///secret", "https://127.0.0.1/file", "https://user:secret@example.org/",
            "https://example.org/?access_token=private", "https://example.org/kit.apk",
            "https://example.org/one https://example.org/two"
        )) assertNull(invalid, catalog.submittedUrl(invalid))
    }

    @Test fun retiredAndShortHostsNeverOpenEvenThroughSubdomains() {
        val sample = ReferenceCatalog("""[
            {"name":"Retired service","status":"historical","url":"","aliases":["old.example.org"]},
            {"name":"Unknown redirect","status":"short","url":"","aliases":["short.example.org"]},
            {"name":"Manual name","status":"manual","url":"","aliases":["clips.example.org"]},
            {"name":"Excluded","status":"excluded","url":"","aliases":[]},
            {"name":"Invalid","status":"manual","url":"https://unexpected.example.org","aliases":[]}
        ]""")
        assertEquals(3, sample.entries.size)
        for (source in listOf("https://OLD.example.org/1", "https://sub.old.example.org/v/3",
            "https://short.example.org/2", "https://sub.short.example.org/2")) {
            assertNull(source, sample.submittedUrl(source))
            assertEquals(1, sample.search(source).size)
        }
        for (accepted in listOf("https://new.example.org/clip.mp4",
            "https://clips.example.org/clip", "https://old.example.org.other.example.net/clip")) {
            assertEquals(accepted, sample.submittedUrl(accepted))
        }
    }
}
