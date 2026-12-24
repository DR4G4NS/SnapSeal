package org.snapseal.nativeapp

import java.io.BufferedInputStream
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.URI
import java.nio.ByteBuffer
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Base64
import java.util.Locale
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal data class NativeKind(val ext: String, val audio: Boolean)
internal data class NativeProbe(val kind: NativeKind, val length: Long, val rangeTag: String? = null)
internal data class NativeSpan(val from: Long, val length: Long, val total: Long)

internal fun IOException.transientTransferFailure() =
    this is EOFException || this is SocketTimeoutException || this is SocketException ||
        this is NativeHttpError && status in setOf(500, 502, 503, 504)

/** One budget follows the initial request into its writer. A timeout before
 * the first byte must not give the same transfer a fresh pair of retries. */
internal class TransferRetries {
    private var count = 0
    val finalAttempt get() = count >= 2

    suspend fun after(error: IOException) {
        currentCoroutineContext().ensureActive()
        if (finalAttempt || !error.transientTransferFailure()) throw error
        delay(400L shl count++)
    }

    suspend inline fun <T> request(block: () -> T): T {
        while (true) {
            currentCoroutineContext().ensureActive()
            try { return block() } catch (error: IOException) { after(error) }
        }
    }
}

private fun isMediaDocument(type: String) =
    type.startsWith("text/") || "html" in type || "json" in type || "xml" in type

/** A later partial response has no file header of its own to identify. An
 * explicitly textual reply must never replace bytes in a valid media file. */
internal fun HttpsURLConnection.requireMediaBody() {
    val mime = contentType.orEmpty().substringBefore(';').trim().lowercase(Locale.ROOT)
    if (isMediaDocument(mime)) error(MediaDefect.PAGE.message)
}

internal data class OggHeaders(val video: Boolean, val audio: Boolean, val opus: Boolean, val complete: Boolean)

/** Only inspect each logical stream's first identification packet. The
 * initial group is complete once a regular page follows its BOS pages. */
internal fun oggHeaders(bytes: ByteArray, text: String = bytes.toString(Charsets.ISO_8859_1)): OggHeaders {
    var start = 0
    var opus = false
    var audio = false
    var video = false
    var unknown = false
    var complete = false
    while (start + 28 <= text.length && text.startsWith("OggS", start)) {
        val flags = bytes[start + 5].toInt()
        if (bytes[start + 4].toInt() != 0 || flags !in 0..7) break
        val count = bytes[start + 26].toInt() and 255
        val body = start + 27 + count
        if (count == 0 || body + 7 > text.length) break
        if (flags and 2 == 0) {
            complete = start > 0 && !unknown
            break
        }
        if (flags and 1 != 0) break
        val first = bytes[start + 27].toInt() and 255
        when {
            first >= 7 && text.startsWith("\u0080theora", body) -> video = true
            first >= 8 && text.startsWith("OpusHead", body) -> opus = true
            first >= 7 && text.startsWith("\u0001vorbis", body) -> audio = true
            first >= 8 && text.startsWith("fishead\u0000", body) -> Unit
            else -> unknown = true
        }
        var end = body
        for (i in start + 27 until body) end += bytes[i].toInt() and 255
        start = end
    }
    return OggHeaders(video, audio || opus, opus, complete)
}

/** Binary identification for files served with generic or misleading content types. */
internal fun identifyMedia(bytes: ByteArray, ext: String = "", mime: String = ""): NativeKind? {
    if (bytes.size < 12) return null
    val hint = ext.lowercase(Locale.ROOT)
    val type = mime.substringBefore(';').trim().lowercase(Locale.ROOT)
    if (isMediaDocument(type)) return null
    val text = String(bytes, 0, minOf(bytes.size, 4096), Charsets.ISO_8859_1)
    val audio = type.startsWith("audio/") || hint in setOf("m4a", "aac", "weba", "opus", "ogg", "oga")
    val first = bytes[0].toInt() and 255
    val second = bytes[1].toInt() and 255
    return when {
        text.substring(4, 8) in setOf("ftyp", "moov", "mdat", "wide", "free", "skip", "styp", "moof") -> {
            val brand = text.substring(8, 12)
            if (brand in setOf("heic", "heix", "mif1", "avif", "avis")) return null
            if (hint == "m4b") return if (brand == "M4P ") null else NativeKind("m4b", true)
            val sound = audio || brand in setOf("M4A ", "M4B ", "M4P ")
            NativeKind(if (sound) "m4a" else if (brand == "qt  ") "mov" else "mp4", sound)
        }
        text.startsWith("\u001A\u0045\u00DF\u00A3") -> NativeKind(
            if (hint == "mkv" || "matroska" in type) "mkv" else "webm", audio)
        text.startsWith("RIFF") && text.substring(8, 12) == "WAVE" -> NativeKind("wav", true)
        text.startsWith("RIFF") && text.startsWith("AVI LIST", 8) && text.startsWith("hdrl", 20) ->
            NativeKind("avi", false)
        text.startsWith("OggS") -> oggHeaders(bytes, text).let {
            when {
                it.video -> NativeKind("ogv", false)
                hint == "ogv" -> null
                else -> NativeKind(if (it.opus) "opus" else "ogg", true)
            }
        }
        text.startsWith("fLaC") -> NativeKind("flac", true)
        text.startsWith("ID3") || first == 255 && second and 224 == 224 ->
            NativeKind(if (hint == "aac" || "aac" in type || first == 255 && second and 246 == 240)
                "aac" else "mp3", true)
        text.startsWith("FLV") -> flvKind(bytes)
        bytes.size >= 377 && first == 71 && bytes[188] == 71.toByte() && bytes[376] == 71.toByte() ->
            NativeKind("ts", audio)
        else -> null
    }
}

/** FLV v1 header, PreviousTagSize0 and the first tag header. Limit the
 * initial offset to the prefix available to both the probe and the writer. */
private fun flvKind(bytes: ByteArray): NativeKind? {
    if (bytes[3].toInt() != 1) return null
    val flags = bytes[4].toInt()
    if (flags != 1 && flags != 4 && flags != 5) return null
    val header = ByteBuffer.wrap(bytes)
    val offset = header.getInt(5)
    if (offset !in 9..(minOf(bytes.size, 512) - 15) || header.getInt(offset) != 0) return null
    val type = bytes[offset + 4].toInt()
    if (type != 8 && type != 9 && type != 18) return null
    if (type == 8 && flags == 1 || type == 9 && flags == 4) return null
    if (header.getInt(offset + 11) and 0x00ffffff != 0) return null
    return NativeKind("flv", flags == 4)
}

private val partialRange = Regex("""bytes (\d+)-(\d+)/(\d+)""", RegexOption.IGNORE_CASE)

internal fun responseSpan(code: Int, length: Long, range: String?): NativeSpan? {
    if (code == 200 && range.isNullOrBlank() && length != 0L)
        return NativeSpan(0, length.coerceAtLeast(-1L), length.coerceAtLeast(-1L))
    if (code != 206) return null
    val parts = partialRange.matchEntire(range.orEmpty().trim())?.groupValues ?: return null
    val first = parts[1].toLongOrNull() ?: return null
    val last = parts[2].toLongOrNull() ?: return null
    val total = parts[3].toLongOrNull() ?: return null
    if (first > last || last >= total || total < 12) return null
    val size = last - first + 1
    if (length >= 0 && length != size) return null
    return NativeSpan(first, size, total)
}

private fun HttpsURLConnection.span(): NativeSpan {
    val code = responseCode
    if (code != 200 && code != 206) throw NativeHttpError(code)
    return responseSpan(code, contentLengthLong, getHeaderField("Content-Range"))
        ?: throw IOException("Respuesta de descarga incompleta.")
}

private fun HttpsURLConnection.checkEncoding() {
    if (!contentEncoding.isNullOrEmpty() && !contentEncoding.equals("identity", true))
        throw IOException("Respuesta no compatible.")
}

/** An ETag is local to one resource. A changed redirect target must not supply
 * the remainder of another file, even if the two tags and lengths coincide. */
private fun HttpsURLConnection.redirectMark(source: String): String? {
    val target = url.toExternalForm()
    if (target == source) return null
    return Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(target.toByteArray()))
}

private suspend fun InputStream.header(limit: Int, length: Long): ByteArray {
    val wanted = if (length < 0) limit else minOf(limit.toLong(), length).toInt()
    val head = ByteArray(wanted)
    val context = currentCoroutineContext()
    var used = 0
    while (used < wanted) {
        context.ensureActive()
        val read = read(head, used, wanted - used)
        if (read <= 0) {
            if (length >= 0 || read == 0) throw EOFException()
            break
        }
        used += read
    }
    return if (used == wanted) head else head.copyOf(used)
}

/** Holds the first response until it is passed to the serial writer or
 * claimed by lane zero. It is never shared between two readers. */
internal class NativeRangeResponse(
    private val connection: HttpsURLConnection, context: kotlin.coroutines.CoroutineContext
) : java.io.Closeable {
    private var guard: NativeConnection? = NativeConnection(connection, context)
    var body: InputStream? = null
        private set
    var rangeTag: String? = null
        private set

    suspend fun prepare(track: NativeStream, requested: Long): Boolean {
        when (val code = connection.responseCode) {
            200 -> return true
            206 -> connection.requireMediaBody()
            416 -> return false
            else -> throw NativeHttpError(code)
        }
        if (connection.url.toString() != track.source.url) return false
        val span = responseSpan(206, connection.contentLengthLong, connection.getHeaderField("Content-Range"))
            ?: return false
        if (span.from != 0L || span.total != track.size || span.length !in 4096L..requested ||
            !connection.contentEncoding.isNullOrEmpty() && !connection.contentEncoding.equals("identity", true))
            return false
        val tag = strongTag(connection.getHeaderField("ETag")) ?: return false
        val input = BufferedInputStream(connection.inputStream, 8192)
        input.mark(4096)
        val head = input.header(4096, span.length)
        if (requested == 4096L) {
            if (connection.contentLengthLong < 0 && input.read() != -1) return false
        } else input.reset()
        val kind = identifyMedia(head, track.ext, connection.contentType.orEmpty())
            ?: error(MediaDefect.PAGE.message)
        if (kind != track.playableKind) return false
        rangeTag = tag
        body = input
        return true
    }

    fun take(): HttpsURLConnection? {
        val owner = guard ?: return null
        guard = null
        owner.release()
        return connection
    }

    override fun close() { guard?.close() }
}

internal class NativeFile(
    private val open: suspend (String, Map<String, String>) -> HttpsURLConnection =
        { url, headers -> NativeWeb.open(url, headers) }
) {
    suspend fun probe(source: Source, hint: String = ""): NativeProbe = withContext(Dispatchers.IO) {
        val retries = TransferRetries()
        try {
            retries.request {
                val headers = if (retries.finalAttempt) source.headers else source.headers + ("Range" to "bytes=0-4095")
                probeOnce(source, hint, headers)
            }
        } catch (error: NativeHttpError) {
            if (error.status != 416 || retries.finalAttempt) throw error
            retries.request { probeOnce(source, hint, source.headers) }
        }
    }

    private suspend fun probeOnce(source: Source, hint: String, headers: Map<String, String>): NativeProbe {
        val connection = open(source.url, headers)
        val context = currentCoroutineContext()
        val socket = NativeConnection(connection, context)
        return try {
            connection.checkEncoding()
            val span = connection.span()
            connection.requireMediaBody()
            if (span.from != 0L) throw IOException("Respuesta de descarga incompleta.")
            val head = connection.inputStream.use {
                val bytes = it.header(4096, span.length)
                if (span.length in 1L..4096 && connection.contentLengthLong < 0 && it.read() != -1)
                    throw IOException("Respuesta de descarga incompleta.")
                bytes
            }
            context.ensureActive()
            val suffix = hint.ifBlank { URI(source.url).path.orEmpty().substringAfterLast('.', "") }
            val kind = identifyMedia(head, suffix, connection.contentType.orEmpty())
                ?: error(MediaDefect.PAGE.message)
            val tag = if (connection.responseCode == 206 && connection.url.toString() == source.url)
                strongTag(connection.getHeaderField("ETag")) else null
            NativeProbe(kind, span.total.coerceAtLeast(0L), tag)
        } finally { socket.close() }
    }

    suspend fun downloadTrack(
        track: NativeStream, dir: File, key: String, limitKiB: Int, parallel: Boolean,
        progress: (TransferProgress) -> Unit
    ): File {
        if (track.ext == "ogv") restoreOgvPart(track, dir, key)
        val retries = TransferRetries()
        if (track.rangeTag != null) {
            val ranged = NativeRanges(open, firstRetries = retries).download(track, dir, key, limitKiB, parallel, progress)
            if (ranged != null) return ranged
        } else if (track.declaredLength && track.direct && track.size in RANGE_THRESHOLD..(64L shl 30)) {
            val ranged = tryDeclaredLength(track, dir, key, limitKiB, parallel, retries, progress)
            if (ranged != null) return ranged
        }
        return serial(track.source, dir, key, track.playableKind, limitKiB, retries, progress)
    }

    /** Older builds used .ogg for Archive video too. Adopt only a uniquely
     * identified video checkpoint. Serial still verifies the server's ETag,
     * destination, range and size before appending anything. */
    private suspend fun restoreOgvPart(track: NativeStream, dir: File, key: String) {
        if (!track.video || !track.direct || !track.declaredLength || !track.id.startsWith("archive-") ||
            !key.matches(Regex("[a-z0-9-]{1,40}"))) return
        val name = NativeArchive.fileName(track.source.url, track.id) ?: return
        if (!name.endsWith(".ogv", true)) return
        withContext(Dispatchers.IO) {
            val old = File(dir, "$key.ogg.part")
            val next = File(dir, "$key.ogv.part")
            val state = File(dir, "$key.validator")
            if (!old.isFile || old.length() !in 35L until track.size || !state.isFile || state.length() !in 4..352 ||
                next.exists() || File(dir, "$key.ogv").exists() || File(dir, "$key.ranges.part").exists()) return@withContext
            try {
                val lines = state.readLines()
                if (lines.size !in 2..3 || lines[0].toLongOrNull() != track.size || strongTag(lines[1]) == null ||
                    lines.size == 3 && !lines[2].matches(Regex("[A-Za-z0-9+/]{43}="))) return@withContext
                val head = old.inputStream().use { it.header(512, old.length()) }
                if (identifyMedia(head, "ogv") == track.playableKind) Files.move(old.toPath(), next.toPath())
                Unit
            } catch (_: IOException) {
                // Leave a doubtful legacy checkpoint untouched. The normal
                // transfer starts from zero and owns cleanup of the work dir.
                ensureActive()
            }
        }
    }

    /** The exact size on a public format row can size the first request. It
     * cannot authorize assembling ranges. Require the server's own consistent
     * 206, strong ETag and a valid binary header before starting the other two.
     * A server returning 200 is consumed directly without another GET. */
    private suspend fun tryDeclaredLength(
        track: NativeStream, dir: File, key: String, limitKiB: Int, parallel: Boolean,
        retries: TransferRetries, progress: (TransferProgress) -> Unit
    ): File? = withContext(Dispatchers.IO) {
        require(key.matches(Regex("[a-z0-9-]{1,40}")))
        val target = File(dir, "$key.${track.ext}")
        if (target.length() > 0 || File(dir, "$key.${track.ext}.part").exists()) return@withContext null
        val source = track.source
        val paused = File(dir, "$key.ranges.part").isFile
        if (!paused && (!parallel || limitKiB > 0 || !coroutineContext.transferUnlimited)) return@withContext null
        if (source.headers.keys.any { it.equals("Range", true) || it.equals("If-Range", true) })
            return@withContext null
        // A refreshed URL must prove that its bytes still match the journal.
        // A server returning the whole file on resume also needs only one GET.
        val requested = if (paused) 4096L else track.size / RANGE_LANES
        val first = retries.request {
            // A proxy can consistently drop Range requests. Use the last
            // allowed attempt for a plain GET only when starting from zero.
            if (!paused && retries.finalAttempt) return@request null
            val connection = try {
                open(source.url, source.headers + ("Range" to "bytes=0-${requested - 1}"))
            } catch (error: NativeHttpError) {
                if (error.status == 416) return@request null
                throw error
            }
            val response = NativeRangeResponse(connection, coroutineContext)
            var handoff = false
            try {
                if (!response.prepare(track, requested)) return@request null
                ensureActive()
                handoff = true
                response
            } finally { if (!handoff) response.close() }
        }
        first.use { initial ->
            val tag = initial?.rangeTag
            if (tag == null) {
                return@withContext serial(source, dir, key, track.playableKind, limitKiB, retries, progress, initial)
            }
            // Release the small verification response before opening the next
            // missing interval. In serial mode only one connection may be active.
            if (paused) initial.close()
            NativeRanges(open, if (paused) null else initial, retries)
                .download(track.copy(rangeTag = tag), dir, key, limitKiB, parallel, progress)
        }
    }

    /**
     * Only a strong matching validator can join responses from different requests.
     * Save size, ETag and an optional digest of a redirected destination.
     * The sidecar never contains media URLs, titles, authorization or cookies.
     */
    suspend fun download(
        source: Source, dir: File, key: String, kind: NativeKind, limitKiB: Int,
        progress: (TransferProgress) -> Unit
    ): File = serial(source, dir, key, kind, limitKiB, TransferRetries(), progress)

    private suspend fun serial(
        source: Source, dir: File, key: String, kind: NativeKind, limitKiB: Int,
        retries: TransferRetries, progress: (TransferProgress) -> Unit, initial: NativeRangeResponse? = null
    ): File = withContext(Dispatchers.IO) {
        require(key.matches(Regex("[a-z0-9-]{1,40}")) && kind.ext.matches(Regex("[a-z0-9]{2,6}")))
        val complete = File(dir, "$key.${kind.ext}")
        val part = File(dir, "$key.${kind.ext}.part")
        val state = File(dir, "$key.validator")
        if (complete.isFile && complete.length() > 0) return@withContext complete
        val meter = NativeMeter(nativeBandwidth(limitKiB), progress)
        val existing = part.length()
        val buf = ByteArray(NativeBandwidth.BUFFER)
        var restarts = 0
        var requestWhole = false
        var requests = 0
        while (true) {
            ensureActive()
            if (++requests > 8192) throw IOException("Respuesta de descarga incompleta.")
            val previous = state.takeIf { !requestWhole && it.length() in 4..352 }
                ?.readLines()?.takeIf { it.size in 2..3 }
            val tag = strongTag(previous?.getOrNull(1))
            val expected = previous?.firstOrNull()?.toLongOrNull() ?: 0L
            val offset = if (tag != null && part.length() in 12L until expected) part.length() else 0L
            val headers = if (offset == 0L) source.headers else source.headers +
                mapOf("Range" to "bytes=$offset-", "If-Range" to tag!!)
            try {
                val connection = initial?.take() ?: open(source.url, headers)
                val socket = NativeConnection(connection, coroutineContext)
                try {
                    connection.checkEncoding()
                    val span = connection.span()
                    connection.requireMediaBody()
                    val validator = strongTag(connection.getHeaderField("ETag"))
                    val redirect = if (validator != null) connection.redirectMark(source.url) else null
                    val resume = offset > 0 && span.from == offset && expected == span.total &&
                        tag == validator && previous?.getOrNull(2) == redirect
                    if (!resume && span.from != 0L) {
                        if (offset == 0L || ++restarts > 1) throw IOException("Respuesta de descarga incompleta.")
                        // Keep the old checkpoint until the replacement's header
                        // is verified. A failed full GET must not destroy progress.
                        requestWhole = true
                        continue
                    }
                    if (span.length in 1 until span.total) {
                        if (validator == null) throw IOException("Respuesta de descarga incompleta.")
                        // Some servers report 206 but keep returning the same prefix.
                        // Never truncate good bytes in a loop. A new revision may
                        // replace the prefix only once before we require progress.
                        if (offset > 0 && span.from == 0L) {
                            val repeated = validator == tag && span.total == expected && span.length <= offset
                            if (repeated || ++restarts > 1) throw IOException("Respuesta de descarga incompleta.")
                        }
                    }
                    connection.inputStream.use { input ->
                        val head = if (resume) null else input.header(512, span.length)
                        if (head != null) {
                            val found = identifyMedia(head, kind.ext, connection.contentType.orEmpty())
                                ?: error(MediaDefect.PAGE.message)
                            if (found.ext != kind.ext && (found.ext to kind.ext) !in equivalent)
                                error(MediaDefect.INVALID.message)
                            if (File(dir, "$key.ranges.part").isFile) discardRanges(dir, key)
                            if (state.exists() && !state.delete()) throw IOException()
                            requestWhole = false
                        }
                        if (!resume) meter.reused = 0L
                        else if (requests == 1) meter.reused = minOf(existing, offset)
                        FileOutputStream(part, resume).use { sink ->
                            if (!resume && validator != null && span.total > 0)
                                state.writeText("${span.total}\n$validator" + (redirect?.let { "\n$it" } ?: ""))
                            var copied = 0L
                            if (head != null) {
                                sink.write(head)
                                copied = head.size.toLong()
                                meter.update(copied, span.total, head.size)
                            }
                            while (span.length < 0 || copied < span.length) {
                                ensureActive()
                                val block = meter.readSize
                                val size = if (span.length < 0) block else minOf(span.length - copied, block.toLong()).toInt()
                                val count = input.read(buf, 0, size)
                                if (count <= 0) {
                                    if (span.length >= 0 || count == 0) throw EOFException()
                                    break
                                }
                                sink.write(buf, 0, count)
                                copied += count
                                meter.update(span.from + copied, span.total, count)
                            }
                            // A chunked 206 still has exact boundaries. Do not
                            // leave surplus bytes eligible for a later resume.
                            if (span.length >= 0 && connection.contentLengthLong < 0) {
                                var confirmed = false
                                try {
                                    if (input.read() != -1) throw IOException("Respuesta de descarga incompleta.")
                                    ensureActive()
                                    confirmed = true
                                } finally {
                                    if (!confirmed) sink.channel.truncate(if (resume) offset else 0L)
                                }
                            }
                            sink.fd.sync()
                        }
                    }
                    ensureActive()
                    if (span.total > 0 && part.length() < span.total) continue
                    if (part.length() < 12 || span.total > 0 && part.length() != span.total)
                        error(MediaDefect.INVALID.message)
                    break
                } finally { socket.close() }
            } catch (e: IOException) {
                ensureActive()
                if (e is NativeHttpError && e.status == 416 && offset > 0 && restarts++ == 0) {
                    requestWhole = true
                    continue
                }
                retries.after(e)
            }
        }
        ensureActive()
        if (!part.renameTo(complete)) error("No se pudo finalizar el archivo.")
        state.delete()
        progress(TransferProgress(99, complete.length(), complete.length(), false, 0L, true, reusedBytes = meter.reused))
        complete
    }

    private companion object {
        val equivalent = setOf("mp4" to "mov", "mov" to "mp4", "opus" to "ogg", "ogg" to "opus")
    }
}

internal class NativeMeter(
    private val bandwidth: NativeBandwidth, private val progress: (TransferProgress) -> Unit
) {
    val readSize get() = bandwidth.readSize
    private val start = System.nanoTime()
    private var bytes = 0L
    private var last = -300L
    var reused = 0L

    suspend fun update(done: Long, total: Long, count: Int) {
        currentCoroutineContext().ensureActive()
        bytes += count
        bandwidth.consume(count)
        val ms = (System.nanoTime() - start) / 1_000_000
        if (ms - last >= 300L) {
            val percent = if (total > 0) (done * 100.0 / total).toInt().coerceIn(0, 99) else -1
            val bps = if (ms < 100) 0L else (bytes * 1000.0 / ms).toLong()
            progress(TransferProgress(percent, done, total.coerceAtLeast(0L), false, bps, false, reusedBytes = reused))
            last = ms
        }
    }
}
