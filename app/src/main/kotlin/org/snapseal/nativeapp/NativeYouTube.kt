package org.snapseal.nativeapp

import java.io.Reader
import java.net.URI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Read only public pages. A Music card identifying the same recording on
 * YouTube can lead to one additional watch page, never a player API. */
internal object NativeYouTube {
    private const val MAX_PAGE = 4_000_000
    private val hosts = setOf("youtube.com", "www.youtube.com", "m.youtube.com", "music.youtube.com")
    private val embeds = setOf("youtube-nocookie.com", "www.youtube-nocookie.com")
    private val shortLinks = setOf("youtu.be", "www.youtu.be")
    private val videoPath = Regex("""/(shorts|live|embed|v)/([A-Za-z0-9_-]{11})/?""")
    private val watchId = Regex("""[A-Za-z0-9_-]{11}""")

    internal data class Page(val id: String, val url: String)

    internal fun page(url: String): Page? {
        val uri = youtubeHttps(url) ?: return null
        val host = uri.host.lowercase()
        val parts = videoPath.matchEntire(uri.rawPath)?.groupValues
        val id = when {
            host in shortLinks -> uri.rawPath.removePrefix("/").removeSuffix("/")
            host in hosts && uri.rawPath == "/watch" -> uri.rawQuery.orEmpty().split('&')
                .singleOrNull { it.startsWith("v=") }?.substring(2)
            host in hosts || host in embeds && parts?.get(1) == "embed" -> parts?.get(2)
            else -> null
        } ?: return null
        if (!id.matches(watchId)) return null
        // Keep the user-facing page type, omitting referrals and tracking.
        val canonical = when {
            host in embeds -> "https://www.youtube-nocookie.com/embed/$id"
            host == "music.youtube.com" -> "https://music.youtube.com/watch?v=$id"
            parts?.get(1) == "shorts" -> "https://www.youtube.com/shorts/$id"
            else -> "https://www.youtube.com/watch?v=$id"
        }
        return Page(id, canonical)
    }

    fun supports(url: String): Boolean = page(url) != null

    internal enum class Purpose { DETAILS, PLAYBACK, SELECTOR, CHECK_ACCESS }
    private class Reading(val result: JSONObject? = null, val music: YouTubeMusicCard? = null)

    suspend fun extract(
        url: String, restricted: Boolean, onPreview: ((YouTubePreview) -> Unit)? = null
    ): JSONObject? = read(url, restricted, Purpose.PLAYBACK, onPreview)

    suspend fun resolve(
        url: String, restricted: Boolean, onPreview: ((YouTubePreview) -> Unit)?, offerPlayer: Boolean
    ): JSONObject? = read(url, restricted, if (offerPlayer) Purpose.SELECTOR else Purpose.PLAYBACK, onPreview)

    /** A queued selection may outlive the source or the user's current policy.
     * Recheck the public page without fetching recommendations or the media. */
    suspend fun checkAccess(url: String, restricted: Boolean) {
        read(url, restricted, Purpose.CHECK_ACCESS)
    }

    internal fun playable(data: JSONObject?): JSONObject? {
        if (data == null) return null
        if (data.optBoolean("has_drm")) throw ProtectedMedia()
        return data.takeIf { (it.optJSONArray("formats")?.length() ?: 0) > 0 }
    }

    suspend fun details(url: String, restricted: Boolean): JSONObject? =
        read(url, restricted, Purpose.DETAILS)

    internal suspend fun read(
        url: String, restricted: Boolean,
        fetch: suspend (String, Int, Map<String, String>, (String) -> Boolean) -> String
    ): JSONObject? = read(url, restricted, Purpose.DETAILS, fetch = fetch)

    internal suspend fun read(
        url: String, restricted: Boolean, purpose: Purpose, onPreview: ((YouTubePreview) -> Unit)? = null,
        fetch: (suspend (String, Int, Map<String, String>, (String) -> Boolean) -> String)? = null
    ): JSONObject? {
        val target = page(url) ?: return null
        val headers = buildMap {
            put("Accept", "text/html,application/xhtml+xml")
            if (restricted) put("YouTube-Restrict", "Strict")
        }
        suspend fun load(track: YouTubeMusicCard? = null): Reading {
            val address = track?.watch ?: target.url
            val allow: (String) -> Boolean = { next ->
                val redirect = page(next)
                if (redirect?.id == target.id && (track == null || next == address)) true
                else {
                    if (purpose != Purpose.DETAILS)
                        youtubeRedirectRestriction(next)?.let { throw YouTubeAccessDenied(it) }
                    false
                }
            }
            fun parse(reader: Reader) = readPage(target, reader, restricted, purpose, onPreview, track)
            if (fetch == null) return NativeWeb.document(address, MAX_PAGE, headers, allow, ::parse)
            val html = fetch(address, MAX_PAGE, headers, allow)
            if (html.length !in 1..MAX_PAGE) return Reading()
            return withContext(Dispatchers.Default) { parse(html.reader()) }
        }
        val first = load()
        return if (first.music == null) first.result else load(first.music).result
    }

    fun inspect(page: String, html: String): JSONObject? {
        if (html.length !in 1..MAX_PAGE) return null
        val target = this.page(page) ?: return null
        return parseDocument(target, html.reader(), false, Purpose.DETAILS)
    }

    /** Selected public page data only. No execution or generic page traversal. */
    internal fun initialData(html: String): JSONObject? {
        if (html.length !in 1..MAX_PAGE || "ytInitialData" !in html) return null
        return NativeYouTubeDocument(html).use { it.initialData() }
    }

    internal fun parseDocument(
        target: Page, reader: Reader, restricted: Boolean, purpose: Purpose,
        onPreview: ((YouTubePreview) -> Unit)? = null
    ): JSONObject? = readPage(target, reader, restricted, purpose, onPreview, null).result

    private fun readPage(
        target: Page, reader: Reader, restricted: Boolean, purpose: Purpose,
        onPreview: ((YouTubePreview) -> Unit)?, track: YouTubeMusicCard?
    ): Reading {
        return NativeYouTubeDocument(reader).use { source ->
            val response = source.player()
            if (response == null) {
                val document = source.card ?: return Reading()
                if (purpose == Purpose.DETAILS) return Reading(youtubePublicCard(target, document, restricted))
                if (restricted) youtubePublicCard(target, document, true, checkOnly = true)
                return Reading(music = if (track == null) youtubeMusicCard(target, document, restricted) else null)
            }
            Reading(readPlayer(target, response, restricted, purpose, onPreview, track) {
                // A Shorts feed can be much larger than its selected player. Keep
                // data already read, but avoid fetching the next videos for a file.
                val short = target.url.startsWith("https://www.youtube.com/shorts/")
                source.initialData(readAhead = purpose == Purpose.DETAILS || !short)
            })
        }
    }

    private inline fun readPlayer(
        target: Page, response: JSONObject, restricted: Boolean, purpose: Purpose,
        noinline onPreview: ((YouTubePreview) -> Unit)?, track: YouTubeMusicCard?, data: () -> JSONObject?
    ): JSONObject? {
        val details = response.optJSONObject("videoDetails")
        val id = details?.text("videoId").orEmpty()
        if (id.isNotEmpty() && id != target.id) return null
        val micro = response.ytAt("microformat", "playerMicroformatRenderer") ?: JSONObject()
        val status = response.optJSONObject("playabilityStatus")
        // A rejection may be the entire player response, with no videoDetails.
        youtubeDenial(details, micro, status, restricted)?.let { reason ->
            if (purpose != Purpose.DETAILS) throw YouTubeAccessDenied(reason)
            return null
        }
        val streams = response.optJSONObject("streamingData")
        val protected = response.ytProtected() || status?.ytProtected() == true || streams?.ytProtected() == true ||
            details?.ytProtected() == true || micro.ytProtected()
        val result = youtubePlaybackHeader(details ?: JSONObject(), micro)
        if (!protected && track != null && !track.matches(details, micro, result)) return null
        val confirmed = details != null && id == target.id && status?.text("status") == "OK" &&
            !details.optBoolean("isUpcoming")
        if (onPreview != null && (purpose == Purpose.PLAYBACK || purpose == Purpose.SELECTOR) &&
            confirmed && !protected && streams != null && !result.optBoolean("is_live") &&
            details?.optBoolean("isLiveContent") != true) {
            youtubePreview(streams, result.optLong("duration"))?.let(onPreview)
        }
        if (protected) result.put("has_drm", true).put("formats", JSONArray())
        else youtubeFormats(result, streams)
        if (details?.optBoolean("isUpcoming") == true) result.put("formats", JSONArray())
        // A quality descriptor is not a media URL. Don't spend time decoding
        // unrelated page data when a playback request has no usable format.
        if (purpose != Purpose.DETAILS && playable(result) == null) {
            if (purpose == Purpose.SELECTOR && confirmed && streams?.youtubeHasTracks() == true)
                throw PublicPlayers(listOf(track?.watch ?: target.url))
            return null
        }
        if (purpose == Purpose.CHECK_ACCESS) return null
        if (details == null || id != target.id || status == null || status.text("status") != "OK" && !protected)
            return null
        val extra = data()?.takeIf {
            val relatedTo = it.ytAt("currentVideoEndpoint", "watchEndpoint")?.text("videoId")
            relatedTo.isNullOrEmpty() || relatedTo == target.id
        }
        return youtubeMetadata(target, response, details, micro, extra, result, restricted = restricted)
    }
}

private val credentialNames = setOf("access_token", "id_token", "refresh_token", "password", "cookie",
    "authorization", "sessionid", "api_key", "jwt")

internal fun youtubeHttps(raw: String): URI? {
    if (raw.length !in 10..8192 || !raw.startsWith("https://", true) ||
        raw.any { it.isISOControl() || it.isWhitespace() || it == '\\' }) return null
    val uri = try { URI(raw) } catch (_: java.net.URISyntaxException) { return null }
    if (uri.host.isNullOrEmpty() || uri.userInfo != null || uri.port !in setOf(-1, 443)) return null
    if (uri.query.orEmpty().split('&', ';').any { it.substringBefore('=').lowercase() in credentialNames })
        return null
    return uri
}

internal fun JSONObject.ytAt(vararg names: String): JSONObject? {
    var current = this
    for (key in names) current = current.optJSONObject(key) ?: return null
    return current
}

internal fun JSONArray?.ytRows(limit: Int): Sequence<JSONObject> {
    if (this == null) return emptySequence()
    return (0 until minOf(length(), limit)).asSequence().mapNotNull { optJSONObject(it) }
}
