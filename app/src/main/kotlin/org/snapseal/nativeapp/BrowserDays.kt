package org.snapseal.nativeapp

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/** Date headings are presentation only. Only page URLs participate in selection. */
internal sealed interface BrowserRow {
    data class Day(val date: LocalDate) : BrowserRow
    data class Page(val record: BrowserEntry) : BrowserRow
}

internal fun browserRows(
    records: List<BrowserEntry>, history: Boolean, zone: ZoneId = ZoneId.systemDefault()
): List<BrowserRow> = buildList {
    if (!history) {
        records.forEach { add(BrowserRow.Page(it)) }
        return@buildList
    }
    var previous: LocalDate? = null
    for (record in records.sortedByDescending { it.time }) {
        val day = Instant.ofEpochMilli(record.time).atZone(zone).toLocalDate()
        if (day != previous) add(BrowserRow.Day(day))
        add(BrowserRow.Page(record))
        previous = day
    }
}

/** Compare civil dates. The previous day can be 23 or 25 hours long. */
internal class BrowserDayLabels(
    private val today: LocalDate,
    locale: Locale,
    private val todayLabel: String,
    private val yesterdayLabel: String
) {
    private val full = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale)
    fun title(date: LocalDate): String = when (date) {
        today -> todayLabel
        today.minusDays(1) -> yesterdayLabel
        else -> date.format(full)
    }
}

internal enum class BrowserSelection { NONE, PARTIAL, ALL }

internal fun browserSelection(visible: List<BrowserEntry>, selected: Set<String>): BrowserSelection {
    val count = visible.count { it.url in selected }
    return when {
        count == 0 -> BrowserSelection.NONE
        count == visible.size -> BrowserSelection.ALL
        else -> BrowserSelection.PARTIAL
    }
}
