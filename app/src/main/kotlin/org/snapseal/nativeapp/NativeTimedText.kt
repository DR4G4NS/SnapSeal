package org.snapseal.nativeapp

import java.io.IOException
import java.io.StringReader
import javax.xml.parsers.ParserConfigurationException
import javax.xml.parsers.SAXParserFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.jsoup.parser.Parser
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.helpers.DefaultHandler

/** Normalize public YouTube timed text in memory. The
 * supplied URL is never rewritten, including when a track is empty. */
internal object NativeTimedText {
    private const val MAX_INPUT = 2_000_000
    private const val MAX_OUTPUT = 3_000_000
    internal const val MAX_CUES = 12_000
    internal const val MAX_TEXT = 8192
    internal const val MAX_MS = 604_800_000L
    private val formats = setOf("xml", "srv1", "srv2", "srv3", "ttml", "srt", "json3")
    private val declarations = Regex("""<!DOCTYPE|<!ENTITY""", RegexOption.IGNORE_CASE)
    private val decimal = Regex("""(?:[0-9]{1,6}(?:\.[0-9]{1,9})?|\.[0-9]{1,9})""")

    fun supports(ext: String): Boolean = ext.trim().removePrefix(".").lowercase() in formats

    suspend fun read(url: String, restricted: Boolean): String? = load(url, restricted, NativeWeb::text)

    internal suspend fun load(
        url: String, restricted: Boolean,
        fetch: suspend (String, Int, Map<String, String>, (String) -> Boolean) -> String
    ): String? {
        val uri = youtubeHttps(url) ?: return null
        if (uri.rawPath != "/api/timedtext" || uri.rawFragment != null) return null
        val host = uri.host.lowercase()
        val onYouTube = host == "youtube.com" || host.endsWith(".youtube.com")
        if (!onYouTube && (restricted || !host.endsWith(".googlevideo.com"))) return null
        val explicit = uri.rawQuery.orEmpty().split('&', ';').filter { it.substringBefore('=') == "fmt" }
        val format = explicit.singleOrNull()?.substringAfter('=', "")?.lowercase()
        if (explicit.isNotEmpty() && format !in formats) return null
        val headers = buildMap {
            put("Accept", when (format) {
                "srt" -> "application/x-subrip,text/plain"
                "json3" -> "application/json,text/plain"
                else -> "application/xml,text/xml,application/ttml+xml"
            })
            if (restricted) put("YouTube-Restrict", "Strict")
        }
        currentCoroutineContext().ensureActive()
        val response = try {
            fetch(url, MAX_INPUT, headers) { it == url }
        } catch (_: NativeLimit) {
            return null
        }
        return withContext(Dispatchers.Default) { parse(response, format) }
    }

    fun toVtt(xml: String): String? = parse(xml, null)

    private fun parse(raw: String, format: String?): String? {
        if (raw.length !in 1..MAX_INPUT || '\u0000' in raw || raw.toByteArray(Charsets.UTF_8).size > MAX_INPUT)
            return null
        val input = raw.removePrefix("\uFEFF").trimStart()
        val handler = Transcript(format?.let { it == "ttml" })
        try {
            when (format) {
                "srt" -> NativeSrt.read(input, handler::addCue)
                "json3" -> NativeJson3(input, handler::addCue).read()
                else -> {
                    if (!input.startsWith('<') || declarations.containsMatchIn(input)) return null
                    val parser = SAXParserFactory.newInstance().apply {
                        isNamespaceAware = true
                        isValidating = false
                    }.newSAXParser()
                    parser.parse(InputSource(StringReader(input)), handler)
                }
            }
        } catch (_: SAXException) {
            return null
        } catch (_: ParserConfigurationException) {
            return null
        } catch (_: IOException) {
            return null
        }
        return render(handler.cues)
    }

    private data class Cue(val start: Long, val end: Long?, val text: String)

    /** The classic schema uses decimal seconds. The two timedtext schemas
     * use integer milliseconds. Round to the nearest millisecond once. */
    private fun millis(value: String?, seconds: Boolean): Long? {
        if (value.isNullOrEmpty() || value.length > 16) return null
        val result = if (seconds) {
            if (!decimal.matches(value)) return null
            val whole = value.substringBefore('.').toLongOrNull() ?: 0L
            val fraction = value.substringAfter('.', "").take(4).padEnd(4, '0').toLong()
            whole * 1000 + (fraction + 5) / 10
        } else {
            if (value.any { it !in '0'..'9' }) return null
            value.toLongOrNull() ?: return null
        }
        return result.takeIf { it in 0..MAX_MS }
    }

    private class Transcript(private val expectTtml: Boolean?) : DefaultHandler() {
        val cues = ArrayList<Cue>()
        private var depth = 0
        private var nodes = 0
        private var classic = false
        private var body = false
        private var lineDepth = 0
        private var start = 0L
        private var end: Long? = null
        private val text = StringBuilder()
        private var ttml: NativeTtml? = null
        private var expanded = 0

        fun addCue(start: Long, end: Long?, raw: String) {
            if (start !in 0 until MAX_MS || end != null && end !in (start + 1)..MAX_MS || raw.length > MAX_TEXT)
                throw IOException("Caption range")
            val value = clean(raw, classic)
            if (value.isBlank()) return
            expanded += value.length
            if (expanded > MAX_OUTPUT || cues.size >= MAX_CUES) throw SAXException("Caption output limit")
            cues.add(Cue(start, end, value))
        }

        override fun resolveEntity(publicId: String?, systemId: String?): InputSource {
            throw SAXException("External entity")
        }

        override fun startElement(uri: String, localName: String, qName: String, attributes: Attributes) {
            if (++depth > 24 || ++nodes > 120_000 || attributes.length > 128) throw SAXException("XML limit")
            if (depth == 1) {
                if (expectTtml != null && expectTtml != (localName == "tt")) throw SAXException("Unexpected format")
                if (localName == "tt") ttml = NativeTtml(uri, ::addCue)
            }
            ttml?.let { return it.start(uri, localName, attributes) }
            when {
                depth == 1 -> {
                    if (localName != "transcript" && localName != "timedtext") throw SAXException("Unexpected root")
                    classic = localName == "transcript"
                }
                lineDepth > 0 -> {
                    if (localName == "br") text.append('\n')
                    else if (localName !in setOf("s", "span", "b", "i", "u", "font"))
                        throw SAXException("Unexpected cue element")
                }
                classic && depth == 2 && localName == "text" -> begin(attributes, "start", "dur")
                !classic && depth == 2 && localName == "body" -> body = true
                body && depth == 3 && localName == "p" -> begin(attributes, "t", "d")
            }
        }

        private fun begin(attributes: Attributes, at: String, length: String) {
            val offset = millis(attributes.getValue(at), classic) ?: return
            val duration = attributes.getValue(length)?.let { millis(it, classic) ?: return }
            if (offset >= MAX_MS || duration != null && (duration <= 0 || offset + duration > MAX_MS)) return
            start = offset
            end = duration?.plus(offset)
            text.setLength(0)
            lineDepth = depth
        }

        override fun characters(ch: CharArray, offset: Int, length: Int) {
            ttml?.let { return it.characters(ch, offset, length) }
            if (lineDepth == 0) return
            if (text.length + length > MAX_TEXT) throw SAXException("Caption limit")
            text.append(ch, offset, length)
        }

        override fun endElement(uri: String, localName: String, qName: String) {
            val tt = ttml
            if (tt != null) tt.end()
            else if (depth == lineDepth) {
                addCue(start, end, text.toString())
                lineDepth = 0
            }
            if (depth == 2 && localName == "body") body = false
            depth--
        }
    }

    private fun clean(text: String, classic: Boolean): String {
        val plain = if (classic && '&' in text) Parser.unescapeEntities(text, false) else text
        return plain.lineSequence().map { line ->
            line.filterNot { it.isISOControl() && it != '\t' }.trim()
        }.filter { it.isNotBlank() }.joinToString("\n")
            .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
    }

    private fun timestamp(time: Long): String {
        fun Long.two() = toString().padStart(2, '0')
        return (time / 3_600_000).two() + ":" + (time / 60_000 % 60).two() + ":" +
            (time / 1000 % 60).two() + "." + (time % 1000).toString().padStart(3, '0')
    }

    private fun render(raw: List<Cue>): String? {
        val sorted = raw.distinct().sortedBy { it.start }
        val out = StringBuilder("WEBVTT\n\n")
        var next = 0
        for (cue in sorted) {
            while (next < sorted.size && sorted[next].start <= cue.start) next++
            // A missing duration can be inferred from the next distinct cue.
            // No guessed duration is assigned to an open-ended final line.
            val end = cue.end ?: sorted.getOrNull(next)?.start ?: continue
            out.append(timestamp(cue.start)).append(" --> ").append(timestamp(end)).append('\n')
                .append(cue.text).append("\n\n")
            if (out.length > MAX_OUTPUT) return null
        }
        if (out.length <= 8) return null
        return out.toString().takeIf { it.toByteArray(Charsets.UTF_8).size <= MAX_OUTPUT }
    }
}
