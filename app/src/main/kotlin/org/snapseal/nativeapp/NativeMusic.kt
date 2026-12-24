package org.snapseal.nativeapp

import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject
import org.jsoup.Jsoup

/** Only the public document and the media it explicitly associates with the
 * selected recording. No account flow, script execution or API credentials.
 */
internal object NativeMusic {
    private const val LIMIT = 4_000_000
    private val htmlHeaders = mapOf("Accept" to "text/html,application/xhtml+xml",
        "Accept-Language" to "es,en;q=0.8")

    /** Request the public document that carries ordered noscript results and
     * track metadata. No retry with another agent on denial or missing data.
     */
    internal fun pageHeaders(site: MusicSite) = if (site == MusicSite.SOUND)
        htmlHeaders + ("User-Agent" to SEARCH_AGENT) else htmlHeaders

    fun supports(url: String): Boolean = musicPageLink(url) != null

    /** A provider denial must reach Engine. Returning null here would allow
     * compatibility mode to make another request after an explicit refusal.
     */
    internal suspend fun <T> available(read: suspend () -> T?): T? = try {
        read()
    } catch (error: NativeHttpError) {
        if (error.status != 404 && error.status != 410) throw error
        null
    } catch (_: JSONException) { null }

    private suspend fun page(
        link: MusicLink,
        fetch: suspend (String, Int, Map<String, String>, (String) -> Boolean) -> String = NativeWeb::text
    ): MusicDocument? {
        var destination = link
        val html = fetch(link.url, LIMIT, pageHeaders(link.site)) { url ->
            val next = musicPageLink(url)
            if (next == null) PageMedia.checkRedirect(url)
            if (next != null && !(next.site == MusicSite.SOUND && URI(url).host.equals("w.soundcloud.com", true)) &&
                (destination.matches(next) ||
                destination.short && next.site == MusicSite.SOUND && !next.short)) {
                destination = next
                true
            } else false
        }
        return withContext(Dispatchers.Default) { document(destination.url, html) }
    }

    suspend fun extract(url: String): JSONObject? = resolve(url, offerPlayer = false)

    /** A confirmed first-party player is an option only for a direct inspection.
     * An embed, queued transfer or failed MP3 probe never becomes a player offer. */
    internal suspend fun resolve(
        url: String, offerPlayer: Boolean,
        fetch: suspend (String, Int, Map<String, String>, (String) -> Boolean) -> String = NativeWeb::text,
        inspect: suspend (MusicRecording) -> MusicMp3? = ::inspectMusicMp3
    ): JSONObject? = available {
        val link = musicPageLink(url)?.takeUnless { it.collection } ?: return@available null
        val document = page(link, fetch) ?: return@available null
        if (document.link.site == MusicSite.SOUND) {
            if (document.link.collection) return@available null
            val table = withContext(Dispatchers.Default) { document.soundTable(offerPlayer) }
            return@available table?.resolve(inspect)
        }
        val recording = withContext(Dispatchers.Default) { document.recording() } ?: return@available null
        val sample = if (recording.verifyMp3) inspect(recording) ?: return@available null else null
        recording.json(sample)
    }

    internal fun searchDestination(url: String, query: String): Boolean {
        val uri = URI(publicAsset(url) ?: return false)
        if (uri.host.lowercase() !in setOf("soundcloud.com", "www.soundcloud.com", "m.soundcloud.com") ||
            uri.port !in setOf(-1, 443) || uri.rawPath !in setOf("/search/sounds", "/search/sounds/")) return false
        val parameter = uri.rawQuery ?: return false
        if (!parameter.startsWith("q=") || '&' in parameter || ';' in parameter) return false
        return runCatching { URLDecoder.decode(parameter.drop(2), "UTF-8") }.getOrNull() == query
    }

    suspend fun search(query: String, page: Int, count: Int): List<Clip>? = available {
        val search = query.trim().take(240)
        if (search.isBlank() || page !in 0..99 || count !in 1..50) return@available null
        val address = "https://soundcloud.com/search/sounds?q=" + URLEncoder.encode(search, "UTF-8")
        val html = NativeWeb.text(address, LIMIT, pageHeaders(MusicSite.SOUND)) { url ->
            searchDestination(url, search)
        }
        withContext(Dispatchers.Default) { searchResults(html, page, count) }
    }

    suspend fun collection(url: String, from: Int, count: Int): CollectionPage? = available {
        if (from !in 1..100_000 || count !in 1..250) return@available null
        val link = musicPageLink(url)?.takeIf { it.collection || it.short } ?: return@available null
        val document = page(link) ?: return@available null
        withContext(Dispatchers.Default) { document.collection(from, count) }
    }

    internal fun document(url: String, html: String): MusicDocument? {
        val link = musicPageLink(url)?.takeUnless { it.short } ?: return null
        if (html.length !in 1..LIMIT || '<' !in html) return null
        return MusicDocument(link, Jsoup.parse(html, link.url)).takeIf { it.readable() }
    }

    internal fun searchResults(html: String, page: Int, count: Int): List<Clip>? {
        if (html.length !in 1..LIMIT || page !in 0..99 || count !in 1..50) return null
        return publicSoundResults(Jsoup.parse(html, "https://soundcloud.com/search/sounds"), page, count)
    }
}
