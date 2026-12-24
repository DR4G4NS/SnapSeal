package org.snapseal.nativeapp

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.Reader
import java.io.UncheckedIOException
import kotlin.coroutines.CoroutineContext
import java.net.URI
import java.net.URL
import java.util.zip.GZIPInputStream
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Public HTTPS transport. Never log a URL or a provider response in an exception. */
internal class NativeHttpError(val status: Int, val redirect: SearchRedirect? = null) : IOException("HTTP $status")
internal class NativeLimit : IOException("El sitio devolvió demasiados datos.")

internal object NativeWeb {
    private val supported = setOf("accept", "accept-language", "user-agent", "origin", "referer",
        "youtube-restrict", "range", "if-range")
    private val redirects = setOf(301, 302, 303, 307, 308)
    private val rangeSyntax = Regex("""bytes=\d{1,19}-\d{0,19}""")

    internal fun headersFor(url: String, input: Map<String, String>): Map<String, String> = buildMap {
        input.forEach { (name, value) ->
            val key = name.lowercase()
            if (key !in supported || value.length !in 1..4096 || value.any { it !in ' '..'~' }) return@forEach
            when (key) {
                "referer", "origin" -> {
                    val page = URI(rememberedUrl(value) ?: return@forEach)
                    if (key == "origin" && (page.query != null || page.path !in listOf("", "/"))) return@forEach
                    put(name, if (key == "origin") "https://${page.rawAuthority}" else page.toString())
                }
                "youtube-restrict" -> if (value == "Strict" && youtubeRequest(url)) put(name, value)
                "range" -> if (rangeSyntax.matches(value)) put(name, value)
                "if-range" -> if (value.startsWith('"') && value.endsWith('"') && value.length <= 256) put(name, value)
                else -> put(name, value)
            }
        }
        put("Accept-Encoding", "identity")
    }

    private fun checked(raw: String?, allow: (String) -> Boolean): String {
        val clean = publicAsset(raw)?.substringBefore('#') ?: throw IOException("Enlace no válido.")
        if (!allow(clean)) throw IOException("Enlace no válido.")
        return clean
    }

    /** The caller owns the returned connection. Redirects never inherit cookies or authorization. */
    suspend fun open(
        url: String, headers: Map<String, String> = emptyMap(), allow: (String) -> Boolean = { true }
    ): HttpsURLConnection = connect(url, headers, false, allow)

    /** As for text(), but the transfer owns the connection and reads it to EOF. */
    internal suspend fun openDocument(url: String, headers: Map<String, String>): HttpsURLConnection =
        connect(url, headers, true) { true }

    private suspend fun connect(
        url: String, headers: Map<String, String>, compressed: Boolean, allow: (String) -> Boolean
    ): HttpsURLConnection {
        var pending: HttpsURLConnection? = null
        try {
            return withContext(Dispatchers.IO) {
                var next = checked(url, allow)
                val seen = HashSet<String>()
                repeat(6) {
                    ensureActive()
                    if (!seen.add(next)) throw IOException("Demasiadas redirecciones.")
                    val address = URL(next)
                    val connection = address.openConnection() as HttpsURLConnection
                    pending = connection
                    connection.apply {
                        instanceFollowRedirects = false
                        connectTimeout = 10000
                        readTimeout = 16000
                        useCaches = false
                        headersFor(next, headers).forEach { (key, value) -> setRequestProperty(key, value) }
                        if (compressed && headers.keys.none { it.equals("Range", true) })
                            setRequestProperty("Accept-Encoding", "gzip")
                    }
                    val headersGuard = NativeConnection(connection, coroutineContext)
                    val code = try { connection.responseCode } finally { headersGuard.release() }
                    ensureActive()
                    if (code == 200 || code == 206) return@withContext connection
                    if (code !in redirects) throw NativeHttpError(code)
                    val location = connection.getHeaderField("Location") ?: throw NativeHttpError(code)
                    next = checked(URL(address, location).toExternalForm(), allow)
                    connection.disconnect()
                    pending = null
                }
                throw IOException("Demasiadas redirecciones.")
            }
        } catch (failure: Throwable) {
            pending?.disconnect()
            throw failure
        }
    }

    private suspend fun <T> body(
        url: String, limit: Int, headers: Map<String, String>, allow: (String) -> Boolean,
        consume: (InputStream, Int) -> T
    ): T = withContext(Dispatchers.IO) {
        require(limit in 1..24_000_000)
        val connection = connect(url, headers, true, allow)
        val socket = NativeConnection(connection, coroutineContext)
        try {
            if (connection.contentLengthLong > limit) throw NativeLimit()
            val declared = connection.contentLengthLong.coerceIn(16384, 524288).toInt()
            val input = when (connection.contentEncoding?.lowercase()) {
                null, "", "identity" -> connection.inputStream
                "gzip" -> GZIPInputStream(connection.inputStream, 16384)
                else -> throw IOException("Respuesta no compatible.")
            }
            input.use {
                consume(PageBytes(input, limit, coroutineContext), minOf(declared, limit)).also { ensureActive() }
            }
        } finally { socket.close() }
    }

    /** Let a streaming parser stop as soon as it has a complete answer. The byte limit
     * applies after decompression. The reader may not be retained by the caller. */
    suspend fun <T> document(
        url: String, limit: Int, headers: Map<String, String>, allow: (String) -> Boolean, parse: (Reader) -> T
    ): T = body(url, limit, headers, allow) { input, _ ->
        try {
            input.reader(Charsets.UTF_8).buffered(16384).use { reader ->
                reader.mark(1)
                if (reader.read() != 0xFEFF) reader.reset()
                parse(reader)
            }
        } catch (e: UncheckedIOException) {
            throw e.cause ?: e
        }
    }

    suspend fun text(
        url: String, limit: Int = 4_000_000, headers: Map<String, String> = emptyMap(),
        allow: (String) -> Boolean = { true }
    ): String = body(url, limit, headers, allow) { input, size ->
        val output = ByteArrayOutputStream(size)
        input.copyTo(output, 16384)
        output.toString("UTF-8").removePrefix("\uFEFF")
    }
}

/** Reads at most one extra byte to distinguish an exact-size body from overflow.
 * The connection owner closes the underlying stream, including after an early exit. */
internal class PageBytes(
    private val input: InputStream, private var left: Int, private val context: CoroutineContext
) : InputStream() {
    override fun read(): Int {
        context.ensureActive()
        val c = input.read()
        if (c >= 0) {
            if (left == 0) throw NativeLimit()
            left--
        }
        return c
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (offset < 0 || length < 0 || offset > buffer.size - length) throw IndexOutOfBoundsException()
        if (length == 0) return 0
        context.ensureActive()
        val count = input.read(buffer, offset, minOf(length, left + 1))
        if (count == -1) return -1
        if (count <= 0 || count > left) throw NativeLimit()
        left -= count
        return count
    }

    override fun available() = input.available().coerceIn(0, left.coerceAtLeast(0))
}
