package org.snapseal.nativeapp

import java.io.IOException
import java.net.URI
import kotlin.coroutines.CoroutineContext
import kotlin.math.roundToLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal class NativeTextBlock(val bytes: ByteArray, val revision: ByteArray)
internal typealias HlsTextRangeFetch = suspend (String, NativeHlsRange, Map<String, String>) -> NativeTextBlock
internal class NativeTextDocument(val url: String, val text: String)
internal typealias HlsTextIndexFetch = suspend (String, Int, Map<String, String>) -> NativeTextDocument

/** One explicitly selected, public subtitle rendition. No nested manifests,
 * media requests, keys or clock discontinuities. */
internal object NativeHlsText {
    private const val MAX_BYTES = 8_000_000
    private const val MAX_PARTS = 1_000
    private const val MAX_MS = 604_800_000L
    private const val WRAP = 1L shl 33
    private const val STAMP = """(?:[0-9]{2,3}:)?[0-5][0-9]:[0-5][0-9]\.[0-9]{3}"""
    private val timestamp = Regex(STAMP)
    private val timing = Regex("""($STAMP)[ \t]+-->[ \t]+($STAMP)(?:[ \t]+(.+))?""")
    private val inlineTime = Regex("""<($STAMP)>""")
    private val pts = Regex("[0-9]{1,10}")

    suspend fun read(
        url: String, headers: Map<String, String>, dashParts: List<SubtitlePart> = emptyList(),
        parent: Map<String, String> = emptyMap(),
        preserveDirect: Boolean = false, rangeFetch: HlsTextRangeFetch? = null,
        indexFetch: HlsTextIndexFetch? = null,
        fetch: suspend (String, Int, Map<String, String>) -> String = NativeHls.client::transferDocument
    ): String = withContext(Dispatchers.Default) {
        val context = coroutineContext
        var remaining = MAX_BYTES
        val revisions = HashMap<String, ByteArray>()
        var base = hlsPublicUrl(url)
        suspend fun request(address: String, range: NativeHlsRange? = null, index: Boolean = false): String {
            context.ensureActive()
            if (remaining <= 0) throw NativeLimit()
            val path = hlsPublicUrl(address)
            val props = hlsHeaders(path, headers)
            val text = try {
                if (index && indexFetch != null) {
                    // Relative URIs belong to the effective playlist, which
                    // can be on a different HTTPS origin after a redirect.
                    val response = indexFetch(path, remaining, props)
                    base = hlsPublicUrl(response.url)
                    response.text
                } else if (range == null) fetch(path, remaining, props)
                else {
                    if (range.length > remaining) throw NativeLimit()
                    val block = rangeFetch?.invoke(path, range, props) ?: invalid()
                    if (block.bytes.size.toLong() != range.length || block.revision.size != 32 ||
                        revisions[path]?.contentEquals(block.revision) == false) invalid()
                    revisions[path] = block.revision
                    block.bytes.toString(Charsets.UTF_8)
                }
            } catch (failure: IOException) {
                context.ensureActive()
                throw failure
            }
            context.ensureActive()
            remaining -= bytes(text, remaining, context)
            return text.removePrefix("\uFEFF")
        }
        val track = Track(context)
        if (dashParts.isNotEmpty()) {
            if (dashParts.size > MAX_PARTS || dashParts.first().url != base) invalid()
            var edge = 0L
            for (part in dashParts) {
                if (part.startMs < edge || part.endMs <= part.startMs || part.endMs > MAX_MS) invalid()
                track.append(request(part.url), part.startMs, part.endMs)
                edge = part.endMs
            }
            return@withContext track.render()
        }
        val document = request(base, index = true)
        // An adapter can describe both a finished WebVTT file and its HLS
        // rendition as "vtt". Preserve a direct document without re-timing it.
        if (preserveDirect && !document.startsWith("#EXTM3U")) return@withContext document
        if (document.startsWith("#EXTM3U")) {
            val plan = parseNativeHls(document, base, parent) { context.ensureActive() }
            if (!plan.ended || plan.master || plan.audio.isNotEmpty() || plan.parts.isEmpty()) invalid()
            val first = plan.parts.first()
            if (plan.parts.size > MAX_PARTS + (if (first.init) 1 else 0)) throw NativeLimit()
            checkResources(plan.parts, remaining, rangeFetch != null)
            // The ordinary media parser can concatenate independent video
            // segments. A text track requires a single, verifiable time base.
            document.lineSequence().forEach { line ->
                context.ensureActive()
                val row = line.trim()
                when (row.substringBefore(':').trim().uppercase()) {
                    "#EXT-X-DISCONTINUITY", "#EXT-X-PART", "#EXT-X-PRELOAD-HINT", "#EXT-X-MEDIA",
                    "#EXT-X-I-FRAME-STREAM-INF", "#EXT-X-PART-INF" -> invalid()
                    "#EXT-X-DISCONTINUITY-SEQUENCE" -> if (row.substringAfter(':').trim() != "0") invalid()
                    "#EXT-X-PLAYLIST-TYPE" -> if (!row.substringAfter(':').trim().equals("VOD", true)) invalid()
                }
            }
            var elapsed = 0.0
            for (part in plan.parts) {
                if (part.init) {
                    track.append(request(part.url, part.range), 0L, null, init = true)
                    continue
                }
                val begin = elapsed.roundToLong()
                elapsed += part.duration * 1000.0
                val end = elapsed.roundToLong()
                if (end <= begin) invalid()
                track.append(request(part.url, part.range), begin, end)
            }
        } else track.append(document, 0, null)
        track.render()
    }

    private fun invalid(): Nothing = throw IOException("Subtítulos no disponibles.")

    // An initialization section or a range must identify a text resource.
    // Reject overlaps, mixed full/sliced reads and known overflows before
    // requesting even the first fragment. Offsets are bytes, not characters.
    private fun checkResources(parts: List<NativeHlsPart>, remaining: Int, allowRanges: Boolean) {
        val ends = HashMap<String, Long>()
        val whole = HashSet<String>()
        var known = 0L
        for (part in parts) {
            val range = part.range
            if (part.init || range != null) {
                val extension = URI(part.url).path.orEmpty().substringAfterLast('.', "").lowercase()
                if (extension != "vtt" && extension != "webvtt") invalid()
            }
            if (range == null) {
                if (part.url in ends) invalid()
                whole += part.url
            } else {
                if (!allowRanges || part.url in whole || range.start <= (ends[part.url] ?: -1L)) invalid()
                ends[part.url] = range.end
                known += range.length
                if (known > remaining) throw NativeLimit()
            }
        }
    }

    /** Bound UTF-8 bytes, not Kotlin's UTF-16 code units. Also validate the
     * injected transport and reject binary data or lossy decoding. */
    private fun bytes(text: String, limit: Int, context: CoroutineContext): Int {
        if (text.length > limit) throw NativeLimit()
        var total = 0
        var index = 0
        var line = 0
        var checkpoint = 0
        while (index < text.length) {
            if (index >= checkpoint) {
                context.ensureActive()
                checkpoint = index + 4096
            }
            val c = text[index++]
            if (c == '\n' || c == '\r') line = 0 else if (++line > 65_536) throw NativeLimit()
            total += when {
                c == '\uFFFD' || c < ' ' && c != '\t' && c != '\n' && c != '\r' -> invalid()
                c.code < 128 -> 1
                c.code < 2048 -> 2
                c.isHighSurrogate() -> {
                    if (index >= text.length || !text[index++].isLowSurrogate()) invalid()
                    4
                }
                c.isLowSurrogate() -> invalid()
                else -> 3
            }
            if (total > limit) throw NativeLimit()
        }
        return total
    }

    private data class Clock(val local: Long, val ticks: Long)
    private data class Body(val settings: String, val text: String)
    private data class Cue(val start: Long, val end: Long, val id: String, val body: Body, val edge: Long)

    private fun millis(raw: String): Long {
        if (!timestamp.matches(raw)) invalid()
        val s = raw.length
        val hours = if (s > 9) raw.substring(0, s - 10).toLong() else 0L
        val minutes = raw.substring(s - 9, s - 7).toLong()
        val seconds = raw.substring(s - 6, s - 4).toLong()
        val ms = ((hours * 60 + minutes) * 60 + seconds) * 1000 + raw.takeLast(3).toLong()
        return ms.takeIf { it <= MAX_MS } ?: invalid()
    }

    internal fun stamp(ms: Long): String {
        if (ms !in 0..MAX_MS) invalid()
        fun Long.digits(width: Int = 2) = toString().padStart(width, '0')
        return (ms / 3_600_000).digits() + ":" + (ms / 60_000 % 60).digits() + ":" +
            (ms / 1000 % 60).digits() + "." + (ms % 1000).digits(3)
    }

    private fun clock(line: String): Clock {
        if (!line.substringBefore('=').trim().equals("X-TIMESTAMP-MAP", true)) invalid()
        val fields = line.substringAfter('=', "").split(',', limit = 3)
        if (fields.size != 2) invalid()
        var local: Long? = null
        var ticks: Long? = null
        for (field in fields) {
            val value = field.substringAfter(':', "").trim()
            when (field.substringBefore(':').trim().uppercase()) {
                "LOCAL" -> local = millis(value)
                "MPEGTS" -> {
                    if (!pts.matches(value)) invalid()
                    ticks = value.toLong().takeIf { it < WRAP } ?: invalid()
                }
                else -> invalid()
            }
        }
        return Clock(local ?: invalid(), ticks ?: invalid())
    }

    private class Track(private val context: CoroutineContext) {
        private var epoch: Long? = null
        private var commonHeader = false
        private var commonClock: Clock? = null
        private val styles = linkedSetOf<String>()
        private val cues = ArrayList<Cue>()
        private var previousPart: Map<Body, Cue> = emptyMap()

        fun append(raw: String, begin: Long, end: Long?, init: Boolean = false) {
            val lines = raw.lineSequence().iterator()
            fun next(): String {
                context.ensureActive()
                if (!lines.hasNext()) invalid()
                return lines.next()
            }
            var mapping = commonClock
            if (commonHeader) {
                if (init || raw.startsWith("WEBVTT") || raw.startsWith("#EXTM3U")) invalid()
            } else {
                val signature = next()
                if (!(signature == "WEBVTT" || signature.startsWith("WEBVTT ") ||
                        signature.startsWith("WEBVTT\t")) || "-->" in signature) invalid()
                while (lines.hasNext()) {
                    val header = next().trim()
                    if (header.isEmpty()) break
                    if ("-->" in header) invalid()
                    if (header.startsWith("X-TIMESTAMP-MAP", true)) {
                        if (mapping != null) invalid()
                        mapping = clock(header)
                    }
                }
            }
            val segment = ArrayList<Cue>()
            fun block(): String = buildString {
                while (lines.hasNext()) {
                    val row = next()
                    if (row.isBlank()) break
                    if ("-->" in row) invalid()
                    if (isNotEmpty()) append('\n')
                    if (length + row.length > 65_536) throw NativeLimit()
                    append(row)
                }
            }
            while (lines.hasNext()) {
                val first = next()
                if (first.isBlank()) continue
                if (first == "NOTE" || first.startsWith("NOTE ") || first.startsWith("NOTE\t")) {
                    while (lines.hasNext() && next().isNotBlank()) Unit
                    continue
                }
                if (first == "STYLE" || first == "REGION") {
                    if (segment.isNotEmpty()) invalid()
                    val data = block().takeIf { it.isNotBlank() } ?: invalid()
                    styles += first + "\n" + data
                    continue
                }
                if (cues.size + segment.size >= 100_000) throw NativeLimit()
                val id = if ("-->" in first) "" else first
                val line = if (id.isEmpty()) first else next()
                val match = timing.matchEntire(line.trim())?.groupValues ?: invalid()
                val from = millis(match[1])
                val to = millis(match[2])
                if (to <= from || "-->" in match[3]) invalid()
                val text = block().takeIf { it.isNotBlank() } ?: invalid()
                segment += Cue(from, to, id, Body(match[3], text), begin)
            }
            if (init) {
                if (segment.isNotEmpty()) invalid()
                commonHeader = true
                commonClock = mapping
                return
            }
            val shift = if (end == null) 0L else offset(segment, mapping, begin, end)
            val current = if (end == null) null else HashMap<Body, Cue>()
            for (cue in segment) {
                context.ensureActive()
                if (cue.end + shift <= begin) continue  // Already emitted by the previous part.
                val body = if (shift != 0L && '<' in cue.body.text)
                    cue.body.copy(text = inlineTime.replace(cue.body.text) {
                        "<" + stamp((millis(it.groupValues[1]) + shift).coerceAtLeast(0)) + ">"
                    }) else cue.body
                val row = Cue((cue.start + shift).coerceAtLeast(0), cue.end + shift, cue.id, body, begin)
                cues.add(row)
                current?.put(cue.body, row)
            }
            previousPart = current.orEmpty()
        }

        /** A fixed map can cover the whole movie. A moving map can instead
         * restart LOCAL at zero for every part. Normalize the first map to
         * the presentation clock and choose the 33-bit turn consistent with
         * the cue window. Never truncate cues that span a boundary. */
        private fun offset(rows: List<Cue>, clock: Clock?, begin: Long, end: Long): Long {
            fun fits(delta: Long): Boolean {
                var intersects = rows.isEmpty()
                for (cue in rows) {
                    context.ensureActive()
                    if (cue.start + delta >= end) return false
                    if (cue.end + delta > begin) {
                        intersects = true
                        continue
                    }
                    // Some encoders also repeat the last complete line
                    // alongside the first new, globally timed cue.
                    val prior = previousPart[cue.body] ?: return false
                    if (prior.start != cue.start + delta || prior.end != cue.end + delta) return false
                }
                return intersects
            }
            if (clock == null) return when {
                fits(0) -> 0
                fits(begin) -> begin
                else -> invalid()
            }
            val local = begin - clock.local
            val ticks = clock.ticks - clock.local * 90
            val origin = epoch ?: run {
                val initial = when {
                    rows.isEmpty() -> local
                    ticks == 0L && fits(0) -> 0L
                    clock.local != 0L && fits(local) -> local
                    fits(0) -> 0L
                    else -> local
                }
                (ticks - initial * 90).also { epoch = it }
            }
            if (rows.isEmpty()) return 0L
            val raw = ticks - origin
            val expected = (begin - rows.first().start) * 90
            val turn = ((expected - raw).toDouble() / WRAP).roundToLong()
            for (cycle in longArrayOf(turn, turn + 1, turn - 1)) {
                val shift = ((raw + cycle * WRAP) / 90.0).roundToLong()
                if (fits(shift)) return shift
            }
            invalid()
        }

        fun render(): String {
            if (cues.isEmpty()) invalid()
            var steps = 0
            cues.sortWith { left, right ->
                if (++steps % 1024 == 0) context.ensureActive()
                left.start.compareTo(right.start)
            }
            // Segment-local cue numbers are not stable identifiers. Compare
            // the actual text and settings and coalesce only across a shared
            // edge. Distinct voices, positions and deliberate pauses remain.
            val last = HashMap<Body, Int>()
            val ordered = ArrayList<Cue>()
            for (cue in cues) {
                context.ensureActive()
                val index = last[cue.body]
                if (index != null) {
                    val previous = ordered[index]
                    val edge = maxOf(cue.edge, previous.edge)
                    if (cue.start == previous.start && cue.end == previous.end) continue
                    if (cue.edge != previous.edge && cue.start <= edge && previous.end >= edge && cue.end >= edge) {
                        ordered[index] = previous.copy(end = maxOf(previous.end, cue.end), edge = edge)
                        continue
                    }
                }
                last[cue.body] = ordered.size
                ordered.add(cue)
            }
            val result = buildString {
                append("WEBVTT\n\n")
                for (prefix in styles) {
                    context.ensureActive()
                    append(prefix).append("\n\n")
                }
                for (cue in ordered) {
                    context.ensureActive()
                    if (cue.id.isNotEmpty()) append(cue.id).append('\n')
                    append(stamp(cue.start)).append(" --> ").append(stamp(cue.end))
                    if (cue.body.settings.isNotEmpty()) append(' ').append(cue.body.settings)
                    append('\n').append(cue.body.text).append("\n\n")
                    if (length > MAX_BYTES) throw NativeLimit()
                }
            }
            bytes(result, MAX_BYTES, context)
            return result
        }
    }
}
