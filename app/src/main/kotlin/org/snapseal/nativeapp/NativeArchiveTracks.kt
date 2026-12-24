package org.snapseal.nativeapp

import java.io.DataInputStream
import java.io.IOException
import java.net.URI
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

internal typealias ArchiveHeaders = suspend (String, Map<String, String>, (String) -> Boolean) -> HttpsURLConnection

/** Short single-recording publications only. A silent derivative does not
 * tell us whether the original or its other encodings have a sound track. */
internal object NativeArchiveTracks {
    private const val WINDOW = 16_384L
    private const val MAX_BYTES = 8L * 1024 * 1024
    private val order = listOf("mp4", "mov", "ogv")
    private val shard = Regex("""/[0-9]{1,4}""")

    private class Variant(val row: JSONObject, val name: String) {
        val url = row.text("url")
        val size = row.optLong("filesize")
        val ext = row.text("ext")
        val path = URI(url).rawPath.removePrefix("/download")
        var tracks: ReelTracks? = null

        fun accepts(address: String): Boolean {
            if (address == url) return true
            val uri = runCatching { URI(address) }.getOrNull() ?: return false
            val host = uri.host.orEmpty().lowercase()
            if (uri.scheme != "https" || uri.rawUserInfo != null || uri.port !in setOf(-1, 443) ||
                uri.rawQuery != null || uri.rawFragment != null ||
                host != "archive.org" && !host.endsWith(".archive.org")) return false
            return uri.rawPath == "/download$path" || uri.rawPath.endsWith("/items$path") &&
                shard.matches(uri.rawPath.removeSuffix("/items$path"))
        }
    }

    private data class Next(val start: Long, val tag: String, val address: String)

    suspend fun inspect(id: String, document: JSONObject, open: ArchiveHeaders) {
        if (document.text("extractor") != "NativeArchive" || document.has("entries") ||
            document.optInt("duration") !in 0..180) return
        val rows = document.optJSONArray("formats") ?: return
        if (rows.length() !in 1..3) return
        val files = rows.items().map { row ->
            val name = NativeArchive.fileName(row.text("url"), row.text("format_id"), id) ?: return
            val ext = row.text("ext")
            if (ext !in order || row.text("protocol") != "https" || row.optLong("filesize") !in 128..MAX_BYTES ||
                row.text("vcodec") == "none" || row.has("acodec") || !name.endsWith(".$ext", true)) return
            Variant(row, name)
        }
        if (files.size != rows.length() || files.sumOf { it.size } > MAX_BYTES ||
            files.distinctBy { it.name }.size != files.size ||
            files.none { "native-archive-" + manifestId(id, it.name) == document.text("id") }) return
        socialGuard(document)
        files.forEach { socialGuard(it.row) }
        currentCoroutineContext().ensureActive()
        try {
            withTimeoutOrNull(4_000L) {
                withContext(Dispatchers.IO) {
                    val ordered = files.sortedBy { order.indexOf(it.ext) }
                    var left = 4
                    for ((index, file) in ordered.withIndex()) {
                        ensureActive()
                        if (left == 0) break
                        // Confirm the preferred file before opening any siblings.
                        // Three remaining ranges can cover two headers and at
                        // most one trailing index, even if both need one.
                        if (index == 1 && ordered.size == 3 && left == 3 && ordered.first().tracks != null) {
                            inspectPair(file, ordered[2], open)
                            break
                        }
                        left--
                        val next = read(file, null, open)
                        if (next != null && left > 0) {
                            ensureActive()
                            left--
                            read(file, next, open)
                        }
                    }
                }
            }
        } catch (http: NativeHttpError) {
            if (http.status in setOf(401, 403, 451)) throw ProtectedMedia()
            throw http
        } catch (_: IOException) {
            // No second attempt after a transport failure. Unconfirmed files
            // can still be offered directly, without inferred audio features.
        }
        currentCoroutineContext().ensureActive()
        for (file in files) {
            val tracks = file.tracks
            val state = when {
                tracks == null -> "unknown"
                tracks.audio -> "present"
                else -> "silent"
            }
            file.row.put("archive_audio", state)
            if (state == "silent") file.row.put("acodec", "none")
        }
    }

    private suspend fun inspectPair(first: Variant, second: Variant, open: ArchiveHeaders) = coroutineScope {
        val pending = async { read(second, null, open) }
        val a = read(first, null, open)
        val b = pending.await()
        ensureActive()
        if (a != null) read(first, a, open) else if (b != null) read(second, b, open)
        Unit
    }

    /** Never scan the media payload for a movie atom. A second range may
     * begin only at a declared top-level boundary on the very same entity. */
    private suspend fun read(file: Variant, next: Next?, open: ArchiveHeaders): Next? {
        val start = next?.start ?: 0L
        val width = minOf(file.size - start, if (file.ext == "ogv") 4096L else WINDOW)
        val headers = mutableMapOf("Range" to "bytes=$start-${start + width - 1}")
        if (next != null) headers["If-Range"] = next.tag
        var hops = 0
        val connection = open(file.url, headers) {
            if (++hops > 3 || !file.accepts(it)) throw ProtectedMedia()
            true
        }
        val context = currentCoroutineContext()
        NativeConnection(connection, context).use {
            context.ensureActive()
            val destination = connection.url.toExternalForm()
            if (!file.accepts(destination)) throw ProtectedMedia()
            val code = connection.responseCode
            if (code != 200 && code != 206) throw NativeHttpError(code)
            connection.requireMediaBody()
            if (!connection.contentEncoding.isNullOrBlank() && !connection.contentEncoding.equals("identity", true))
                return null
            val span = responseSpan(code, connection.contentLengthLong, connection.getHeaderField("Content-Range"))
                ?: return null
            if (span.from != start || span.total != file.size || span.length <= 0 ||
                code == 206 && span.length > width) return null
            val tag = strongTag(connection.getHeaderField("ETag"))
            if (next != null && (tag != next.tag || destination != next.address)) return null
            val limit = minOf(width, span.length).toInt()
            connection.inputStream.use { stream ->
                val input = PageBytes(stream, limit, context)
                if (file.ext == "ogv") {
                    val bytes = ByteArray(limit)
                    DataInputStream(input).readFully(bytes)
                    val result = oggHeaders(bytes)
                    if (result.complete && result.video) file.tracks = ReelTracks(true, result.audio)
                    return null
                }
                val header = ReelHeader(input, limit)
                val tracks = header.read(quickTime = file.ext == "mov", continuation = next != null)
                if (tracks != null) {
                    if (tracks.video) file.tracks = tracks
                    return null
                }
                val offset = header.afterPayload ?: return null
                if (next != null || tag == null || code != 206 || offset !in 8..file.size - 8) return null
                return Next(offset, tag, destination)
            }
        }
    }
}
