package org.snapseal.nativeapp

import java.io.IOException
import java.time.Duration
import kotlin.math.roundToLong
import org.jsoup.nodes.Element

internal const val DASH_MEDIA_LIMIT = 19_999 // Plus one initialization fragment.
private const val MAX_SECONDS = 864_000L
private const val NANOS = 1_000_000_000L
private const val MAX_TICK = 2_000_000_000_000_000L

internal fun invalidDash(): Nothing = throw IOException("Formato no disponible.")
internal fun Element.dashChildren(name: String) = children().filter { it.tagName().substringAfter(':') == name }
internal fun Element.dashChild(name: String): Element? {
    val matches = dashChildren(name)
    if (matches.size > 1) invalidDash()
    return matches.firstOrNull()
}

internal fun dashNumber(raw: String, max: Long = 1_000_000_000_000_000L): Long {
    if (raw.length !in 1..19 || raw.any { it !in '0'..'9' }) invalidDash()
    return raw.toLongOrNull()?.takeIf { it <= max } ?: invalidDash()
}

private fun Element.durationNanos(key: String, zero: Boolean = false): Long? {
    if (!hasAttr(key)) return null
    val raw = attr(key)
    if (raw.length !in 3..64 || !raw.startsWith('P') || raw.any { it == '-' || it == '+' }) invalidDash()
    val nanos = runCatching { Duration.parse(raw).toNanos() }.getOrNull() ?: invalidDash()
    if (nanos !in (if (zero) 0L else 1L)..MAX_SECONDS * NANOS) invalidDash()
    return nanos
}

/** MPD time includes the period start. Segment media time uses its own origin and timescale. */
internal fun dashPeriodNanos(mpd: Element, period: Element): Long? {
    val total = mpd.durationNanos("mediaPresentationDuration")
    val start = period.durationNanos("start", zero = true) ?: 0L
    val length = period.durationNanos("duration")
    if (total == null) return length
    val available = total - start
    if (available <= 0 || length != null && length > available) invalidDash()
    return length ?: available
}

internal data class DashPoint(val index: Int, val number: Long, val time: Long, val seconds: Double)

/** Expand a single static addressing scheme in integer ticks. Only the playback duration
 * used for progress is a Double. Skipping pre-roll must not renumber URLs or list slots. */
internal class NativeDashClock(
    private val layers: List<Element>,
    private val periodNanos: Long?,
    lastNumber: Long?
) {
    private fun field(name: String) = layers.firstOrNull { it.hasAttr(name) }?.attr(name)?.let { dashNumber(it) }
    private val scale = (field("timescale") ?: 1L).takeIf { it in 1L..NANOS } ?: invalidDash()
    private val offset = field("presentationTimeOffset") ?: 0L
    private val first = field("startNumber") ?: 1L
    private val last = field("endNumber")?.also { if (lastNumber != null && lastNumber != it) invalidDash() }
        ?: lastNumber
    // Multiplying the whole nanosecond duration by the scale could overflow even for a short film.
    private val end = periodNanos?.let {
        offset + (it / NANOS) * scale + ((it % NANOS) * scale + NANOS - 1L) / NANOS
    }

    private fun countUntil(start: Long, stop: Long, step: Long): Long {
        if (stop <= start || step <= 0L) invalidDash()
        return (stop - start - 1L) / step + 1L
    }

    /** Keep a gap in a subtitle timeline. Summing previous durations would
     * move every following local cue earlier by the length of that gap. */
    fun subtitlePart(url: String, point: DashPoint): SubtitlePart {
        val seconds = (point.time - offset).coerceAtLeast(0L).toDouble() / scale
        return SubtitlePart(url, (seconds * 1000).roundToLong(), ((seconds + point.seconds) * 1000).roundToLong())
    }

    fun points(listSize: Int? = null): List<DashPoint> {
        if (listSize != null && listSize !in 1..DASH_MEDIA_LIMIT) invalidDash()
        val total = last?.let { it - first + 1L }
        if (total != null && (total !in 1L..DASH_MEDIA_LIMIT.toLong() ||
                listSize != null && total != listSize.toLong())) invalidDash()
        val limit = total ?: listSize?.toLong()
        val timeline = layers.firstNotNullOfOrNull { it.dashChild("SegmentTimeline") }
        val step = field("duration")
        if (step != null && step <= 0L) invalidDash()
        val result = ArrayList<DashPoint>()
        var ordinal = 0
        var cursor = 0L
        fun emit(duration: Long, count: Long) {
            if (count !in 1..(DASH_MEDIA_LIMIT - ordinal).toLong() || duration <= 0L ||
                duration > MAX_SECONDS * scale || cursor > MAX_TICK ||
                count > (MAX_TICK - cursor) / duration) invalidDash()
            repeat(count.toInt()) {
                val time = cursor
                cursor += duration
                val index = ordinal++
                if (cursor <= offset || end != null && time >= end || limit != null && index >= limit) return@repeat
                if (cursor - offset > MAX_SECONDS * scale && end == null) invalidDash()
                val from = maxOf(time, offset)
                val whole = (cursor - from).toDouble() / scale
                val length = if (periodNanos == null || end == null || cursor < end) whole else {
                    val remaining = periodNanos.toDouble() / NANOS - (from - offset).toDouble() / scale
                    minOf(whole, remaining)
                }
                if (length <= 0.0) invalidDash()
                result += DashPoint(index, first + index, time, length)
            }
        }

        if (timeline == null) {
            if (step == null) {
                // A URL list can specify a finite sequence without per-entry timing.
                if (listSize == null || offset != 0L) invalidDash()
                return List(listSize) { DashPoint(it, first + it, 0, 0.0) }
            }
            cursor = offset
            val timed = end?.let { countUntil(offset, it, step) }
            val count = when {
                listSize != null -> listSize.toLong()
                timed != null && limit != null -> minOf(timed, limit)
                else -> timed ?: limit ?: invalidDash()
            }
            emit(step, count)
        } else {
            val entries = timeline.dashChildren("S")
            if (entries.size !in 1..DASH_MEDIA_LIMIT) invalidDash()
            for ((n, entry) in entries.withIndex()) {
                if (entry.hasAttr("t")) {
                    val stamp = dashNumber(entry.attr("t"))
                    if (stamp < cursor) invalidDash()
                    cursor = stamp
                }
                if (entry.hasAttr("n") && dashNumber(entry.attr("n")) != first + ordinal) invalidDash()
                val duration = dashNumber(entry.attr("d")).takeIf { it > 0 } ?: invalidDash()
                val count = when {
                    !entry.hasAttr("r") -> 1L
                    entry.attr("r") != "-1" -> dashNumber(entry.attr("r"), DASH_MEDIA_LIMIT - 1L) + 1L
                    n < entries.lastIndex -> {
                        val until = dashNumber(entries[n + 1].attr("t"))
                        // The next explicit run must not overlap a partially repeated segment.
                        if ((until - cursor) % duration != 0L) invalidDash()
                        countUntil(cursor, until, duration)
                    }
                    else -> {
                        val remaining = limit?.minus(ordinal)
                        val timed = end?.let { countUntil(cursor, it, duration) }
                        if (timed != null && remaining != null) minOf(timed, remaining)
                        else timed ?: remaining ?: invalidDash()
                    }
                }
                emit(duration, count)
            }
            if (listSize != null && ordinal != listSize) invalidDash()
        }
        if (result.isEmpty()) invalidDash()
        return result
    }
}
