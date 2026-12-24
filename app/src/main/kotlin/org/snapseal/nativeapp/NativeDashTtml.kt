package org.snapseal.nativeapp

import java.io.StringReader
import javax.xml.parsers.ParserConfigurationException
import javax.xml.parsers.SAXParserFactory
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.ensureActive
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.helpers.DefaultHandler

internal const val DASH_TTML_LIMIT = 2_000_000
internal const val DASH_TTML_NS = "http://www.w3.org/ns/ttml"

/** Plain TTML and clear stpp samples share the application's media-time
 * interpreter. A sample limits cue visibility, not the XML clock origin. */
internal class NativeDashTtml(private val context: CoroutineContext) {
    private companion object {
        const val OUTPUT = 3_000_000
        val declarations = Regex("""(?i)<!\s*(?:DOCTYPE|ENTITY)\b""")
        val resources = setOf("image", "font", "audio", "resources", "data", "source", "include")
        val links = setOf("href", "src", "base", "backgroundImage", "poster")
    }
    private data class Line(val from: Long, val to: Long, val text: String)
    private data class Cue(val from: Long, var to: Long, val text: String)
    private val cues = ArrayList<Cue>()
    private var previous = emptyMap<Line, Cue>()
    private var expanded = 0
    private var nodes = 0
    private var count = 0
    private var documents = 0
    private val parser by lazy {
        SAXParserFactory.newInstance().apply {
            isNamespaceAware = true
            isValidating = false
        }.newSAXParser()
    }

    fun append(raw: String, begin: Long = 0, end: Long = NativeTimedText.MAX_MS) {
        context.ensureActive()
        if (++documents > 2000 || raw.length > DASH_TTML_LIMIT ||
            raw.toByteArray().size > DASH_TTML_LIMIT) throw NativeLimit()
        val xml = raw.removePrefix("\uFEFF").trimStart()
        if (begin < 0 || end <= begin || end > NativeTimedText.MAX_MS || !xml.startsWith('<') ||
            '\u0000' in xml || '\uFFFD' in xml || declarations.containsMatchIn(xml)) invalidDash()
        val current = linkedMapOf<Line, Cue>()
        val handler = object : DefaultHandler() {
            var depth = 0
            var body = false
            val tt = NativeTtml(DASH_TTML_NS) { start, stop, value ->
                context.ensureActive()
                if (++count > NativeTimedText.MAX_CUES) throw NativeLimit()
                val text = value.lineSequence().map { line ->
                    line.filterNot { it.isISOControl() && it != '\t' }.trim()
                }.filter { it.isNotBlank() }.joinToString("\n")
                    .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                expanded += text.length
                if (expanded > OUTPUT) throw NativeLimit()
                val from = maxOf(begin, start)
                val to = minOf(end, stop)
                if (text.isNotEmpty() && from < to) {
                    val key = Line(start, stop, text)
                    if (key !in current) {
                        val last = previous[key]
                        val cue = if (last != null && last.to == from) {
                            last.to = to
                            last
                        } else Cue(from, to, text).also { cues.add(it) }
                        current[key] = cue
                    }
                }
            }

            override fun resolveEntity(publicId: String?, systemId: String?): InputSource =
                throw SAXException("External entity")

            override fun processingInstruction(target: String?, data: String?): Unit = invalidDash()

            override fun startElement(uri: String, localName: String, qName: String, attributes: Attributes) {
                context.ensureActive()
                if (++depth > 24 || ++nodes > 120_000 || attributes.length > 128) throw NativeLimit()
                NativeDash.checkElement(localName)
                if (depth == 1 && (localName != "tt" || uri != DASH_TTML_NS) || localName in resources) invalidDash()
                for (i in 0 until attributes.length) {
                    val key = attributes.getLocalName(i)
                    NativeDash.checkAttribute(key, attributes.getValue(i))
                    if (key in links) invalidDash()
                }
                if (depth == 2 && localName == "body" && uri == DASH_TTML_NS) body = true
                tt.start(uri, localName, attributes)
            }

            override fun characters(ch: CharArray, start: Int, length: Int) {
                context.ensureActive()
                tt.characters(ch, start, length)
            }

            override fun endElement(uri: String, localName: String, qName: String) {
                tt.end()
                depth--
            }
        }
        try {
            parser.parse(InputSource(StringReader(xml)), handler)
        } catch (_: ParserConfigurationException) {
            invalidDash()
        } catch (_: SAXException) {
            invalidDash()
        }
        if (!handler.body || handler.depth != 0) invalidDash()
        previous = current
    }

    fun render(): String {
        context.ensureActive()
        if (cues.isEmpty()) invalidDash()
        cues.sortBy { it.from }
        val text = buildString {
            append("WEBVTT\n\n")
            for (cue in cues) {
                context.ensureActive()
                append(NativeHlsText.stamp(cue.from)).append(" --> ").append(NativeHlsText.stamp(cue.to))
                append('\n').append(cue.text).append("\n\n")
                if (length > OUTPUT) throw NativeLimit()
            }
        }
        if (text.toByteArray().size > OUTPUT) throw NativeLimit()
        return text
    }
}
