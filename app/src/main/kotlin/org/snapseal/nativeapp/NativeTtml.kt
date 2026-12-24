package org.snapseal.nativeapp

import kotlin.math.roundToLong
import org.xml.sax.Attributes
import org.xml.sax.SAXException

/** A media-time TTML reader. The owner supplies SAX limits and escapes the
 * resulting plain text. No style, link, image or font is ever resolved. */
internal class NativeTtml(
    private val namespace: String,
    private val emit: (Long, Long, String) -> Unit
) {
    private companion object {
        const val TT = "http://www.w3.org/ns/ttml"
        const val PARAM = "$TT#parameter"
        const val XML = "http://www.w3.org/XML/1998/namespace"
        const val NS_PER_MS = 1_000_000L
        const val LIMIT = NativeTimedText.MAX_MS * NS_PER_MS
        const val OPEN = Long.MAX_VALUE
        val clock = Regex("""([0-9]{2,3}):([0-5][0-9]):([0-5][0-9])(?:\.([0-9]{1,9})|:([0-9]{2,3})(?:\.([0-9]{1,6}))?)?""")
        val offset = Regex("""([0-9]{1,12}(?:\.[0-9]{1,9})?)(ms|h|m|s|f|t)""")
        val multiplier = Regex("""([1-9][0-9]{0,5})\s+([1-9][0-9]{0,5})""")
        fun invalid(): Nothing = throw SAXException("Unsupported TTML")
    }

    private data class Element(val name: String, val start: Long, val end: Long, val preserve: Boolean)
    private data class Run(val start: Long, val end: Long, val from: Int, var to: Int)
    private val parents = ArrayList<Element>()
    private var ignored = 0
    private var body = false
    private var paragraph = false
    private var frames = 30
    private var frameRate = 30.0
    private var subframes = 1
    private var tickRate = 1.0
    private val raw = StringBuilder()
    private val runs = ArrayList<Run>()

    private fun configure(a: Attributes) {
        if (namespace !in setOf("", TT, "http://www.w3.org/2006/10/ttaf1")) invalid()
        fun parameter(key: String) = a.getValue(PARAM, key) ?: a.getValue("$namespace#parameter", key)
            ?: a.getValue("", key)
        fun number(value: String) = value.toIntOrNull()?.takeIf { it in 1..1_000_000_000 } ?: invalid()
        if (parameter("timeBase")?.let { it != "media" } == true ||
            parameter("dropMode")?.let { it != "nonDrop" } == true) invalid()
        val explicit = parameter("frameRate")
        frames = explicit?.let(::number) ?: 30
        subframes = parameter("subFrameRate")?.let(::number) ?: 1
        val factor = parameter("frameRateMultiplier")?.trim()?.let {
            val parts = multiplier.matchEntire(it)?.groupValues ?: invalid()
            parts[1].toDouble() / parts[2].toDouble()
        } ?: 1.0
        frameRate = frames * factor
        tickRate = parameter("tickRate")?.let { number(it).toDouble() }
            ?: if (explicit != null) frameRate * subframes else 1.0
    }

    // Retain fractional time while composing nested intervals. Round once
    // when emitting WebVTT, so adjacent spans share the same boundary.
    private fun time(raw: String): Long {
        if (raw.length > 32) invalid()
        val value = raw.trim()
        val c = clock.matchEntire(value)?.groupValues
        val seconds = if (c != null) {
            val whole = c[1].toInt() * 3600 + c[2].toInt() * 60 + c[3].toInt()
            if (c[5].isEmpty()) whole + ("0." + c[4]).toDouble()
            else {
                val frame = c[5].toInt()
                val sub = c[6].toIntOrNull() ?: 0
                if (frame >= frames || sub >= subframes) invalid()
                whole + (frame + sub.toDouble() / subframes) / frameRate
            }
        } else {
            val parts = offset.matchEntire(value)?.groupValues ?: invalid()
            val amount = parts[1].toDouble()
            when (parts[2]) {
                "h" -> amount * 3600
                "m" -> amount * 60
                "s" -> amount
                "ms" -> amount / 1000
                "f" -> amount / frameRate
                "t" -> amount / tickRate
                else -> invalid()
            }
        }
        return (seconds * 1_000_000_000).roundToLong().takeIf { it in 0..LIMIT } ?: invalid()
    }

    fun start(uri: String, name: String, attributes: Attributes) {
        val parent = parents.lastOrNull()
        if (parent == null) configure(attributes)
        if (ignored > 0 || uri != namespace || name == "metadata" || name == "head" && parent?.name == "tt") {
            ignored++
            return
        }
        when (name) {
            "tt" -> if (parent != null) invalid()
            "body" -> {
                if (body || parent?.name != "tt") invalid()
                body = true
            }
            "div", "p" -> {
                if (parent?.name != "body" && parent?.name != "div") invalid()
                if (name == "p") paragraph = true
            }
            "span", "br" -> if (!paragraph || parent?.name == "br") invalid()
            else -> invalid()
        }
        if (attributes.getValue("", "timeContainer")?.let { it != "par" } == true) invalid()
        val preserve = when (attributes.getValue(XML, "space")) {
            null -> parent?.preserve ?: false
            "preserve" -> true
            "default" -> false
            else -> invalid()
        }
        val base = parent?.start ?: 0L
        val begin = base + (attributes.getValue("", "begin")?.let(::time) ?: 0L)
        val end = attributes.getValue("", "end")?.let { base + time(it) } ?: OPEN
        val duration = attributes.getValue("", "dur")?.let { begin + time(it) } ?: OPEN
        val limit = minOf(parent?.end ?: OPEN, end, duration)
        if (begin > LIMIT || limit != OPEN && limit > LIMIT) invalid()
        parents.add(Element(name, begin, limit, preserve))
        if (name == "br") append('\n')
    }

    fun characters(ch: CharArray, offset: Int, length: Int) {
        if (!paragraph || ignored != 0) return
        val preserve = parents.last().preserve
        for (i in offset until offset + length) {
            val c = ch[i]
            if (!preserve && (c == ' ' || c == '\t' || c == '\r' || c == '\n')) {
                if (raw.isNotEmpty() && raw.last() != ' ' && raw.last() != '\n') append(' ')
            } else append(c)
        }
    }

    private fun append(c: Char) {
        val range = parents.last()
        if (range.start >= range.end) return
        if (raw.length >= NativeTimedText.MAX_TEXT) invalid()
        val run = runs.lastOrNull()
        if (run == null || run.start != range.start || run.end != range.end) {
            if (runs.size >= 128) invalid()
            runs.add(Run(range.start, range.end, raw.length, raw.length))
        }
        raw.append(c)
        runs.last().to = raw.length
    }

    fun end() {
        if (ignored > 0) {
            ignored--
            return
        }
        if (parents.removeAt(parents.lastIndex).name != "p") return
        if (runs.isNotEmpty()) emitParagraph()
        runs.clear()
        raw.setLength(0)
        paragraph = false
    }

    private fun emitParagraph() {
        // A timed span can appear or expire inside a paragraph. Split only at
        // those boundaries, preserving the document order of all visible runs.
        val points = sortedSetOf<Long>()
        for (run in runs) {
            points.add(run.start)
            if (run.end != OPEN) points.add(run.end)
        }
        var previous = -1L
        for (point in points) {
            if (previous >= 0) {
                val start = (previous + NS_PER_MS / 2) / NS_PER_MS
                val end = (point + NS_PER_MS / 2) / NS_PER_MS
                if (start < end) {
                    val line = buildString {
                        for (run in runs) if (run.start <= previous && run.end >= point)
                            append(raw, run.from, run.to)
                    }
                    if (line.isNotBlank()) emit(start, end, line)
                }
            }
            previous = point
        }
    }
}
