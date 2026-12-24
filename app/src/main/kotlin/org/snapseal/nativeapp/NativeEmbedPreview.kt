package org.snapseal.nativeapp

import java.io.EOFException
import java.io.InputStream
import java.nio.ByteBuffer
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject

private const val REEL_LIMIT = 16_384
internal val protectedReelBoxes = setOf("pssh", "sinf", "schm", "tenc", "encv", "enca", "senc")

internal data class ReelTracks(val video: Boolean, val audio: Boolean)

/** Read just the initialization metadata, stopping before any media payload.
 * A partial movie, missing handler or unsupported layout is inconclusive.
 * A muted player can still have a perfectly usable audio track. */
internal class ReelHeader(private val input: InputStream, limit: Int, private val strictAudio: Boolean = false) {
    private class Incomplete : Exception()
    private class Box(val name: String, val body: Int, val end: Int)
    private val data = ByteBuffer.allocate(limit)
    private var boxes = 0
    var afterPayload: Long? = null
        private set

    private fun readTo(end: Int) {
        while (data.position() < end) {
            val n = input.read(data.array(), data.position(), end - data.position())
            if (n <= 0) throw EOFException()
            data.position(data.position() + n)
        }
    }

    private fun box(start: Int, end: Int, top: Boolean = false): Box {
        if (++boxes > 512 || end - start < 8) throw Incomplete()
        readTo(start + 8)
        val size = data.getInt(start).toLong() and 0xffffffffL
        val kind = String(data.array(), start + 4, 4, Charsets.US_ASCII)
        if (kind in protectedReelBoxes) throw ProtectedMedia()
        val header = if (size == 1L) 16 else 8
        if (end - start < header) throw Incomplete()
        readTo(start + header)
        val bytes = if (size == 1L) data.getLong(start + 8) else size
        // An Archive MOV may keep its movie index after the payload.
        // Only a complete, explicit top-level length can locate it.
        if (top && kind == "mdat" && bytes >= header && bytes <= Long.MAX_VALUE - start)
            afterPayload = start + bytes
        if (bytes < header || bytes > end - start) throw Incomplete()
        if (strictAudio) when (kind) {
            "drms", "schi", "saiz", "saio" -> throw ProtectedMedia()
            "mvex", "uuid" -> throw Incomplete()
            "sgpd", "sbgp" -> {
                // FullBox header followed by grouping_type. Roll recovery
                // is normal on AAC. A seig group declares sample encryption.
                if (bytes < header + 12) throw Incomplete()
                readTo(start + header + 8)
                when (data.getInt(start + header + 4)) {
                    0x73656967 -> throw ProtectedMedia() // seig
                    0x726f6c6c, 0x70726f6c -> Unit // roll, prol
                    else -> throw Incomplete()
                }
            }
        }
        return Box(kind, start + header, start + bytes.toInt())
    }

    private fun Box.children(skip: Int = 0): List<Box> {
        if (end - body < skip) throw Incomplete()
        var cursor = body + skip
        val rows = mutableListOf<Box>()
        while (cursor < end) {
            val child = box(cursor, end)
            rows.add(child)
            cursor = child.end
        }
        return rows
    }

    private fun Box.one(name: String) = children().singleOrNull { it.name == name } ?: throw Incomplete()

    /** The in-memory preview is a single progressive AAC track. Version
     * zero of AudioSampleEntry has a 28-byte fixed header. Parse child
     * boxes at that boundary so a real sinf cannot hide inside mp4a. */
    private fun audioEntry(media: List<Box>) {
        val description = media.singleOrNull { it.name == "minf" }?.one("stbl")?.one("stsd") ?: throw Incomplete()
        val sample = description.children(8).singleOrNull() ?: throw Incomplete()
        if (data.getInt(description.body) != 0 || data.getInt(description.body + 4) != 1 ||
            sample.name != "mp4a" || sample.end - sample.body < 28 ||
            data.getShort(sample.body + 8).toInt() != 0) throw Incomplete()
        val boxes = sample.children(28)
        if (boxes.any { it.name != "esds" && it.name != "btrt" && it.name != "chan" }) throw Incomplete()
        val config = boxes.singleOrNull { it.name == "esds" } ?: throw Incomplete()
        if (config.end - config.body <= 4 || data.getInt(config.body) != 0) throw Incomplete()
    }

    private fun tracks(movie: Box): ReelTracks {
        var video = false
        var audio = false
        val tracks = movie.children().filter { it.name == "trak" }
        if (tracks.size !in 1..32 || strictAudio && tracks.size != 1) throw Incomplete()
        for (track in tracks) {
            val media = track.one("mdia").children()
            val handler = media.singleOrNull { it.name == "hdlr" } ?: throw Incomplete()
            if (handler.end - handler.body < 24 || data.getInt(handler.body) != 0) throw Incomplete()
            // Inspect sample entry types for protected streams. Never look
            // for type names inside arbitrary payloads or text metadata.
            if (strictAudio) audioEntry(media)
            else for (info in media.filter { it.name == "minf" }) {
                for (table in info.children().filter { it.name == "stbl" }) {
                    for (entry in table.children().filter { it.name == "stsd" }) entry.children(8)
                }
            }
            when (String(data.array(), handler.body + 8, 4, Charsets.US_ASCII)) {
                "vide" -> video = true
                "soun" -> audio = true
                "text", "sbtl", "subt", "clcp", "meta", "tmcd" -> Unit
                else -> throw Incomplete()
            }
        }
        return ReelTracks(video, audio)
    }

    fun read(quickTime: Boolean = false, continuation: Boolean = false): ReelTracks? {
        try {
            var start = 0
            if (!continuation) {
                val type = box(0, data.capacity(), top = quickTime)
                if (type.name == "ftyp" && type.end - type.body >= 8) start = type.end
                else if (!quickTime) return null
            }
            while (start < data.capacity()) {
                val entry = box(start, data.capacity(), top = true)
                when (entry.name) {
                    "moov" -> {
                        readTo(entry.end)
                        return tracks(entry)
                    }
                    "free", "skip", "wide" -> start = entry.end
                    else -> return null
                }
            }
        } catch (_: Incomplete) { return null }
        return null
    }
}

/** Only a first-party studio preview may request this small prefix. The
 * resolver calls this before conversion choices and transfer plans exist. */
internal suspend fun EmbeddedPage.checkedStudioPreview(
    data: JSONObject,
    open: suspend (String, Map<String, String>, (String) -> Boolean) -> HttpsURLConnection = NativeWeb::open
): JSONObject? {
    if (page.domain != "funnyordie.com" || data !== direct || !data.optBoolean("snap_preview")) return data
    if (players.isNotEmpty() || page != embedArticle(page.url) || data.text("webpage_url") != page.url ||
        data.text("extractor") != "NativeEmbed" || data.has("entries")) return null
    val format = data.optJSONArray("formats")?.takeIf { it.length() == 1 }?.optJSONObject(0) ?: return null
    val url = format.text("url")
    val identity = page.studioIdentity(url) ?: return null
    if (format.text("protocol") != "https" || format.text("ext") != "mp4" ||
        format.text("format_id") != "studio-$identity" || data.manualEmbedId() != "native-manual-$identity") return null
    data.requireBroadcastAccess()
    format.requireBroadcastAccess()
    return withContext(Dispatchers.IO) {
        val headers = mapOf("Accept" to "video/mp4", "Range" to "bytes=0-${REEL_LIMIT - 1}")
        val connection = try { open(url, headers) { it == url } }
        catch (error: NativeHttpError) {
            when (error.status) {
                401, 403, 451 -> throw ProtectedMedia()
                404, 410 -> return@withContext null
                else -> throw error
            }
        }
        NativeConnection(connection, coroutineContext).use {
            if (connection.url.toExternalForm() != url ||
                !connection.contentEncoding.isNullOrBlank() && !connection.contentEncoding.equals("identity", true))
                return@withContext null
            connection.requireMediaBody()
            val span = responseSpan(connection.responseCode, connection.contentLengthLong,
                connection.getHeaderField("Content-Range")) ?: return@withContext null
            if (span.from != 0L) return@withContext null
            val bound = if (span.length in 1L..REEL_LIMIT.toLong()) span.length.toInt() else REEL_LIMIT
            val tracks = connection.inputStream.use { stream ->
                ReelHeader(PageBytes(stream, bound, coroutineContext), bound).read()
            }
            ensureActive()
            if (tracks != null) {
                if (!tracks.video) return@withContext null
                if (!tracks.audio) format.put("acodec", "none")
                if (span.total > 0L) format.put("filesize", span.total)
            }
            data
        }
    }
}
