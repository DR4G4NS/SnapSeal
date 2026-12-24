package org.snapseal.nativeapp

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import org.junit.Assert.*
import org.junit.Test

class BrowserDaysTest {
    private val zone = ZoneId.of("America/New_York")
    private fun entry(name: String, utc: String) =
        BrowserEntry("https://example.invalid/$name", name, Instant.parse(utc).toEpochMilli())

    @Test fun calendarGroupsUseLocalMidnightAndKeepTheRepeatedHourTogether() {
        // The two visits at local 01:30 are an hour apart in UTC.
        val older = entry("Older", "2026-11-01T03:59:00Z")
        val first = entry("First", "2026-11-01T05:30:00Z")
        val repeat = entry("Repeat", "2026-11-01T06:30:00Z")
        val later = entry("Later", "2026-11-02T04:59:00Z")
        val today = entry("Today", "2026-11-02T05:00:00Z")
        val rows = browserRows(listOf(older, today, first, repeat, later), true, zone)
        assertEquals(listOf(
            BrowserRow.Day(LocalDate.of(2026, 11, 2)), BrowserRow.Page(today),
            BrowserRow.Day(LocalDate.of(2026, 11, 1)), BrowserRow.Page(later),
            BrowserRow.Page(repeat), BrowserRow.Page(first),
            BrowserRow.Day(LocalDate.of(2026, 10, 31)), BrowserRow.Page(older)
        ), rows)
    }

    @Test fun todayYesterdayAndOlderDatesFollowTheInterfaceLocale() {
        val today = LocalDate.of(2026, 1, 1)
        val labels = BrowserDayLabels(today, Locale.US, "Today", "Yesterday")
        assertEquals("Today", labels.title(today))
        assertEquals("Yesterday", labels.title(LocalDate.of(2025, 12, 31)))
        assertTrue(labels.title(today.minusDays(2)).contains("2025"))
        assertNotEquals(labels.title(today.minusDays(2)),
            BrowserDayLabels(today, Locale.forLanguageTag("pt-BR"), "Hoje", "Ontem").title(today.minusDays(2)))
    }

    @Test fun bookmarksKeepTheirOrderAndFilteringLeavesNoOrphanHeaders() {
        val first = entry("Item", "2026-03-08T05:00:00Z")
        val last = entry("Other", "2026-03-10T18:00:00Z")
        assertTrue(browserRows(emptyList(), true, zone).isEmpty())
        assertEquals(listOf(BrowserRow.Page(first), BrowserRow.Page(last)), browserRows(listOf(first, last), false))
        val filtered = browserRows(listOf(first, last).filter { it.title == "Item" }, true, zone)
        assertEquals(listOf(BrowserRow.Day(LocalDate.of(2026, 3, 8)), BrowserRow.Page(first)), filtered)
    }

    @Test fun triStateReflectsOnlyVisibleUrls() {
        val photos = entry("Photo", "2026-12-13T06:30:00Z")
        val audio = entry("Audio", "2026-12-13T06:00:00Z")
        val visible = listOf(photos, audio)
        val picked = setOf(photos.url, "https://example.invalid/hidden")
        assertEquals(BrowserSelection.NONE, browserSelection(emptyList(), picked))
        assertEquals(BrowserSelection.NONE, browserSelection(listOf(audio), picked))
        assertEquals(BrowserSelection.PARTIAL, browserSelection(visible, picked))
        assertEquals(BrowserSelection.ALL, browserSelection(listOf(photos), picked))
        assertEquals(BrowserSelection.ALL, browserSelection(visible, picked + audio.url))
    }
}
