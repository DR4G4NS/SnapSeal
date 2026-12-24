package org.snapseal.nativeapp

import java.io.ByteArrayOutputStream
import java.net.URL
import java.net.URLEncoder
import javax.net.ssl.HttpsURLConnection
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal data class LyricsRecord(
    val id: Long, val title: String, val artist: String, val album: String,
    val seconds: Int, val synced: Boolean
)

private fun String.displayField() = trim().take(160).filterNot(Char::isISOControl)
    .trimEnd { it.isHighSurrogate() }

internal fun lyricQuery(value: String): String? = value.trim().takeIf {
    it.length in 2..180 && it.any(Char::isLetterOrDigit) && !it.contains("://") &&
        !it.startsWith('/') && '\\' !in it && !it.contains('@') && it.none(Char::isISOControl)
}

internal fun PlayEntry.canLookUpLyrics() = recordHistory && local?.privateDownload != true && !live

internal fun lyricResults(response: String, target: Int): List<LyricsRecord> =
    JSONArray(response).items().take(20).mapNotNull { row ->
        val id = row.optLong("id")
        val title = row.text("trackName").displayField()
        val synced = row.optBoolean("hasSyncedLyrics")
        if (title.isBlank() || id <= 0L || row.optBoolean("instrumental") ||
            !synced && !row.optBoolean("hasPlainLyrics")) return@mapNotNull null
        LyricsRecord(id, title, row.text("artistName").displayField(),
            row.text("albumName").displayField(), row.optInt("duration").coerceIn(0, 86400), synced)
    }.distinctBy { it.id }.sortedWith(compareByDescending<LyricsRecord> {
        target > 0 && it.seconds > 0 && abs(target.toLong() - it.seconds) <= 3L
    }.thenByDescending { it.synced })

internal fun readLyricRecord(response: String, id: Long): List<LyricLine> {
    val row = JSONObject(response)
    if (id < 1 || row.optLong("id") != id || row.optBoolean("instrumental")) return emptyList()
    val timed = parseLyrics(row.text("syncedLyrics"))
    if (timed.any { it.ms != null && it.words.isNotBlank() }) return timed
    return parseLyrics(row.text("plainLyrics"))
}

internal interface LyricsCatalog {
    suspend fun search(query: String, duration: Int): List<LyricsRecord>
    suspend fun load(id: Long): List<LyricLine>
}

/** Public LRCLIB API. Search summaries only, followed by one explicitly chosen record. */
internal class PublicLyrics(private val version: String) : LyricsCatalog {
    override suspend fun search(query: String, duration: Int): List<LyricsRecord> = withContext(Dispatchers.IO) {
        val terms = URLEncoder.encode(requireNotNull(lyricQuery(query)), "UTF-8")
        lyricResults(request("v2/search?q=$terms", 256 * 1024), duration)
    }

    override suspend fun load(id: Long): List<LyricLine> = withContext(Dispatchers.IO) {
        require(id > 0)
        readLyricRecord(request("get/$id", 1024 * 1024), id)
    }

    private suspend fun request(path: String, maximum: Int): String = withContext(Dispatchers.IO) {
        check(System.currentTimeMillis() >= nextCall) { LIMITED }
        val http = URL("https://lrclib.net/api/$path").openConnection() as HttpsURLConnection
        try {
            http.useCaches = false
            http.instanceFollowRedirects = false
            http.connectTimeout = 8000
            http.readTimeout = 12000
            http.setRequestProperty("User-Agent", "SnapSeal/$version (Android)")
            http.setRequestProperty("Accept", "application/json")
            when (http.responseCode) {
                200 -> Unit
                429, 503 -> {
                    val now = System.currentTimeMillis()
                    val header = http.getHeaderField("Retry-After")?.trim()
                    val seconds = header?.toLongOrNull()?.coerceIn(1, 86400)
                    nextCall = if (seconds != null) now + seconds * 1000
                        else http.getHeaderFieldDate("Retry-After", now + 60_000)
                    error(LIMITED)
                }
                404 -> error("No se encontró la letra.")
                else -> error("No se pudo consultar LRCLIB.")
            }
            check(http.contentLengthLong <= maximum &&
                http.contentType.orEmpty().substringBefore(';').trim().equals("application/json", true)) {
                "No se pudo consultar LRCLIB."
            }
            http.inputStream.use { input ->
                val bytes = ByteArrayOutputStream()
                val chunk = ByteArray(8192)
                while (true) {
                    ensureActive()
                    val n = input.read(chunk)
                    if (n < 0) break
                    check(n + bytes.size() <= maximum) { "No se pudo consultar LRCLIB." }
                    bytes.write(chunk, 0, n)
                }
                bytes.toString("UTF-8")
            }
        } finally { http.disconnect() }
    }

    private companion object {
        @Volatile var nextCall = 0L
        const val LIMITED = "LRCLIB ha limitado las consultas. Inténtalo más tarde."
    }
}
