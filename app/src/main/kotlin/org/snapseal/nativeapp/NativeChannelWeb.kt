package org.snapseal.nativeapp

import java.io.ByteArrayOutputStream
import java.net.URI
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

internal const val YT_WEB = "https://www.youtube.com"
internal typealias NativeFeedFetch = suspend (String, Map<String, String>, JSONObject?) -> String

/** Use only the two public cursor actions supplied by a selected page section.
 * Never follow a URL from a menu, a comment, or an API response. */
internal enum class NativeFeedAction(val path: String, private val request: String) {
    BROWSE("/youtubei/v1/browse", "CONTINUATION_REQUEST_TYPE_BROWSE"),
    NEXT("/youtubei/v1/next", "CONTINUATION_REQUEST_TYPE_WATCH_NEXT");

    fun token(command: JSONObject?): String? {
        val continuation = command?.optJSONObject("continuationCommand") ?: return null
        val metadata = command.ytAt("commandMetadata", "webCommandMetadata")
        if (metadata?.has("apiUrl") == true && metadata.text("apiUrl") != path) return null
        if (continuation.has("request") && continuation.text("request") != request) return null
        if (metadata?.text("apiUrl") != path && continuation.text("request") != request) return null
        return (continuation.opt("token") as? String)?.takeIf { value ->
            value.length in 1..16_384 && value.all { it in '!'..'~' }
        }
    }

    fun cursor(rows: JSONArray?): String? = rows.ytRows(400).firstNotNullOfOrNull { row ->
        token(row.ytAt("continuationItemRenderer", "continuationEndpoint")
            ?: row.ytAt("continuationItemViewModel", "continuationCommand", "innertubeCommand"))
    }
}

internal class NativeChannelWeb(
    private val page: String, language: String, private val restricted: Boolean,
    private val fetch: NativeFeedFetch = ::publicFeedFetch
) {
    private val locale = language.takeIf { it.matches(Regex("""[a-zA-Z]{2,3}(?:-[a-zA-Z0-9]{2,8}){0,2}""")) }
        ?: "es"

    private fun headers(json: Boolean) = buildMap {
        put("Accept-Language", locale)
        put("User-Agent", SEARCH_AGENT)
        put("Accept", if (json) "application/json" else "text/html,application/xhtml+xml")
        if (restricted) put("YouTube-Restrict", "Strict")
        if (json) {
            put("Origin", YT_WEB)
            put("Referer", page)
        }
    }

    suspend fun start(): Pair<String, JSONObject>? {
        if (!page.startsWith("$YT_WEB/")) return null
        val html = fetch(page, headers(false), null)
        val data = NativeYouTube.initialData(html) ?: return null
        return publicSearchVersion(html) to data
    }

    suspend fun more(action: NativeFeedAction, version: String, cursor: String): JSONObject? {
        if (version.isEmpty()) return null
        val client = JSONObject().put("clientName", "WEB").put("clientVersion", version).put("hl", locale)
        val body = JSONObject().put("context", JSONObject().put("client", client)).put("continuation", cursor)
        val text = fetch("$YT_WEB${action.path}?prettyPrint=false", headers(true), body)
        return try { JSONObject(text) } catch (_: JSONException) { null }
    }
}

/** HTTP errors remain visible to the caller. In particular a restriction must
 * never be confused with a missing cursor and retried through a different path. */
internal suspend fun publicFeedFetch(
    url: String, headers: Map<String, String>, body: JSONObject?
): String {
    if (body == null) return NativeWeb.text(url, headers = headers) { it == url }
    require(NativeFeedAction.entries.any { url == "$YT_WEB${it.path}?prettyPrint=false" })
    return withContext(Dispatchers.IO) {
        val connection = URI(url).toURL().openConnection() as HttpsURLConnection
        val socket = NativeConnection(connection, coroutineContext)
        try {
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.connectTimeout = 10000
            connection.readTimeout = 16000
            connection.requestMethod = "POST"
            connection.doOutput = true
            // Let Android negotiate transparent compression for this bounded JSON response.
            NativeWeb.headersFor(url, headers).filterKeys { !it.equals("Accept-Encoding", true) }
                .forEach { (key, value) -> connection.setRequestProperty(key, value) }
            connection.setRequestProperty("Content-Type", "application/json")
            val payload = body.toString().toByteArray(Charsets.UTF_8)
            connection.setFixedLengthStreamingMode(payload.size)
            ensureActive()
            connection.outputStream.use { it.write(payload) }
            val status = connection.responseCode
            if (status != 200) throw NativeHttpError(status)
            val limit = 4_000_000
            if (connection.contentLengthLong > limit) throw NativeLimit()
            val out = ByteArrayOutputStream(65536)
            connection.inputStream.use { input ->
                val buffer = ByteArray(16384)
                while (true) {
                    ensureActive()
                    val size = input.read(buffer)
                    if (size < 0) break
                    if (size == 0 || out.size() + size > limit) throw NativeLimit()
                    out.write(buffer, 0, size)
                }
            }
            out.toString("UTF-8").removePrefix("\uFEFF")
        } finally {
            socket.close()
        }
    }
}

/** A continuation can return unrelated elements alongside the requested batch. */
internal fun JSONObject.feedRows(target: String): JSONArray? {
    if (target.isBlank()) return null
    val result = JSONArray()
    var matched = false
    for (field in listOf("onResponseReceivedActions", "onResponseReceivedEndpoints", "onResponseReceivedCommands")) {
        for (item in optJSONArray(field).ytRows(32)) {
            val action = item.optJSONObject("appendContinuationItemsAction")
                ?: item.optJSONObject("reloadContinuationItemsCommand") ?: continue
            if (action.text("targetId") != target) continue
            val rows = action.optJSONArray("continuationItems") ?: continue
            matched = true
            for (row in rows.ytRows(400)) result.put(row)
        }
    }
    return result.takeIf { matched }
}
