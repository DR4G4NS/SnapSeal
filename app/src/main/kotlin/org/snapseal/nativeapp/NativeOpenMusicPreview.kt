package org.snapseal.nativeapp

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.IOException
import java.net.URI
import java.nio.ByteBuffer
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Only a user gesture may call this function. Bytes stay in the short-lived player's memory. */
internal object NativeOpenMusicPreview {
    private const val LIMIT = 2_400_000
    private const val MAX_INDEX = 512_000
    private val mp3Types = setOf("audio/mpeg", "audio/mp3", "application/octet-stream")
    private val m4aTypes = setOf("audio/mp4", "audio/m4a", "audio/x-m4a", "application/octet-stream")
    private val brands = setOf("M4A ", "isom", "mp41", "mp42", "iso2")

    suspend fun bytes(page: OpenMusicPage): ByteArray = withContext(Dispatchers.IO) {
        val address = page.preview?.takeIf { NativeOpenMusic.previewAllowed(page.origin, it) }
            ?: throw ProtectedMedia()
        val path = URI(address).rawPath
        val response = NativeWeb.open(address, mapOf("Accept" to "audio/*", "Range" to "bytes=0-${LIMIT - 1}")) {
            NativeOpenMusic.previewAllowed(page.origin, it) && URI(it).rawPath == path
        }
        read(page.origin, response)
    }

    internal suspend fun read(origin: OpenMusicLink, response: HttpsURLConnection): ByteArray {
        val context = currentCoroutineContext()
        val socket = NativeConnection(response, context)
        try {
            context.ensureActive()
            if (!origin.single || origin.service !in setOf(OpenMusicService.SHAZAM, OpenMusicService.DEEZER,
                    OpenMusicService.SPOTIFY)) throw ProtectedMedia()
            val m4a = origin.service == OpenMusicService.SHAZAM
            val mime = response.contentType.orEmpty().substringBefore(';').trim().lowercase()
            if (mime !in (if (m4a) m4aTypes else mp3Types) ||
                response.contentEncoding.orEmpty().lowercase() !in listOf("", "identity"))
                throw IOException()
            val span = responseSpan(response.responseCode, response.contentLengthLong,
                response.getHeaderField("Content-Range")) ?: throw IOException()
            if (span.from != 0L || span.length != span.total || span.total > LIMIT) throw NativeLimit()
            val result = response.inputStream.use { source ->
                val input = PageBytes(source, LIMIT, context)
                if (span.total > 0) {
                    // A declared preview fits a single playback buffer.
                    val bytes = ByteArray(span.total.toInt())
                    DataInputStream(input).readFully(bytes)
                    if (input.read() >= 0) throw IOException()
                    bytes
                } else {
                    val output = ByteArrayOutputStream(8192)
                    input.copyTo(output, 16_384)
                    output.toByteArray()
                }
            }
            context.ensureActive()
            val hint = if (m4a) "m4a" else "mp3"
            val kind = identifyMedia(result, hint, mime)
            if (kind?.audio != true || kind.ext != hint) throw IOException()
            if (m4a) result.checkAudioMovie()
            context.ensureActive()
            return result
        } finally { socket.close() }
    }

    /** The Apple preview is a complete progressive audio file. Jump over
     * mdat by its declared length, even when the index follows the audio.
     * Bytes in a compressed sample cannot declare a box or a licence. */
    private fun ByteArray.checkAudioMovie() {
        val data = ByteBuffer.wrap(this)
        var index = false
        var payload = false
        var cursor = 0
        var count = 0
        while (cursor < size) {
            val remaining = size - cursor
            if (remaining < 8 || ++count > 128) throw IOException()
            val length = data.getInt(cursor).toLong() and 0xffffffffL
            val type = String(this, cursor + 4, 4, Charsets.US_ASCII)
            if (type in protectedReelBoxes) throw ProtectedMedia()
            if (cursor == 0 && type != "ftyp") throw IOException()
            val head = if (length == 1L) 16 else 8
            if (remaining < head) throw IOException()
            val width = when (length) {
                1L -> data.getLong(cursor + 8)
                0L -> if (type == "mdat") remaining.toLong() else throw IOException()
                else -> length
            }
            if (width !in head.toLong()..remaining.toLong()) {
                // A malformed file type cannot establish that the brand is clear.
                if (type == "ftyp") throw ProtectedMedia()
                throw IOException()
            }
            val body = cursor + head
            val end = cursor + width.toInt()
            when (type) {
                "ftyp" -> {
                    if (cursor != 0 || end - body !in 8..1024 || (end - body) % 4 != 0) throw IOException()
                    for (i in body until end step 4) {
                        if (i != body + 4 && data.getInt(i) == 0x4d345020) throw ProtectedMedia() // M4P
                    }
                    if (String(this, body, 4, Charsets.US_ASCII) !in brands) throw IOException()
                }
                "moov" -> {
                    if (index || width > MAX_INDEX) throw IOException()
                    val input = ByteArrayInputStream(this, cursor, width.toInt())
                    val tracks = ReelHeader(input, width.toInt(), strictAudio = true).read(continuation = true)
                        ?: throw IOException()
                    if (!tracks.audio || tracks.video) throw IOException()
                    index = true
                }
                "mdat" -> {
                    if (body == end) throw IOException()
                    payload = true
                }
                "free", "wide", "skip" -> Unit
                else -> throw IOException()
            }
            cursor = end
        }
        if (!payload || !index) throw IOException()
    }
}
