package org.snapseal.nativeapp

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Public article -> declared player -> one existing provider. The outer post URL remains the
 * shareable identity. No recursive resolver or arbitrary iframe navigation. */
internal object NativeEmbed {
    fun supports(url: String): Boolean = embedArticle(url) != null

    suspend fun extract(url: String, restricted: Boolean = false,
                        showsPlayers: (List<String>) -> Unit = {}): JSONObject? {
        val document = article(url, keepPublicVidio = true) ?: return null
        val data = resolve(document, restricted, showsPlayers) ?: return null
        return document.checkedStudioPreview(data)
    }

    internal suspend fun article(
        url: String, keepPublicVidio: Boolean = false,
        fetch: suspend (String, Int, Map<String, String>, (String) -> Boolean) -> String = NativeWeb::text
    ): EmbeddedPage? {
        val page = embedArticle(url) ?: return null
        if (page.domain == NativeMusical.DOMAIN) return NativeMusical.article(page)
        if (page.domain == "vidio.com") return NativeEmbedVidio.read(page, keepPublicVidio, fetch)
        val html = try {
            fetch(page.url, 4_000_000, mapOf("Accept" to "text/html,application/xhtml+xml",
                "Accept-Language" to "es,en;q=0.8"), page::accepts)
        } catch (error: NativeHttpError) {
            if (page.domain !in regionalVideoSites && page.domain !in pressHosts) throw error
            when (error.status) {
                401, 403, 451 -> throw ProtectedMedia()
                404, 410 -> return null
                else -> throw error
            }
        }
        return withContext(Dispatchers.Default) { embeddedPage(page, html, keepPublicVidio) }
    }

    internal fun inspect(url: String, html: String): EmbeddedPage? =
        embedArticle(url)?.let { embeddedPage(it, html, keepPublicVidio = false) }

    internal suspend fun resolve(
        document: EmbeddedPage,
        restricted: Boolean,
        showsPlayers: (List<String>) -> Unit = {},
        read: suspend (EmbedTarget, Boolean) -> JSONObject? = ::player
    ): JSONObject? {
        val studio = document.studio
        if (studio != null && !studio.matches(document)) return null
        if (document.page.domain == "vidio.com") {
            val data = NativeEmbedVidio.reply(document) ?: return null
            if (data.getJSONArray("formats").length() > 0) return data
            currentCoroutineContext().ensureActive()
            showsPlayers(listOf(data.getString("official_player")))
            return null
        }
        if (document.page.domain in regionalVideoSites) {
            document.direct?.let { return document.page.checkedRegionalFile(it) }
            if (!document.confirmedRegionalPlayer()) return null
            currentCoroutineContext().ensureActive()
            showsPlayers(listOf(document.officialPlayer))
            return null
        }
        document.direct?.let { return it }
        if (document.players.size !in 1..8) return null
        val entries = linkedMapOf<Int, JSONObject>()
        val available = mutableListOf<String>()
        for ((index, frame) in document.players.withIndex()) {
            currentCoroutineContext().ensureActive()
            val youtube = frame.service == EmbedService.YOUTUBE
            val singlePlayer = youtube || frame.service == EmbedService.REGIONAL
            if (singlePlayer && embedTarget(frame.url) != frame) continue
            val response = try {
                read(frame, restricted)
            } catch (offer: PublicPlayers) {
                if (!singlePlayer) throw offer
                if (offer.links == listOf(frame.url))
                    available.add(if (studio?.clipped == true) document.page.url else frame.url)
                continue
            } ?: continue
            val broadcast = frame.service == EmbedService.BROADCAST
            val data = when (frame.service) {
                EmbedService.REGIONAL -> embedArticle(frame.url)?.checkedRegionalFile(response) ?: continue
                EmbedService.BROADCAST -> NativeBroadcast.verified(frame.url, response) ?: continue
                EmbedService.VIDIO -> NativeEmbedVidio.verified(frame, response) ?: continue
                else -> response
            }
            socialGuard(data)
            if (youtube && document.page.domain in pressHosts) {
                if (data.text("extractor") != "youtube" || data.text("id") != frame.key ||
                    embedTarget(data.text("webpage_url")) != frame || data.text("title").isBlank() ||
                    data.has("entries") || data.optJSONArray("formats").items().isEmpty()) continue
                data.identifyManualPlayer("native-manual-" + manifestId("youtube", frame.key))
            }
            val rows = data.optJSONArray("entries").items().ifEmpty { listOf(data) }
            for (row in rows) {
                socialGuard(row)
                for (format in row.optJSONArray("formats").items()) socialGuard(format)
            }
            if (studio != null) {
                if (!studio.labels(document, data)) continue
                // Respect the publisher's excerpt boundaries. Only the project
                // page plays that segment, never offer the whole file for it.
                if (studio.clipped) {
                    available.add(document.page.url)
                    continue
                }
            }
            if (rows.none { it.optJSONArray("formats").items().isNotEmpty() }) {
                // A provider returning null may have denied access. Only a checked public page
                // that returned metadata but no usable stream can be offered as a browser link.
                if (data.optJSONArray("formats")?.length() == 0)
                    available.add(if (broadcast) data.text("official_player") else frame.url)
                continue
            }
            if (document.players.size == 1) {
                if (document.manualId.isNotBlank()) {
                    val inner = data.manualEmbedId()
                    val id = if (frame.service == EmbedService.JOY && inner != null)
                        "native-manual-" + manifestId(document.manualId, inner) else document.manualId
                    data.identifyManualPlayer(id)
                    if (data.text("title").isBlank()) data.put("title", document.title)
                    if (data.text("thumbnail").isBlank()) data.put("thumbnail", document.poster)
                }
                return data.put("webpage_url", document.page.url)
            }
            // Avoid assigning the wrong position to a nested playlist inside a multi-player page.
            if (data.has("entries")) continue
            entries[index + 1] = data
        }
        if (entries.isEmpty() && available.isNotEmpty()) {
            currentCoroutineContext().ensureActive()
            showsPlayers(available.toList())
        }
        return embedAlbum(document.page.url, document.title, document.players.size, entries)
    }

    /** One explicitly linked publication with the same title. Do not resolve further
     * frames or aliases. This request allows only the original, exact HTTPS address. */
    internal suspend fun joyArticle(
        target: EmbedTarget,
        read: suspend (String, (String) -> Boolean) -> String = { url, allow ->
            NativeWeb.text(url, headers = mapOf("Accept" to "text/html,application/xhtml+xml"), allow = allow)
        }
    ): JSONObject? {
        if (target.service != EmbedService.JOY) return null
        val page = embedArticle(target.url) ?: return null
        if (page.domain != "joymovies.com" || page.key != target.key ||
            !joyPath.matches(java.net.URI(page.url).path)) return null
        val html = read(page.url) { it == page.url }
        return withContext(Dispatchers.Default) {
            embeddedPage(page, html, false)?.direct?.takeIf { it.manualEmbedId() != null }
        }
    }

    internal suspend fun musicPlayer(
        target: EmbedTarget, read: suspend (String) -> JSONObject? = NativeMusic::extract
    ): JSONObject? {
        if (target.service != EmbedService.MUSIC || target != embedTarget(target.url)) return null
        val result = read(target.url) ?: return null
        if (result.text("extractor") != "NativeMusic" || target != embedTarget(result.text("webpage_url"))) return null
        result.identifyManualPlayer("native-manual-" + manifestId("music", target.key))
        return result
    }

    private suspend fun player(target: EmbedTarget, restricted: Boolean): JSONObject? = when (target.service) {
        EmbedService.JOY -> joyArticle(target)
        EmbedService.YOUTUBE -> NativeYouTube.resolve(target.url, restricted, null, offerPlayer = true)
        EmbedService.SOCIAL -> NativeSocial.extract(target.url, restricted)
        EmbedService.THREADS -> ThreadMedia.embedded(target)
        EmbedService.MUSIC -> musicPlayer(target)
        EmbedService.MUSICAL -> NativeMusical.player(target)
        EmbedService.BROADCAST -> NativeBroadcast.details(target.url)
        EmbedService.DAILY, EmbedService.PEER, EmbedService.ARCHIVE -> NativeProviders.extract(target.url)
        EmbedService.VIDIO -> article(target.url, keepPublicVidio = true)?.let(NativeEmbedVidio::reply)
        EmbedService.REGIONAL -> regionalPlayer(target)
    }
}
