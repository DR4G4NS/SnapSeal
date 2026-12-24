package org.snapseal.nativeapp

import java.net.URI
import java.net.URL
import java.net.URLDecoder
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.ensureActive
import org.json.JSONObject

internal const val SEARCH_PATH = "/youtubei/v1/search"
internal const val SEARCH_AGENT = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
private val version = Regex(""""INNERTUBE_CLIENT_VERSION"\s*:\s*"([A-Za-z0-9._-]{1,64})"""")

internal fun publicSearchVersion(html: String) = version.find(html)?.groupValues?.get(1).orEmpty()

/** Accept only an equivalent canonical spelling of the same public GET. Do not
 * transfer searches or continuation tokens to login, verification or ad pages. */
internal fun equivalentSearch(original: String, location: String?): String? {
    if (location.isNullOrBlank() || location.length > 4096) return null
    return runCatching {
        val initial = URI(original)
        val next = initial.resolve(location)
        if (initial.scheme != "https" || initial.host !in setOf("www.youtube.com", "music.youtube.com") ||
            next.scheme != initial.scheme || next.rawAuthority != initial.rawAuthority ||
            next.rawFragment != null || next.userInfo != null || next.port != -1 ||
            next.rawPath != initial.rawPath || next.rawPath !in setOf("/results", "/search")) return null
        fun values(query: String) = query.split('&').map {
            it.substringBefore('=') to URLDecoder.decode(it.substringAfter('=', ""), "UTF-8")
        }.sortedBy { it.first }
        val given = values(initial.rawQuery ?: return null)
        val found = values(next.rawQuery ?: return null)
        next.toASCIIString().takeIf { it != original && found == given }
    }.getOrNull()
}

/** Coarse labels for failed searches. A Location header can contain the full query.
 * Never preserve it or follow a login, challenge, consent or tracking URL. */
internal enum class SearchRedirect { UNKNOWN, VERIFICATION, SAME_PAGE, PARAMETERS, PAGE, EXTERNAL }

internal fun searchRedirect(page: String, location: String?): SearchRedirect {
    if (location.isNullOrBlank() || location.length > 4096) return SearchRedirect.UNKNOWN
    val expected = URI(page)
    val target = try { expected.resolve(location) } catch (_: IllegalArgumentException) { return SearchRedirect.UNKNOWN }
    val host = target.host?.lowercase() ?: return SearchRedirect.UNKNOWN
    val controlled = listOf("youtube.com", "google.com").any { host == it || host.endsWith(".$it") }
    return when {
        controlled && (host.startsWith("accounts.") || host.startsWith("consent.") ||
            target.path.orEmpty().substringBefore('?').trim('/').substringBefore('/') in
                setOf("sorry", "signin", "verify", "captcha", "consent")) -> SearchRedirect.VERIFICATION
        target.scheme != expected.scheme || target.rawAuthority != expected.rawAuthority -> SearchRedirect.EXTERNAL
        target.rawPath != expected.rawPath -> SearchRedirect.PAGE
        target == expected -> SearchRedirect.SAME_PAGE
        else -> SearchRedirect.PARAMETERS
    }
}

/** Only the two fixed public origins receive searches and cursors. No authentication or cookie imports. */
internal enum class PublicSearch(private val origin: String) {
    VIDEOS("https://www.youtube.com"),
    MUSIC("https://music.youtube.com");

    suspend fun fetch(page: String, language: String, restricted: Boolean, body: JSONObject? = null): String {
        return request(page, language, restricted, body, body == null)
    }

    private suspend fun request(
        page: String, language: String, restricted: Boolean, body: JSONObject?, canonical: Boolean
    ): String {
        require(page.startsWith("$origin/"))
        val target = if (body == null) page else "$origin$SEARCH_PATH?prettyPrint=false"
        val connection = URL(target).openConnection() as HttpsURLConnection
        val socket = NativeConnection(connection, kotlin.coroutines.coroutineContext)
        try {
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.connectTimeout = 10000
            connection.readTimeout = 12000
            connection.setRequestProperty("Accept-Language", language)
            connection.setRequestProperty("User-Agent", SEARCH_AGENT)
            if (restricted) connection.setRequestProperty("YouTube-Restrict", "Strict")
            if (body != null) {
                connection.requestMethod = "POST"
                connection.doOutput = true
                connection.setRequestProperty("Origin", origin)
                connection.setRequestProperty("Referer", page)
                connection.setRequestProperty("Content-Type", "application/json")
                connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            }
            val status = connection.responseCode
            if (canonical && status in setOf(301, 302, 303, 307, 308)) {
                val next = equivalentSearch(page, connection.getHeaderField("Location"))
                if (next != null) {
                    socket.close()
                    return request(next, language, restricted, null, false)
                }
            }
            if (status != 200) throw NativeHttpError(status,
                if (status in 300..399) searchRedirect(page, connection.getHeaderField("Location")) else null)
            return connection.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                val content = StringBuilder()
                val buffer = CharArray(16384)
                while (true) {
                    kotlin.coroutines.coroutineContext.ensureActive()
                    val got = reader.read(buffer)
                    if (got < 0) break
                    check(content.length + got <= 4_000_000) { "Respuesta demasiado grande." }
                    content.append(buffer, 0, got)
                }
                content.toString()
            }
        } finally { socket.close() }
    }
}
