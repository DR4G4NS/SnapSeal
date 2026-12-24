package org.snapseal.nativeapp

import java.io.ByteArrayInputStream
import java.io.InputStream
import java.net.URL
import java.nio.ByteBuffer
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.HttpsURLConnection

/** Optional real MP4 prefix, plus an ISO BMFF free-space box full of nonuniform bytes.
 * The local server double never opens a socket or uses the device's network. */
internal class RangeFixture(
    prefix: ByteArray = byteArrayOf(0, 0, 0, 16) + "ftypisom0000".toByteArray(), val pauseMs: Long = 0
) {
    val bytes = ByteArray(6 * 1024 * 1024 + 37) { (it * 13 xor (it shr 9)).toByte() }.also { data ->
        ByteBuffer.wrap(data).put(prefix).putInt(data.size - prefix.size).put("free".toByteArray())
    }
    val url = "https://cdn.example.org/movie.mp4"
    val tag = "\"stable-1\""
    val stream = NativeStream("main", Source(url, emptyMap(), "https"), "mp4", 360, bytes.size.toLong(), true, true, tag)
    val calls = Collections.synchronizedList(ArrayList<String>())
    val guarded = AtomicInteger()
    val open = AtomicInteger()
    val peak = AtomicInteger()
    val count = AtomicInteger()
    val cutoff = AtomicBoolean()
    @Volatile var cutoffBytes = 65_536
    @Volatile var cap = Int.MAX_VALUE
    @Volatile var mode = ""
    @Volatile var barrier: ((Int) -> Unit)? = null
    @Volatile var onClose: (() -> Unit)? = null

    suspend fun reply(address: String, headers: Map<String, String>): HttpsURLConnection {
        check(url == address)
        val request = headers["Range"].orEmpty()
        calls.add(request)
        val ranged = request.isNotEmpty()
        if (ranged && headers["If-Range"] != null) {
            check(headers["If-Range"] == tag)
            guarded.incrementAndGet()
        }
        if (ranged && mode == "deny") throw NativeHttpError(403)
        if (ranged && mode == "invalid") throw NativeHttpError(416)
        val partial = ranged && mode != "ignored"
        val start = if (partial) request.removePrefix("bytes=").substringBefore('-').toInt() else 0
        val last = if (partial) request.substringAfter('-').toIntOrNull() ?: bytes.lastIndex else bytes.lastIndex
        check(start in bytes.indices && last in start..bytes.lastIndex)
        val length = if (partial) minOf(last - start + 1, cap) else bytes.size
        val delivered = if (partial && cutoff.compareAndSet(true, false)) minOf(length, cutoffBytes) else length
        val etag = if (ranged && mode == "changed") "\"new\"" else tag
        val actual = if (mode == "offset") start + 1 else start
        val active = open.incrementAndGet()
        peak.updateAndGet { maxOf(it, active) }
        val finalUrl = if (mode == "redirect" && start > 0) "https://other.example.org/movie.mp4" else address
        return object : HttpsURLConnection(URL(finalUrl)) {
            private val closed = AtomicBoolean()
            override fun connect() = Unit
            override fun usingProxy() = false
            override fun getCipherSuite() = "test"
            override fun getLocalCertificates() = null
            override fun getServerCertificates() = null
            override fun getResponseCode() = if (partial) 206 else 200
            override fun getContentLengthLong() = if (partial && mode == "timed-end") -1L else length.toLong()
            override fun getContentType() = if (mode == "html" && start > 0) "text/html" else "video/mp4"
            override fun getHeaderField(key: String?): String? = when (key?.lowercase()) {
                "content-range" -> if (!partial) null else "bytes $actual-${start + length - 1}/${bytes.size}"
                "etag" -> when {
                    mode == "weak" -> "W/$etag"
                    mode == "absent" -> null
                    mode == "changed-after-open" && start > 0 -> "\"replaced\""
                    else -> etag
                }
                "content-encoding" -> if (partial && mode == "zip") "gzip" else null
                else -> null
            }
            override fun getInputStream(): InputStream = object : ByteArrayInputStream(bytes, start, delivered) {
                override fun read(): Int {
                    if (mode == "timed-end" && start == 0 && available() == 0)
                        throw java.net.SocketTimeoutException()
                    return super.read()
                }

                override fun read(dst: ByteArray, offset: Int, len: Int): Int {
                    if (pauseMs > 0) Thread.sleep(pauseMs)
                    val n = super.read(dst, offset, len)
                    if (n > 0) {
                        val received = this@RangeFixture.count.addAndGet(n)
                        barrier?.invoke(received)
                    }
                    return n
                }
            }
            override fun disconnect() {
                if (closed.compareAndSet(false, true)) {
                    open.decrementAndGet()
                    onClose?.invoke()
                }
            }
        }
    }
}
