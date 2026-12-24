package org.snapseal.nativeapp

import java.io.IOException

/** Streaming, strict JSON for the public timed-text event schema. Unknown
 * layout data is skipped in place rather than materialized as a JSON tree. */
internal class NativeJson3(private val input: String, private val emit: (Long, Long?, String) -> Unit) {
    private companion object {
        val number = Regex("""-?(?:0|[1-9][0-9]*)(?:\.[0-9]+)?(?:[Ee][+-]?[0-9]+)?""")
        fun invalid(): Nothing = throw IOException("Invalid JSON3 captions")
    }

    private data class Window(val start: Long, val end: Long?, val text: String)
    private val windows = LinkedHashMap<Long, Window>()
    private var at = 0
    private var depth = 0
    private var values = 0
    private var events = 0

    fun read() {
        obj { key ->
            when (key) {
                "events" -> array { event() }
                "wireMagic" -> if (string() != "pb3") invalid()
                else -> skip()
            }
        }
        space()
        if (at != input.length || events == 0) invalid()
        for (row in windows.values) emit(row.start, row.end, row.text)
    }

    private fun event() {
        if (++events > NativeTimedText.MAX_CUES) invalid()
        var begin: Long? = null
        var length: Long? = null
        var window = -1L
        var append = false
        val text = StringBuilder()
        obj { key ->
            when (key) {
                "tStartMs" -> begin = integer()
                "dDurationMs" -> length = integer()
                "wWinId" -> window = integer()
                "aAppend" -> append = when (scalar()) {
                    "true", "1" -> true
                    "false", "0" -> false
                    else -> invalid()
                }
                "segs" -> array {
                    obj { segment ->
                        when (segment) {
                            "utf8" -> {
                                text.append(string())
                                if (text.length > NativeTimedText.MAX_TEXT) invalid()
                            }
                            "tOffsetMs" -> integer()
                            else -> skip()
                        }
                    }
                }
                else -> skip()
            }
        }
        // Empty window definitions and newline-only markers carry no speech.
        if (text.isBlank()) return
        val start = begin ?: invalid()
        val end = length?.let { start + it }
        if (start >= NativeTimedText.MAX_MS || end != null &&
            (end <= start || end > NativeTimedText.MAX_MS)) invalid()
        val prior = windows[window]
        val joined = if (prior == null) {
            if (windows.size >= 128) invalid()
            text.toString()
        } else if (append && start >= prior.start && (prior.end == null || start < prior.end)) {
            if (prior.text.length + text.length > NativeTimedText.MAX_TEXT) invalid()
            if (start > prior.start) emit(prior.start, start, prior.text)
            prior.text + text
        } else {
            emit(prior.start, prior.end, prior.text)
            text.toString()
        }
        windows[window] = Window(start, end, joined)
    }

    private fun integer(): Long {
        val token = scalar()
        if (token.length > 9 || token.any { it !in '0'..'9' } || token.length > 1 && token[0] == '0') invalid()
        return token.toLong()
    }

    private fun obj(consume: (String) -> Unit) {
        if (++depth > 24 || !take('{')) invalid()
        if (!take('}')) {
            val keys = HashSet<String>()
            do {
                val key = string(128)
                if (++values > 120_000 || keys.size >= 128 || !keys.add(key) || !take(':')) invalid()
                consume(key)
            } while (take(','))
            if (!take('}')) invalid()
        }
        depth--
    }

    private fun array(consume: () -> Unit) {
        if (++depth > 24 || !take('[')) invalid()
        if (!take(']')) {
            do {
                if (++values > 120_000) invalid()
                consume()
            } while (take(','))
            if (!take(']')) invalid()
        }
        depth--
    }

    private fun skip() {
        space()
        when (input.getOrNull(at)) {
            '{' -> obj { skip() }
            '[' -> array { skip() }
            '"' -> string()
            else -> {
                val token = scalar()
                if (token != "true" && token != "false" && token != "null" && !number.matches(token)) invalid()
            }
        }
    }

    private fun space() {
        while (at < input.length && input[at] in " \t\n\r") at++
    }

    private fun take(ch: Char): Boolean {
        space()
        if (input.getOrNull(at) != ch) return false
        at++
        return true
    }

    private fun scalar(): String {
        space()
        val start = at
        while (at < input.length && input[at] !in ",}] \t\r\n") {
            if (at - start >= 64) invalid()
            at++
        }
        if (start == at) invalid()
        return input.substring(start, at)
    }

    private fun string(limit: Int = NativeTimedText.MAX_TEXT): String {
        if (!take('"')) invalid()
        val result = StringBuilder()
        while (at < input.length) {
            var ch = input[at++]
            if (ch == '"') {
                if (result.lastOrNull()?.isHighSurrogate() == true) invalid()
                return result.toString()
            }
            if (ch < ' ' || result.length >= limit) invalid()
            if (ch == '\\') ch = when (val escaped = input.getOrNull(at++) ?: invalid()) {
                '\\', '"', '/' -> escaped
                'b' -> '\b'
                'f' -> '\u000c'
                'n' -> '\n'
                'r' -> '\r'
                't' -> '\t'
                'u' -> {
                    var code = 0
                    repeat(4) {
                        val digit = input.getOrNull(at++) ?: invalid()
                        if (digit !in "0123456789abcdefABCDEF") invalid()
                        code = code * 16 + digit.digitToInt(16)
                    }
                    code.toChar()
                }
                else -> invalid()
            }
            if (ch == '\u0000' || ch.isLowSurrogate() != (result.lastOrNull()?.isHighSurrogate() == true)) invalid()
            result.append(ch)
        }
        invalid()
    }
}
