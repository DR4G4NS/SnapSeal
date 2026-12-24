package org.snapseal.nativeapp

import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal object NativeHls {
    private fun buildClient(width: Int) =
        NativeHlsClient(width, { url, headers -> NativeWeb.open(url, headers) }, NativeWeb::openDocument)
    internal val client = buildClient(3)
    internal val pair = buildClient(2)
    internal val serial = buildClient(1)

    suspend fun expand(source: Source): List<JSONObject> = client.expand(source)

    suspend fun download(
        source: Source, dir: File, key: String, limitKiB: Int, progress: (TransferProgress) -> Unit
    ): File = client.download(source, dir, key, limitKiB, progress)

    suspend fun downloadPlan(
        plan: NativeHlsPlan, source: Source, dir: File, key: String, limitKiB: Int,
        progress: (TransferProgress) -> Unit
    ): File = client.downloadPlan(plan, source, dir, key, limitKiB, progress)
}

private val contentRange = Regex("""bytes\s+(\d{1,19})-(\d{1,19})/(\d{1,19}|\*)""", RegexOption.IGNORE_CASE)

private fun HttpURLConnection.expectedLength(range: NativeHlsRange?): Long {
    if (responseCode != 200 && responseCode != 206) throw NativeHttpError(responseCode)
    val length = contentLengthLong
    if (range == null) {
        hlsRequire(responseCode == 200 && getHeaderField("Content-Range") == null)
        return length
    }
    // A server ignoring Range must not cause the entire resource to be
    // appended repeatedly as if each response were the requested slice.
    hlsRequire(responseCode == 206)
    val values = contentRange.matchEntire(getHeaderField("Content-Range").orEmpty().trim())
        ?.groupValues ?: invalidHls()
    hlsRequire(values[1].toLongOrNull() == range.start && values[2].toLongOrNull() == range.end)
    hlsRequire(values[3] == "*" || (values[3].toLongOrNull() ?: invalidHls()) > range.end)
    hlsRequire(length == -1L || length == range.length)
    return range.length
}

/** For successive slices of the same resource, detect a changed length or
 * validator even after a pause. Never persist the provider's ETag or URL.
 */
private fun HttpURLConnection.revision(requested: String): ByteArray {
    val size = getHeaderField("Content-Range").orEmpty().substringAfterLast('/')
    val tag = getHeaderField("ETag") ?: getHeaderField("Last-Modified").orEmpty()
    // Validators are scoped to one resource. A redirected slice can use the
    // same tag as a completely different object at its former destination.
    val effective = url.toExternalForm()
    val revision = if (effective == requested) "$size\n$tag" else "$size\n$tag\n$effective"
    return MessageDigest.getInstance("SHA-256").digest(revision.toByteArray())
}

/** The production entry point exclusively uses NativeWeb. Tests provide
 * in-memory responses through this per-client boundary, with no global hooks.
 */
internal class NativeHlsClient(
    private val width: Int,
    private val connect: suspend (String, Map<String, String>) -> HttpURLConnection,
    private val connectDocument: suspend (String, Map<String, String>) -> HttpURLConnection
) {
    constructor(width: Int = 1, connect: suspend (String, Map<String, String>) -> HttpURLConnection) :
        this(width, connect, connect)

    suspend fun expand(
        source: Source, inspectTimeline: Boolean = false, confirmMuxed: Boolean = false
    ): List<JSONObject> = withContext(Dispatchers.IO) {
        val top = playlist(source)
        val choices = top.formats(source.headers)
        if (!top.master || !inspectTimeline && !(confirmMuxed && choices.declaresMuxedHls()))
            return@withContext choices
        // A master carries no ENDLIST. For a standalone link with no other
        // metadata, read one representative media playlist, never a segment.
        // Quality variants of a master share one presentation timeline.
        val videos = choices.filter { it.text("vcodec") != "none" }
        val primary = videos.filter { it.optInt("height") <= 1080 }.maxByOrNull { it.optInt("height") }
            ?: videos.firstOrNull() ?: choices.firstOrNull() ?: return@withContext choices
        val child = primary.text("url")
        hlsRequire(child != source.url && child != top.url)
        val detail = playlist(Source(child, hlsHeaders(child, source.headers), source.protocol, top.variables))
        hlsRequire(!detail.master)
        val seconds = if (detail.ended) detail.parts.sumOf { it.duration } else 0.0
        choices.onEach { row ->
            row.put("is_live", !detail.ended)
            if (seconds > 0.0) row.put("duration", seconds)
        }
    }

    suspend fun download(
        source: Source, dir: File, key: String, limitKiB: Int, progress: (TransferProgress) -> Unit
    ): File = withContext(Dispatchers.IO + nativeBandwidth(limitKiB)) {
        require(key in setOf("main", "audio", "video") && dir.isDirectory)
        val selected = TransferRetries().request { playlist(source) }
        downloadPlan(selected, source, dir, key, limitKiB, progress)
    }

    suspend fun downloadPlan(
        plan: NativeHlsPlan, source: Source, dir: File, key: String, limitKiB: Int,
        progress: (TransferProgress) -> Unit
    ): File = withContext(Dispatchers.IO) {
        require(key in setOf("main", "audio", "video") && dir.isDirectory)
        hlsPublicUrl(source.url)
        hlsPublicUrl(plan.url)
        hlsRequire(!plan.master && plan.audio.isEmpty())
        if (!plan.ended) throw IllegalStateException("Este directo todavía no ha terminado.")
        if (plan.parts.size > 20_000) throw NativeLimit()
        hlsRequire(plan.parts.any { !it.init })
        if (plan.webm != null) hlsRequire(plan.hasInitialization)
        var known = 0L
        plan.parts.forEachIndexed { index, part ->
            ensureActive()
            hlsRequire(!part.init || index == 0)
            hlsPublicUrl(part.url)
            part.range?.let { range ->
                hlsRequire(range.length in 1..NATIVE_HLS_FRAGMENT_LIMIT && range.start in 0..Long.MAX_VALUE - range.length)
                known += range.length
                if (known > NATIVE_HLS_OUTPUT_LIMIT) throw NativeLimit()
            }
        }
        val writer = NativeHlsWriter(plan, dir, key, limitKiB, progress)
        val window = NativeHlsWindow(this, plan, if (limitKiB == 0) width else 1) { part, receive ->
            response(part.url, source.headers, part.range, manifest = false) { reply, input, length ->
                receive(input, length, if (part.range != null) reply.revision(part.url) else ByteArray(32))
            }
        }
        try { writer.download(window::read) } finally { window.clear() }
    }

    private suspend fun playlist(source: Source) =
        response(source.url, source.headers, null, manifest = true) { reply, input, length ->
            val text = input.decodeDocument(reply, length, NATIVE_HLS_MANIFEST_LIMIT)
            val context = currentCoroutineContext()
            parseNativeHls(text, reply.url.toExternalForm(), source.hlsVariables) { context.ensureActive() }
        }

    /** Unlike incremental page parsing, an MPD or caption must be complete. */
    internal suspend fun documentAt(url: String, limit: Int, headers: Map<String, String>): NativeTextDocument =
        withContext(Dispatchers.IO) {
            if (limit !in 1..DASH_TEXT_LIMIT) throw NativeLimit()
            response(url, headers, null, manifest = true, limit = limit.toLong()) { reply, input, length ->
                NativeTextDocument(hlsPublicUrl(reply.url.toExternalForm()), input.decodeDocument(reply, length, limit))
            }
        }

    internal suspend fun transferDocument(url: String, limit: Int, headers: Map<String, String>): String =
        documentAt(url, limit, headers).text.removePrefix("\uFEFF")

    internal suspend fun subtitleRange(
        url: String, range: NativeHlsRange, headers: Map<String, String>
    ): NativeTextBlock = withContext(Dispatchers.IO) {
        if (range.length !in 1..DASH_TEXT_LIMIT.toLong()) throw NativeLimit()
        hlsRequire(range.start in 0..Long.MAX_VALUE - range.length)
        response(url, headers, range, manifest = false) { reply, input, length ->
            NativeTextBlock(input.document(length, range.length.toInt()).toByteArray(), reply.revision(url))
        }
    }

    internal suspend fun subtitleBytes(url: String, limit: Int, headers: Map<String, String>): ByteArray =
        withContext(Dispatchers.IO) {
            if (limit !in 1..DASH_TEXT_LIMIT) throw NativeLimit()
            response(url, headers, null, manifest = false, limit = limit.toLong()) { _, input, length ->
                input.document(length, limit).toByteArray()
            }
        }

    /** Enforce the byte cap before and after decompression. Account for
     * compressed bytes on the transfer's bandwidth budget, including headers. */
    private class Encoded(input: InputStream, private val limit: Int) : FilterInputStream(input) {
        var count = 0
            private set
        override fun read(): Int = super.read().also { if (it >= 0 && ++count > limit) throw NativeLimit() }
        override fun read(bytes: ByteArray, offset: Int, length: Int): Int =
            super.read(bytes, offset, minOf(length, limit - count + 1)).also {
                if (it > 0) count += it
                if (count > limit) throw NativeLimit()
            }
    }

    private suspend fun InputStream.decodeDocument(
        reply: HttpURLConnection, length: Long, limit: Int
    ): String {
        if (length > limit) throw NativeLimit()
        val body = if (reply.contentEncoding.equals("gzip", true)) {
            val raw = Encoded(this, limit)
            val decoded = GZIPInputStream(raw).use { it.document(-1, limit, raw) }
            if (length > raw.count) throw EOFException("Respuesta de descarga incompleta.")
            hlsRequire(length < 0 || length == raw.count.toLong())
            decoded
        } else document(length, limit)
        val text = body.toString("UTF-8")
        hlsRequire('\uFFFD' !in text)
        return text
    }

    private suspend fun InputStream.document(
        length: Long, limit: Int, encoded: Encoded? = null
    ): ByteArrayOutputStream {
        if (length > limit) throw NativeLimit()
        val context = currentCoroutineContext()
        val bandwidth = context[NativeBandwidth]
        var charged = 0
        val bytes = ByteArrayOutputStream(length.coerceIn(16_384L, 512_000L).toInt())
        val block = ByteArray(16 * 1024)
        while (true) {
            context.ensureActive()
            val remaining = limit - bytes.size()
            val n = read(block, 0, minOf(block.size, remaining + 1, bandwidth?.readSize ?: block.size))
            if (bandwidth != null) {
                val received = encoded?.count ?: (charged + n.coerceAtLeast(0))
                bandwidth.consume(received - charged)
                charged = received
            }
            if (n == -1) break
            if (n == 0 || bytes.size() + n > limit) throw NativeLimit()
            bytes.write(block, 0, n)
        }
        if (length > bytes.size()) throw EOFException("Respuesta de descarga incompleta.")
        hlsRequire(length < 0 || bytes.size().toLong() == length)
        return bytes
    }

    private suspend fun <T> response(
        raw: String, headers: Map<String, String>, range: NativeHlsRange?, manifest: Boolean,
        limit: Long = if (manifest) NATIVE_HLS_MANIFEST_LIMIT.toLong() else NATIVE_HLS_FRAGMENT_LIMIT,
        read: suspend (reply: HttpURLConnection, input: InputStream, length: Long) -> T
    ): T {
        val context = currentCoroutineContext()
        context.ensureActive()
        val address = hlsPublicUrl(raw)
        val clean = hlsHeaders(address, headers)
        val connection = if (manifest) connectDocument(address, clean)
            else connect(address, if (range == null) clean else clean + ("Range" to range.header))
        val socket = NativeConnection(connection, context)
        return try {
            context.ensureActive()
            hlsPublicUrl(connection.url.toExternalForm())
            val length = connection.expectedLength(range)
            if (length > limit) throw NativeLimit()
            val encoding = connection.contentEncoding.orEmpty().lowercase()
            val zipped = manifest && encoding == "gzip"
            hlsRequire(encoding.isBlank() || encoding == "identity" || zipped)
            connection.inputStream.use { stream -> read(connection, stream, length) }
        } catch (error: IOException) {
            context.ensureActive()
            throw error
        } finally { socket.close() }
    }
}
