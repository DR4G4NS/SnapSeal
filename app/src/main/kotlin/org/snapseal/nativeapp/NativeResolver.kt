package org.snapseal.nativeapp

import java.net.URI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal class PublicPlayers(val links: List<String>) :
    IllegalStateException("La página ofrece un reproductor sin archivos de descarga.")

private fun List<String>.playersOnly(): Media? {
    val players = mapNotNull(::rememberedUrl).distinct().take(8)
    if (players.isNotEmpty()) throw PublicPlayers(players)
    return null
}

/** One independent resolver chain. It never starts an external process. */
internal class NativeResolver(
    private val convert: Boolean, private val restricted: Boolean,
    private val onPreview: ((YouTubePreview) -> Unit)? = null,
    private val manifests: NativeManifests = NativeManifests(),
    private val inspection: PageMedia.Inspection? = null
) {
    suspend fun extract(url: String, index: Int = 0, key: String = ""): Media? = withContext(Dispatchers.IO) {
        val link = publicAsset(url) ?: return@withContext null
        if (index < 0 || index > 100000) return@withContext null
        val uri = URI(link)
        when {
            mediaUrl(link) != null -> {
                if (index > 1) return@withContext null
                direct(link, PageSource("native-file", link, suggestedName(link), "", ""))
            }
            Spotlight.id(link) != null -> {
                if (index != 0) return@withContext null
                val source = PageMedia.sources(link).singleOrNull() ?: return@withContext null
                Spotlight.metadata(link, source, source.movieLength(), convert)
            }
            ThreadMedia.belongsToSite(uri) -> {
                if (!ThreadMedia.isPost(uri)) return@withContext null
                val pictures = if (index == 0) PostPictures() else null
                val entries = PageMedia.sources(link, pictures)
                val result = ThreadMedia.carousel(entries, link, index, convert)
                    ?: if (index == 0) entries.firstOrNull()?.let { direct(link, it) } else null
                pictures?.attach(result) ?: result
            }
            NativeYouTube.supports(link) -> NativeYouTube.resolve(link, restricted, onPreview,
                offerPlayer = index == 0 && key.isBlank())
                ?.let { normalize(link, it, "native-youtube", index) }
            youtubeRequest(link) -> null
            NativeMature.name(uri.host) != null -> NativeMature.extract(link)
                ?.let { normalize(link, it, "native-web", index) }
            NativeMusic.supports(link) -> NativeMusic.resolve(link, offerPlayer = index == 0 && key.isBlank())
                ?.let { normalize(link, it, "native-music", index) }
            NativeSocial.supports(link) -> {
                val pictures = if (index == 0) PostPictures() else null
                val result = NativeSocial.extract(link, restricted, pictures)?.let { doc ->
                    val route = socialSelection(link, doc, key) ?: return@withContext null
                    normalize(link, doc, route, index)
                }
                if (key.isNotEmpty()) result else pictures?.attach(result) ?: result
            }
            NativeBroadcast.supports(link) -> if (index <= 1) {
                val pictures = if (index == 0) PostPictures() else null
                val info = NativeBroadcast.details(link, pictures)
                if (pictures?.hasImages == true && NativeBroadcast.downloadable(info) == null)
                    pictures.attach(null)
                else {
                    val result = broadcast(link, index, info)
                    pictures?.attach(result) ?: result
                }
            } else null
            NativeEmbed.supports(link) -> {
                var players = emptyList<String>()
                NativeEmbed.extract(link, restricted) { players = it }
                    ?.archiveSelection(key, index)
                    ?.let { doc ->
                        normalize(link, doc, "native-embed", index)?.checkedEmbeddedPlayers(doc, restricted)
                    } ?: players.playersOnly()
            }
            else -> {
                val api = NativeProviders.extract(link)
                if (api != null) return@withContext api.archiveSelection(key, index)
                    ?.let { normalize(link, it, "native-public", index) }
                if (key.startsWith("native-archive-")) return@withContext null
                if (rememberedUrl(link) == null || NativeProviders.skipGeneric(uri)) return@withContext null
                val sources = inspection?.sources(link) ?: PageMedia.sources(link)
                declaredPage(link, sources, key, index)
            }
        }
    }

    internal suspend fun broadcast(page: String, index: Int, details: JSONObject?): Media? {
        val verified = NativeBroadcast.verified(page, details) ?: return null
        if (verified.getJSONArray("formats").length() == 0)
            return listOf(verified.getString("official_player")).playersOnly()
        return normalize(page, verified, "native-broadcast", index)
    }

    internal suspend fun declaredPage(
        page: String, pages: List<PageSource>, key: String = "", index: Int = 0,
        html: NativeHtml = NativeHtml()
    ): Media? {
        if (key.startsWith("native-html-") || key.isBlank() && pages.firstOrNull()?.html != null)
            return html.resolve(this, page, pages, key, index)
        val item = pages.firstOrNull { key.isBlank() || it.key == key } ?: return null
        if (item.wix.isEmpty()) return direct(page, item)
        if (index !in 0..1) return null
        return normalize(page, item.wixMetadata(page), item.key, index)
    }

    private suspend fun direct(page: String, item: PageSource): Media? {
        val path = URI(item.url).path.orEmpty().lowercase()
        val title = item.title.ifBlank { suggestedName(page) }
        val document = JSONObject().put("title", title).put("thumbnail", item.image)
            .put("uploader", item.author).put("duration", item.seconds)
        var tag: String? = null
        val row = JSONObject().put("format_id", "native-file").put("url", item.url)
        when {
            path.endsWith(".m3u8") -> row.put("protocol", "m3u8_native").put("ext", "mp4")
            path.endsWith(".mpd") -> row.put("protocol", "dash").put("ext", "mp4")
            else -> {
                val probe = NativeFile().probe(Source(item.url, emptyMap(), "https"))
                row.put("protocol", "https").put("ext", probe.kind.ext)
                    .put("height", item.height).put("filesize", probe.length)
                tag = probe.rangeTag
                if (probe.kind.audio) row.put("vcodec", "none")
            }
        }
        document.put("formats", JSONArray().put(row))
        val media = normalize(page, document, item.key, 0) ?: return null
        if (tag == null) return media
        return media.copy(nativeStreams = media.nativeStreams.mapValues { (_, track) ->
            if (track.source.url == item.url && track.direct) track.copy(rangeTag = tag) else track
        })
    }

    internal suspend fun normalize(page: String, doc: JSONObject, key: String, index: Int): Media? {
        if (doc.optBoolean("has_drm")) throw ProtectedMedia()
        if (restricted && youtubeRequest(page) && doc.optInt("age_limit") >= 18)
            throw YouTubeAccessDenied(YouTubeRestriction.RESTRICTED)
        val rows = doc.optJSONArray("entries").items().ifEmpty { listOf(doc) }
        var muxedVod = false
        for ((n, entry) in rows.withIndex()) {
            if (entry.optBoolean("has_drm")) continue
            if (index > 0 && rows.size > 1 && entry.optInt("playlist_index", n + 1) != index) continue
            val options = entry.optJSONArray("formats").items()
            if (options.isEmpty()) continue
            val verifyMuxed = key == "native-youtube" && rows.size == 1 && options.size == 1 &&
                !entry.optBoolean("is_live") && entry.text("live_status") !in setOf("is_live", "is_upcoming") &&
                options.single().text("protocol") == "m3u8_native"
            val expanded = manifests.expand(options, inspectTimeline = entry.optInt("duration") <= 0 &&
                !entry.optBoolean("is_live") && entry.text("live_status").isEmpty(),
                confirmMuxed = verifyMuxed, restricted = restricted)
            muxedVod = verifyMuxed && expanded.declaresMuxedHls() &&
                expanded.all { it.has("is_live") && !it.optBoolean("is_live", true) && it.optDouble("duration") > 0 }
            val available = if (entry.optBoolean("is_live") || entry.text("live_status") == "is_live") {
                expanded
            } else {
                // A live alternate must never turn a finished file into a live-only entry
                // or become a candidate for an offline transfer.
                val finished = expanded.filterNot { it.optBoolean("is_live") }
                if (finished.isEmpty() && expanded.isNotEmpty()) entry.put("is_live", true)
                finished.ifEmpty { expanded }
            }
            if (entry.optInt("duration") == 0) {
                val seconds = available.maxOfOrNull { it.optInt("duration") } ?: 0
                if (seconds > 0) entry.put("duration", seconds)
            }
            val result = JSONArray(available)
            if (result.length() == 0 && rows.size == 1) return null
            entry.put("formats", result)
        }
        // An article may carry several players with identical quality labels. Persist the
        // publication identity so a refreshed job cannot move to another player at that index.
        val players = if (key == "native-embed" || key == "native-public" || key == "native-html") rows.mapNotNull { item ->
            val route = item.manualEmbedId()
                ?: item.text("id").takeIf { item.text("extractor") in setOf("NativeWix", "NativeArchive", "NativeHtml") }
                ?: return@mapNotNull null
            item.optInt("playlist_index") to route
        }.toMap() else emptyMap()
        val result = Metadata.post(doc, page, convert, index).routed(key, players)
        return if (muxedVod) result.copy(muxedHlsVod = true) else result
    }
}

/** An outer article has its own origin and route even when the media
 * came from a YouTube frame. Bind the provider by publication index, never
 * by the order of filtered rows or a substring of the page URL. */
internal suspend fun Media.checkedEmbeddedPlayers(
    document: JSONObject, restricted: Boolean,
    probe: suspend (Source, String) -> NativeProbe = ::probePublicVideo
): Media {
    val entries = document.optJSONArray("entries")
    if (entries == null) return if (document.text("extractor") == "youtube")
        checkedNativePage(restricted, probe) else this
    val players = buildSet {
        for (position in 0 until entries.length()) {
            val row = entries.optJSONObject(position) ?: continue
            if (row.text("extractor") != "youtube") continue
            val index = row.optInt("playlist_index").takeIf { it > 0 }
                ?: clip.itemIndex.takeIf { entries.length() == 1 && it > 0 } ?: (position + 1)
            add(index)
        }
    }
    if (players.isEmpty()) return this
    suspend fun check(item: Media) =
        if (item.clip.itemIndex in players) item.checkedNativePage(restricted, probe) else item
    if (parts.isEmpty()) return check(this)
    val checked = parts.map { check(it) }
    return checked.first().copy(parts = checked)
}

private fun Media.routed(key: String, players: Map<Int, String>): Media {
    val route = players[clip.itemIndex] ?: key
    return copy(
        clip = clip.copy(pageSource = route),
        formats = formats.map { it.copy(pageSource = route) },
        additional = additional.map { it.copy(pageSource = route) },
        parts = parts.map { it.routed(key, players) }
    )
}
