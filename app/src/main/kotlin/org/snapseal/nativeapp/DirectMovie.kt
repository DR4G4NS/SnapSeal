package org.snapseal.nativeapp

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

private const val NOT_AVAILABLE = "El formato solicitado no está disponible. Prueba con otra calidad."
private val range = Regex("""bytes (\d+)-(\d+)/(\d+)""", RegexOption.IGNORE_CASE)
internal data class MovieResponse(val start: Long, val total: Long, val length: Long)

internal fun movieResponse(code: Int, mime: String?, size: Long, contentRange: String?): MovieResponse? {
    if (!mime.orEmpty().substringBefore(';').trim().equals("video/mp4", true)) return null
    if (code == 200 && size >= 16) return MovieResponse(0, size, size)
    if (code != 206) return null
    val parts = range.matchEntire(contentRange.orEmpty().trim())?.groupValues ?: return null
    val first = parts[1].toLongOrNull() ?: return null
    val last = parts[2].toLongOrNull() ?: return null
    val total = parts[3].toLongOrNull() ?: return null
    if (first > last || last >= total || total < 16 || last - first + 1 != size) return null
    return MovieResponse(first, total, size)
}

private fun HttpsURLConnection.movieInfo() = movieResponse(
    responseCode, contentType, contentLengthLong, getHeaderField("Content-Range")
)

internal fun strongTag(raw: String?): String? = raw?.takeIf {
    it.length in 3..256 && it.first() == '"' && it.last() == '"' &&
        it.substring(1, it.lastIndex).all { ch -> ch in '!'..'~' && ch != '"' }
}

internal fun MovieResponse.canAppend(offset: Long, previousTag: String?, responseTag: String?): Boolean =
    offset > 0 && start == offset && length == total - offset &&
        strongTag(previousTag) != null && previousTag == strongTag(responseTag)

private fun requireSignature(header: ByteArray) {
    check(header.size >= 12 && String(header, 4, 4, Charsets.US_ASCII) == "ftyp") { NOT_AVAILABLE }
}

private fun PageSource.openMovie(): HttpsURLConnection {
    require(Spotlight.publicMovie(url))
    return (URL(url).openConnection() as HttpsURLConnection).apply {
        instanceFollowRedirects = false
        useCaches = false
        connectTimeout = 11000
        readTimeout = 16000
        setRequestProperty("Accept", "video/mp4")
        setRequestProperty("Accept-Encoding", "identity")
    }
}

/** The URL is opaque. Check the server's actual MIME, length and MP4 signature. */
internal suspend fun PageSource.movieLength(): Long = withContext(Dispatchers.IO) {
    val connection = openMovie()
    try {
        connection.setRequestProperty("Range", "bytes=0-15")
        val info = connection.movieInfo() ?: error(NOT_AVAILABLE)
        check(info.start == 0L && info.length >= 16L) { NOT_AVAILABLE }
        val bytes = ByteArray(16)
        connection.inputStream.use { java.io.DataInputStream(it).readFully(bytes) }
        requireSignature(bytes)
        info.total
    } finally { connection.disconnect() }
}

/** The transfer owns this directory. The entity tag is the only state kept beside the partial file. */
internal suspend fun PageSource.fetchMovie(
    dir: File, limitKiB: Int, progress: (TransferProgress) -> Unit
): File = withContext(Dispatchers.IO) {
    val final = File(dir, "media.mp4")
    val part = File(dir, "media.mp4.part")
    val marker = File(dir, "resume.etag")
    val video = Format("MP4", "mp4", false)
    if (final.isFile) return@withContext validateDownload(final, video)
    var tag = if (part.length() >= 16 && marker.length() in 3..256) strongTag(marker.readText()) else null
    repeat(2) {
        ensureActive()
        val offset = if (tag == null) 0L else part.length()
        val connection = openMovie()
        try {
            if (offset > 0) {
                connection.setRequestProperty("Range", "bytes=$offset-")
                connection.setRequestProperty("If-Range", tag)
            }
            val status = connection.responseCode
            val info = connection.movieInfo()
            val responseTag = strongTag(connection.getHeaderField("ETag"))
            val resume = info?.canAppend(offset, tag, responseTag) == true
            if (offset > 0 && (status == 416 || status == 206 && !resume)) {
                tag = null
                return@repeat
            }
            check(info != null && (resume || info.start == 0L && info.total == info.length)) { NOT_AVAILABLE }
            connection.inputStream.use { source ->
                if (!resume) {
                    // Truncate first. Never bind the new validator to old bytes, even after process death.
                    check(!marker.exists() || marker.delete())
                    FileOutputStream(part, false).use { }
                    if (responseTag != null) marker.writeText(responseTag)
                }
                FileOutputStream(part, true).use { output ->
                    source.copyMovie(output, info, limitKiB, progress)
                }
            }
            ensureActive()
            check(part.length() == info.total) { MediaDefect.INVALID.message }
            check(part.renameTo(final)) { "No se pudo finalizar el archivo." }
            marker.delete()
            return@withContext validateDownload(final, video)
        } catch (e: IOException) {
            ensureActive()
            throw e
        } finally {
            connection.disconnect()
        }
    }
    error(NOT_AVAILABLE)
}

internal suspend fun InputStream.copyMovie(
    sink: java.io.OutputStream, info: MovieResponse, limitKiB: Int, progress: (TransferProgress) -> Unit
) {
    val bandwidth = nativeBandwidth(limitKiB)
    val buffer = ByteArray(NativeBandwidth.BUFFER)
    val begin = System.nanoTime()
    var received = 0L
    var previous = -300L
    while (received < info.length) {
        currentCoroutineContext().ensureActive()
        val count = if (info.start == 0L && received == 0L) {
            check(info.length >= 16) { NOT_AVAILABLE }
            java.io.DataInputStream(this).readFully(buffer, 0, 16)
            requireSignature(buffer)
            16
        } else read(buffer, 0, minOf(bandwidth.readSize.toLong(), info.length - received).toInt())
        if (count <= 0) throw IOException("Incomplete response")
        sink.write(buffer, 0, count)
        received += count
        bandwidth.consume(count)
        val now = (System.nanoTime() - begin) / 1_000_000
        val done = received == info.length
        if (done || now - previous >= 300) {
            val size = info.start + received
            val pct = (100.0 * size / info.total).toInt().coerceIn(0, 99)
            val speed = if (done || now < 100) 0L else (received * 1000.0 / now).toLong()
            progress(TransferProgress(pct, size, info.total, false, speed, done))
            previous = now
        }
    }
}
