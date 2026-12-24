package org.snapseal.nativeapp

import java.io.Closeable
import java.io.Reader
import java.io.StringReader
import org.json.JSONException
import org.json.JSONObject
import org.jsoup.nodes.DataNode
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser
import org.jsoup.parser.StreamParser

private val scriptTypes = setOf("", "text/javascript", "application/javascript", "text/ecmascript",
    "application/ecmascript", "module")
private val inactiveContainers = setOf("template", "noscript", "svg", "math", "iframe")
private val structural = setOf("html", "head", "body")

/** Each request owns its parser. Read only complete inline scripts, never
 * attributes, raw HTML matches or elements belonging to a nested document. */
internal class NativeYouTubeDocument(html: Reader) : Closeable {
    constructor(html: String) : this(StringReader(html))
    private val stream = StreamParser(Parser.htmlParser()).parse(html, "")
    private val nodes = stream.iterator()
    private val beforePlayer = ArrayList<String>(1)
    private var allowCard = true
    private var pending: Element? = null
    private var resume: Element? = null

    val card: Document? get() = if (allowCard) stream.document() else null

    override fun close() = stream.stop().close()

    // During recovery of a script between </head> and <body>, jsoup may
    // first emit an empty placeholder. Let it finish before detaching it.
    private fun nextNode(): Element? {
        val next = resume ?: if (nodes.hasNext()) nodes.next() else null
        resume = null
        val last = pending
        pending = null
        if (last != null && last !== next && last.childNodeSize() > 0) {
            resume = next
            return last
        }
        return next
    }

    private fun nextScript(): String? {
        while (true) {
            val node = nextNode() ?: return null
            if (!node.nameIs("script")) {
                if (!allowCard && node.parent() != null && node.normalName() !in structural) node.remove()
                continue
            }
            if (node.childNodeSize() == 0) {
                pending = node
                continue
            }
            val content = node.inlineScript()
            if (node.parent() != null) node.remove()
            if (content != null) return content
        }
    }

    private fun Element.inlineScript(): String? {
        if (!elementIs("script", Parser.NamespaceHtml) || hasAttr("src") ||
            attr("type").substringBefore(';').trim().lowercase() !in scriptTypes) return null
        var ancestor = parent()
        while (ancestor != null) {
            if (ancestor.normalName() in inactiveContainers) return null
            ancestor = ancestor.parent()
        }
        if (childNodeSize() == 1) return (childNode(0) as? DataNode)?.wholeData
        return data().takeIf { it.isNotBlank() }
    }

    /** A direct player response takes precedence over an older configuration.
     * Leave initial data unparsed until the video identity and status pass. */
    fun player(): JSONObject? {
        var legacy: JSONObject? = null
        while (true) {
            val body = nextScript() ?: break
            if ("ytInitialData" in body) beforePlayer.add(body)
            if ("ytInitialPlayerResponse" in body) {
                body.assignmentStart(playerLiteral)?.let { offset ->
                    allowCard = false
                    literal(body, offset)?.let { return it }
                }
            }
            if (legacy == null && "ytplayer" in body) legacy = body.assigned(configLiteral)
        }
        val args = legacy?.optJSONObject("args") ?: return null
        allowCard = false
        return args.optJSONObject("raw_player_response") ?: literal(args.text("player_response"), 0)
    }

    fun initialData(readAhead: Boolean = true): JSONObject? {
        allowCard = false
        for (body in beforePlayer) body.assigned(dataLiteral)?.let { return it }
        if (!readAhead) return null
        while (true) {
            val body = nextScript() ?: return null
            if ("ytInitialData" in body) body.assigned(dataLiteral)?.let { return it }
        }
    }
}

private fun String.assigned(marker: Regex): JSONObject? = assignmentStart(marker)?.let { literal(this, it) }

/** Find only a top-level assignment. Ignore commas, braces, quoted strings
 * and comments containing the same words. No JavaScript is evaluated. */
private fun String.assignmentStart(marker: Regex): Int? {
    var at = 0
    var depth = 0
    var boundary = true
    while (at < length) {
        val c = this[at]
        if (depth == 0 && boundary && !c.isWhitespace()) {
            marker.matchAt(this, at)?.let { return it.range.last + 1 }
        }
        at++
        when (c) {
            '\r', '\n', ';' -> boundary = true
            ' ', '\t', '\u000c', '\uFEFF' -> Unit
            '/' -> when (getOrNull(at)) {
                '/' -> while (at < length && this[at] != '\r' && this[at] != '\n') at++
                '*' -> {
                    val end = indexOf("*/", at + 1)
                    if (end < 0) return null
                    at = end + 2
                }
                else -> return null
            }
            '"', '\'', '`' -> {
                boundary = false
                while (at < length) {
                    val next = this[at++]
                    if (next == c) break
                    if (next == '\\') at++
                }
            }
            '{', '[', '(' -> {
                if (++depth > 96) return null
                boundary = false
            }
            '}', ']', ')' -> {
                if (--depth < 0) return null
                boundary = false
            }
            else -> boundary = false
        }
    }
    return null
}

private val playerLiteral = assignment("ytInitialPlayerResponse")
private val dataLiteral = assignment("ytInitialData")
private val configLiteral = Regex("""ytplayer\s*\.\s*config\s*=\s*""")

private fun assignment(name: String) = Regex(
    """(?:(?:var|let|const)\s+)?(?:(?:window\s*\.\s*)?$name|window\s*\[\s*(?:'$name'|"$name")\s*])\s*=\s*"""
)

/** Read a literal JSON object, respecting braces and escapes inside strings.
 * Nothing on the page is executed. Ignore malformed or excessive nesting. */
private fun literal(script: String, start: Int): JSONObject? {
    if (script.getOrNull(start) != '{') return null
    var depth = 0
    var quoted = false
    var escaped = false
    for (i in start until script.length) {
        val c = script[i]
        if (quoted) {
            when {
                escaped -> escaped = false
                c == '\\' -> escaped = true
                c == '"' -> quoted = false
            }
        } else when (c) {
            '"' -> quoted = true
            '{', '[' -> if (++depth > 96) return null
            '}', ']' -> if (--depth == 0) {
                return try { JSONObject(script.substring(start, i + 1)) } catch (_: JSONException) { null }
            }
        }
    }
    return null
}
