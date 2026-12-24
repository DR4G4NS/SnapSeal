package org.snapseal.nativeapp

import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

private const val MESSAGE_LIMIT = 8192
private const val ERROR_TAIL = 3072
private const val TITLE = "snap-title:"

/** Split decoded blocks, never an unbounded readLine(). Track both delimiters so a
 * block full of one kind of newline is scanned only once for the other kind. */
private suspend inline fun InputStream.adapterParts(consume: (String, Int, Int, Boolean) -> Unit) {
    val context = currentCoroutineContext()
    try {
        reader(Charsets.UTF_8).use { source ->
            val chars = CharArray(8192)
            var skipLf = false
            var unfinished = false
            while (true) {
                context.ensureActive()
                val size = source.read(chars)
                context.ensureActive()
                if (size < 0) break
                if (size == 0) continue
                val block = String(chars, 0, size)
                var start = if (skipLf && block[0] == '\n') 1 else 0
                skipLf = false
                var cr = block.indexOf('\r', start)
                var lf = block.indexOf('\n', start)
                while (start < size) {
                    val end = minOf(if (cr < 0) size else cr, if (lf < 0) size else lf)
                    unfinished = end == size
                    consume(block, start, end, !unfinished)
                    if (unfinished) break
                    start = end + 1
                    if (end == cr) {
                        if (start == size) skipLf = true else if (lf == start) start++
                        cr = block.indexOf('\r', start)
                    }
                    if (lf >= 0 && lf < start) lf = block.indexOf('\n', start)
                }
            }
            if (unfinished) consume("", 0, 0, true)
        }
    } catch (failure: IOException) {
        // Killing the child on cancellation can also interrupt the pipe reader.
        context.ensureActive()
        throw failure
    }
}

/** Keep only enough overlap to recognise a split marker (longest is eight
 * characters). Priority is the same even if two markers span different blocks. */
private class AdapterTraceLine {
    private var head = true
    private var overlap = ""
    var stage = "adapter-step"
        private set

    fun append(block: String, start: Int, end: Int) {
        val part = overlap + block.substring(start, end)
        stage = when {
            stage == "adapter-selection" || head && part.startsWith("[info]") -> "adapter-selection"
            stage == "adapter-page" || "webpage" in part -> "adapter-page"
            stage == "adapter-data" || "API JSON" in part -> "adapter-data"
            "manifest" in part || "m3u8" in part -> "adapter-playlist"
            else -> stage
        }
        if (part.length >= 8) head = false
        overlap = part.takeLast(7)
    }
}

/** The limit counts UTF-16 characters excluding line endings, just like the
 * former concatenation. Reuse a single chunk directly and grow only once a
 * second chunk is needed. A long JSON line never needs a separate line buffer. */
internal suspend fun InputStream.readAdapterJson(
    trace: ((String, Long) -> Unit)? = null,
    started: Long = System.nanoTime(),
    limit: Int = 16_000_000
): String {
    var first = ""
    var body: StringBuilder? = null
    var lineStart = 0
    var diagnostic: AdapterTraceLine? = null
    adapterParts { block, start, end, complete ->
        val size = body?.length ?: first.length
        if (trace != null && diagnostic == null && size == lineStart && start < end && block[start] == '[')
            diagnostic = AdapterTraceLine()
        val step = diagnostic
        if (step != null) {
            step.append(block, start, end)
            if (complete) {
                trace?.invoke(step.stage, (System.nanoTime() - started) / 1_000_000)
                diagnostic = null
            }
        } else {
            val count = end - start
            check(count < limit - size) { "Respuesta demasiado grande." }
            if (count > 0) {
                if (size == 0) first = block.substring(start, end)
                else {
                    val data = body ?: StringBuilder(size + count).append(first).also { body = it }
                    data.append(block, start, end)
                }
            }
            if (complete) {
                if (lineStart == 0) trace?.invoke("adapter-output", (System.nanoTime() - started) / 1_000_000)
                lineStart = size + count
            }
        }
    }
    return body?.toString() ?: first
}

private fun StringBuilder.appendTail(text: CharSequence, start: Int, end: Int) {
    val from = maxOf(start, end - ERROR_TAIL)
    val drop = length + (end - from) - ERROR_TAIL
    if (drop > 0) delete(0, drop)
    append(text, from, end)
}

private suspend inline fun InputStream.boundedLines(
    keepTail: Boolean, consume: (StringBuilder, Boolean) -> Unit
) {
    val line = StringBuilder()
    var overflow = false
    adapterParts { block, start, end, complete ->
        if (line.length + (end - start) > MESSAGE_LIMIT) overflow = true
        if (!overflow) line.append(block, start, end)
        else if (keepTail) line.appendTail(block, start, end)
        if (complete) {
            consume(line, overflow)
            line.setLength(0)
            overflow = false
        }
    }
}

/** Drain unused diagnostics or deliver complete, bounded FFmpeg progress lines. */
internal suspend fun InputStream.readToolLines(consume: ((String) -> Unit)? = null) {
    if (consume == null) adapterParts { _, _, _, _ -> }
    else boundedLines(keepTail = false) { line, overflow -> if (!overflow) consume(line.toString()) }
}

/** Stdout during a transfer carries the first title and progress. Stderr
 * retains the final diagnostic tail, excluding valid progress samples. An
 * overlong line's suffix must never become a new title or progress message. */
internal suspend fun InputStream.readAdapterMessages(
    stderr: Boolean, progress: ((TransferProgress) -> Unit)? = null
): String {
    val result = StringBuilder()
    boundedLines(keepTail = stderr) { line, overflow ->
        val sample = if (!overflow && progress != null && line.startsWith("snap:"))
            TransferProgress.parse(line.toString()) else null
        when {
            sample != null -> progress?.invoke(sample)
            stderr -> result.append('\n').appendTail(line, 0, line.length)
            !overflow && result.isEmpty() && line.startsWith(TITLE) ->
                result.append(line, TITLE.length, line.length)
        }
    }
    return result.toString()
}
