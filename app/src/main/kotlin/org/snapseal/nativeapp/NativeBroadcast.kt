package org.snapseal.nativeapp

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.jsoup.Jsoup

/** Read the requested public page once. No login retries, alternate API
 * clients, or player requests are made when a site only offers an embed. */
internal object NativeBroadcast {
    private const val LIMIT = 3_000_000

    fun supports(url: String): Boolean = broadcastRoute(url) != null

    /** Normalize a route only. A browser suggestion also requires a matching verified page. */
    fun officialPlayer(url: String): String? = broadcastRoute(url)?.official

    suspend fun extract(url: String): JSONObject? = downloadable(verified(url, details(url)))

    /** A missing document, error response or another publication is not a player-only result.
     * Both embedded and pasted links consume the same checked response, without another request. */
    internal fun verified(url: String, page: JSONObject?): JSONObject? {
        if (page == null) return null
        val route = broadcastRoute(url) ?: return null
        if (page.text("id") != route.id || page.text("extractor") != route.kind.provider ||
            page.text("webpage_url") != route.official || page.text("official_player") != route.official ||
            page.text("title").isBlank()) return null
        socialGuard(page)
        val formats = page.optJSONArray("formats") ?: return null
        if (formats.length() > 0 && (route.embedded ||
            route.kind == BroadcastKind.TWITCH_CHANNEL || page.optBoolean("is_live"))) return null
        for (i in 0 until formats.length()) {
            val format = formats.optJSONObject(i) ?: return null
            socialGuard(format)
            val asset = route.rendition(format.text("url")) ?: return null
            if (format.text("protocol") != asset.protocol || format.text("ext") != asset.ext ||
                format.text("format_id") != asset.id) return null
        }
        return page
    }

    internal fun downloadable(page: JSONObject?): JSONObject? =
        page?.takeIf { (it.optJSONArray("formats")?.length() ?: 0) > 0 }

    suspend fun details(url: String, pictures: PostPictures? = null): JSONObject? = read(url, pictures, NativeWeb::text)

    internal suspend fun read(
        url: String, pictures: PostPictures? = null,
        fetch: suspend (String, Int, Map<String, String>, (String) -> Boolean) -> String
    ): JSONObject? {
        val route = broadcastRoute(url) ?: return null
        val headers = mapOf("Accept" to "text/html,application/xhtml+xml", "Accept-Language" to "es,en;q=0.8")
        val html = try {
            fetch(route.page, LIMIT, headers, route::redirect)
        } catch (failure: NativeHttpError) {
            when (failure.status) {
                401, 403, 451 -> throw ProtectedMedia()
                404, 410 -> return null
                else -> throw failure
            }
        }
        return withContext(Dispatchers.Default) { inspect(url, html, pictures) }
    }

    internal fun inspect(url: String, html: String, pictures: PostPictures? = null): JSONObject? {
        if (html.length !in 1..LIMIT || '<' !in html) return null
        val route = broadcastRoute(url) ?: return null
        val document = Jsoup.parse(html, route.page)
        return NativeBroadcastPage(route, document).details(pictures)
    }
}
