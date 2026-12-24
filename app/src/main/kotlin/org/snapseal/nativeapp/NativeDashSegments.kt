package org.snapseal.nativeapp

import java.net.URI
import java.util.Locale
import org.jsoup.nodes.Element

/** A small manifest can otherwise expand to 100,000 copies of a very long base URL. */
internal class NativeDashBudget {
    private var pieces = 100_000
    private var characters = 16 * 1024 * 1024
    fun consume(url: String) {
        characters -= url.length
        if (--pieces < 0 || characters < 0) throw NativeLimit()
    }
}

internal fun dashAddress(parent: String, value: String): String {
    val raw = value.trim()
    if (raw.length !in 1..8192 || '#' in raw || '\\' in raw) invalidDash()
    // java.net.URI.resolve("?q") removes the last component of the parent path.
    val address = runCatching {
        if (raw.startsWith('?')) parent.substringBefore('?') + raw else URI(parent).resolve(raw).toString()
    }.getOrNull()?.let(::publicAsset) ?: invalidDash()
    val path = URI(address).path.orEmpty()
    if (path.any { it.isISOControl() || it == '\\' } ||
        path.split('/').any { it == ".." || it == "." }) invalidDash()
    return address
}

internal fun Element.dashBase(parent: String): String {
    val bases = dashChildren("BaseURL")
    if (bases.size > 16) invalidDash()
    // Preserve source order. Validate mirrors but never retry a refusal with another one.
    return bases.map {
        if (it.childrenSize() != 0) invalidDash()
        dashAddress(parent, it.wholeText())
    }.firstOrNull() ?: parent
}

internal fun Element.dashRange(key: String): NativeHlsRange? {
    if (!hasAttr(key)) return null
    val raw = attr(key)
    if (raw.length !in 3..39) invalidDash()
    val start = dashNumber(raw.substringBefore('-'), Long.MAX_VALUE - 1)
    val end = dashNumber(raw.substringAfter('-', ""), Long.MAX_VALUE - 1)
    if (end < start || end - start >= NATIVE_HLS_FRAGMENT_LIMIT) invalidDash()
    return NativeHlsRange(start, end - start + 1)
}

private val variable = Regex("""(RepresentationID|Bandwidth|Time|Number)(?:%0([1-9][0-9]?)([diouxX]))?""")
private val safeId = Regex("[a-zA-Z0-9_.-]{1,128}")

/** Parse once so adjacent identifiers and escaped dollar signs are not ambiguous. */
private class DashTemplate(input: String, name: String, bandwidth: String) {
    private val pieces = ArrayList<(DashPoint) -> String>()
    init {
        if (input.length !in 1..2048) invalidDash()
        var cursor = 0
        while (cursor < input.length) {
            val start = input.indexOf('$', cursor).let { if (it < 0) input.length else it }
            if (start > cursor) {
                val plain = input.substring(cursor, start)
                pieces.add { plain }
            }
            if (start == input.length) break
            val close = input.indexOf('$', start + 1)
            if (close < 0 || pieces.size > 64) invalidDash()
            cursor = close + 1
            if (close == start + 1) {
                pieces.add { "$" }
                continue
            }
            val parsed = variable.matchEntire(input.substring(start + 1, close)) ?: invalidDash()
            val (field, width, format) = parsed.destructured
            val digits = width.toIntOrNull() ?: 0
            if (digits > 19) invalidDash()
            if (field == "RepresentationID") {
                if (!safeId.matches(name) || name == "." || name == "..") invalidDash()
                if (digits != 0 && (format != "d" || name.any { it !in '0'..'9' })) invalidDash()
                pieces.add { name.padStart(digits, '0') }
                continue
            }
            val rate = if (field == "Bandwidth") dashNumber(bandwidth) else 0
            val radix = when (format) { "x", "X" -> 16; "o" -> 8; else -> 10 }
            pieces.add { point ->
                val number = when (field) { "Time" -> point.time; "Number" -> point.number; else -> rate }
                val text = number.toString(radix).padStart(digits, '0')
                if (format == "X") text.uppercase(Locale.ROOT) else text
            }
        }
    }

    fun expand(point: DashPoint) = buildString { pieces.forEach { append(it(point)) } }
}

private val segmentTypes = setOf("SegmentList", "SegmentTemplate", "SegmentBase")
internal data class DashCaptionSource(val url: String, val parts: List<SubtitlePart> = emptyList())
private val otherContainers = setOf("mkv", "avi", "ogg", "mp3", "wav", "aac", "ts", "m2ts", "m3u8", "ac3", "ec3", "eac3")
private val mp4Extensions = setOf("mp4", "m4s", "m4a", "m4v", "cmfa", "cmfv")

internal fun URI.dashResource(webm: Boolean = false) = path.orEmpty().let { path ->
    val ext = path.substringAfterLast('.', "").lowercase(Locale.ROOT)
    path.isNotEmpty() && !path.endsWith('/') && when (ext) {
        "webm", "weba" -> webm
        in mp4Extensions -> !webm
        else -> ext !in otherContainers
    }
}

/** Layers are ordered representation, adaptation, period. An inherited SegmentURL
 * sequence is replaced as a whole, never appended to a child's own sequence. */
internal class NativeDashSegments(
    source: String,
    private val base: String,
    private val levels: List<Element>,
    private val periodNanos: Long?,
    private val budget: NativeDashBudget,
    private val webm: Boolean = false
) {
    private val layers = levels.mapNotNull { level ->
        val descriptions = level.children().filter { it.tagName().substringAfter(':') in segmentTypes }
        if (descriptions.size > 1) invalidDash()
        descriptions.firstOrNull()
    }
    private val parts = ArrayList<NativeHlsPart>()
    private val ends = mutableMapOf<URI, Long>()
    private val manifest = URI(source)
    private var known = 0L

    private fun append(part: NativeHlsPart) {
        val url = part.url
        val resource = URI(url)
        if (resource == manifest || !resource.dashResource(webm)) invalidDash()
        val range = part.range
        val previous = ends[resource]
        if (previous != null && (range == null || range.start <= previous)) invalidDash()
        ends[resource] = range?.end ?: Long.MAX_VALUE
        if (range != null) {
            known += range.length
            if (known > NATIVE_HLS_OUTPUT_LIMIT) throw NativeLimit()
        }
        budget.consume(url)
        parts.add(part)
    }

    private fun reference(element: Element, init: Boolean, duration: Double): NativeHlsPart {
        val field = if (init) "sourceURL" else "media"
        val range = element.dashRange(if (init) "range" else "mediaRange")
        val url = when {
            element.hasAttr(field) -> dashAddress(base, element.attr(field))
            range != null -> base
            else -> invalidDash()
        }
        return NativeHlsPart(url, range, duration, init)
    }

    private fun lastNumber(): Long? {
        for (level in levels) {
            val last = level.dashChildren("SupplementalProperty").filter {
                it.attr("schemeIdUri") == "urn:mpeg:dash:last-segment-number:2016"
            }
            if (last.size > 1) invalidDash()
            if (last.isNotEmpty()) return dashNumber(last.first().attr("value"))
        }
        return null
    }

    private fun initialize(name: String, bandwidth: String, first: DashPoint, template: Boolean) {
        val level = layers.firstOrNull { it.hasAttr("initialization") || it.dashChild("Initialization") != null }
            ?: invalidDash()
        val item = level.dashChild("Initialization")
        if (!level.hasAttr("initialization")) {
            append(reference(item ?: invalidDash(), true, 0.0))
        } else {
            if (!template || item != null) invalidDash()
            val pattern = DashTemplate(level.attr("initialization"), name, bandwidth)
            append(NativeHlsPart(dashAddress(base, pattern.expand(first)), null, 0.0, true))
        }
    }

    private fun segmentUrls() = layers.firstNotNullOfOrNull { layer ->
        layer.dashChildren("SegmentURL").takeIf { it.isNotEmpty() }
    } ?: invalidDash()

    private fun template(name: String, bandwidth: String): DashTemplate {
        val pattern = layers.firstOrNull { it.hasAttr("media") }?.attr("media") ?: invalidDash()
        return DashTemplate(pattern, name, bandwidth)
    }

    fun caption(name: String, bandwidth: String, format: String, embedded: Boolean): DashCaptionSource? {
        val mp4 = format == DASH_WVTT || format == DASH_STPP
        val resource = URI(base)
        if (layers.isEmpty()) {
            if (mp4 || resource == manifest || resource.path.orEmpty().endsWith('/')) return null
            return DashCaptionSource(base)
        }
        if (embedded || format == DASH_TTML) return null
        val single = layers.singleOrNull()?.takeIf { it.tagName().substringAfter(':') == "SegmentBase" }
        if (single != null) {
            if (!mp4 || single.attr("presentationTimeOffset") !in setOf("", "0")) return null
            val init = single.dashChild("Initialization") ?: return null
            val span = init.dashRange("range") ?: return null
            single.dashRange("indexRange")
            if (span.start != 0L || span.length >= DASH_TEXT_LIMIT || init.hasAttr("sourceURL") ||
                resource == manifest || !resource.dashResource()) return null
            return DashCaptionSource(base)
        }
        return subtitles(name, bandwidth, mp4)
    }

    /** For MP4 keep the initialization separate from the timed fragments.
     * The text transport reads only whole resources and never sends ranges. */
    private fun subtitles(name: String, bandwidth: String, mp4: Boolean): DashCaptionSource? {
        val kind = layers.map { it.tagName().substringAfter(':') }.distinct().singleOrNull() ?: return null
        if (kind != "SegmentTemplate" && kind != "SegmentList") return null
        if (mp4 && layers.any { it.attr("presentationTimeOffset") !in setOf("", "0") }) return null
        if (!mp4 && layers.any {
                it.hasAttr("initialization") || it.dashChild("Initialization") != null
            }) return null
        val clock = NativeDashClock(layers, periodNanos, lastNumber())
        val urls = if (kind == "SegmentList") segmentUrls() else null
        val media = if (urls == null) template(name, bandwidth) else null
        val points = clock.points(urls?.size)
        if (points.size > 1_000) return null
        val init = if (!mp4) null else {
            initialize(name, bandwidth, points.first(), urls == null)
            parts.single().takeIf { it.range == null }?.url ?: return null
        }
        val timings = points.map { point ->
            val part = if (urls != null) reference(urls[point.index], false, point.seconds) else
                NativeHlsPart(dashAddress(base, checkNotNull(media).expand(point)), null, point.seconds)
            val ext = URI(part.url).path.orEmpty().substringAfterLast('.', "").lowercase(Locale.ROOT)
            if (part.range != null || !mp4 && ext !in setOf("vtt", "webvtt")) return null
            append(part)
            val caption = clock.subtitlePart(part.url, point)
            if (caption.endMs <= caption.startMs || caption.endMs > 604_800_000L) return null
            caption
        }
        return DashCaptionSource(init ?: timings.first().url, timings)
    }

    fun build(name: String, bandwidth: String): List<NativeHlsPart> {
        val kinds = layers.map { it.tagName().substringAfter(':') }.distinct()
        if (kinds.size > 1) invalidDash()
        val kind = kinds.firstOrNull() ?: return emptyList()
        if (kind == "SegmentBase") {
            // A complete progressive MP4 already contains its own initialization and index.
            for (layer in layers) {
                layer.dashRange("indexRange")
                layer.dashChild("Initialization")?.let {
                    it.dashRange("range")
                    if (it.hasAttr("sourceURL") && dashAddress(base, it.attr("sourceURL")) != base) invalidDash()
                }
            }
            return emptyList()
        }
        val clock = NativeDashClock(layers, periodNanos, lastNumber())
        if (kind == "SegmentList") {
            val urls = segmentUrls()
            val points = clock.points(urls.size)
            initialize(name, bandwidth, points.first(), false)
            for (point in points) append(reference(urls[point.index], false, point.seconds))
        } else {
            val media = template(name, bandwidth)
            val points = clock.points()
            initialize(name, bandwidth, points.first(), true)
            for (point in points) {
                val url = dashAddress(base, media.expand(point))
                append(NativeHlsPart(url, null, point.seconds))
            }
        }
        return parts
    }
}
