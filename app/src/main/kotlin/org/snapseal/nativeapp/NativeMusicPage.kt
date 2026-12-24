package org.snapseal.nativeapp

import java.net.URI
import java.net.URLDecoder
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.nodes.Document

internal enum class MusicSite(val id: String, private vararg val hosts: String) {
    SOUND("sc", "sndcdn.com"),
    PALCO("palco", "palcomp3.com", "palcomp3.com.br", "palcomp3.net"),
    BAND("bc", "bcbits.com", "bandcamp.com"),
    MIX("mix", "mixcloud.com", "mixcloudcdn.com");

    fun asset(raw: String): String? {
        val url = if (this == PALCO || this == SOUND) {
            if ('#' in raw) return null
            screenAsset(raw) ?: return null
        } else publicAsset(raw)?.substringBefore('#') ?: return null
        val uri = URI(url)
        val host = uri.host.lowercase()
        if ((this == PALCO || this == SOUND) && (uri.rawPath.contains("%2f", true) || '\\' in uri.path ||
                uri.path.split('/').any { it == "." || it == ".." })) return null
        val ownCdn = this == PALCO && host == "palcocdn.akamaized.net"
        if (uri.port !in setOf(-1, 443) || !ownCdn && hosts.none { host == it || host.endsWith(".$it") }) return null
        return url.takeIf { linkIn(it) == it }
    }
}

internal data class MusicLink(
    val site: MusicSite, val url: String, val owner: String, val slug: String,
    val collection: Boolean = false, val short: Boolean = false
) {
    fun matches(other: MusicLink?) = other != null && other.site == site && other.short == short &&
        other.collection == collection && other.slug == slug && other.owner == owner

    fun matches(raw: String) = matches(resolve(raw))

    fun resolve(raw: String): MusicLink? = when {
        raw.startsWith("/") && !raw.startsWith("//") -> musicPageLink("https://${URI(url).host}$raw")
        else -> musicPageLink(raw)
    }
}

private val musicComponent = Regex("""[\p{L}\p{N}_~-][\p{L}\p{N}_.~-]{0,199}""")
private val soundOwners = setOf("search", "discover", "charts", "pages", "stream", "upload", "settings",
    "signin", "login", "you", "messages", "notifications", "terms", "privacy", "people", "popular",
    "stations", "tracks", "users", "playlists", "api", "download")
private val soundActions = setOf("tracks", "sets", "reposts", "likes", "comments", "following",
    "followers", "albums", "popular-tracks", "stations", "playlists", "overview", "toptracks", "spotlight")
internal val soundIndirect = Regex(
    """(?i)(?:^|[&;])(?:url|u|target|redirect|redirect_uri|callback|client_id|access_key|hash|private|secret_token)="""
)
private val palcoSections = setOf("busca", "generos", "artistas", "playlists", "playlist", "noticias",
    "app", "api", "graphql", "login", "cadastro", "conta", "perfil", "ajuda", "termos", "privacidade",
    "downloads", "download", "videos", "podcast", "podcasts", "musicas", "top", "home", "blog", "rss")

/** Resolve only the public track explicitly named by the widget. API endpoints,
 * opaque identifiers, second widgets and nested query parameters are excluded. */
private fun widgetTrack(uri: URI, site: MusicSite): MusicLink? {
    val key = if (site == MusicSite.SOUND) "url" else "feed"
    val query = uri.rawQuery ?: return null
    if (query.length > 2048 || ';' in query || privateEmbedQuery(uri)) return null
    val parts = query.split('&')
    if (parts.size > 32 || parts.any { '%' in it.substringBefore('=') }) return null
    val fields = parts.filter {
        it.substringBefore('=').lowercase() in setOf("url", "feed", "track", "track_id", "id", "playlist")
    }
    val field = fields.singleOrNull()?.takeIf { it.startsWith("$key=") } ?: return null
    val raw = runCatching { URLDecoder.decode(field.substringAfter('='), "UTF-8") }.getOrNull() ?: return null
    if ('?' in raw || '#' in raw || raw.startsWith("//")) return null
    val address = if (site == MusicSite.MIX && raw.startsWith('/')) "https://www.mixcloud.com$raw" else raw
    val link = musicPageLink(address) ?: return null
    return link.takeIf { it.site == site && !it.short && !it.collection }
}

internal fun musicPageLink(raw: String): MusicLink? {
    val uri = URI(rememberedUrl(publicAsset(raw) ?: return null) ?: return null)
    val host = uri.host.lowercase()
    val path = uri.path.trim('/')
    if (uri.port !in setOf(-1, 443) || uri.rawPath.contains("%2f", true) ||
        uri.rawPath.startsWith("//") || uri.rawPath.endsWith("//")) return null
    if (host == "w.soundcloud.com" && path == "player") return widgetTrack(uri, MusicSite.SOUND)
    if ((host == "soundcloud.com" || host.endsWith(".soundcloud.com")) &&
        soundIndirect.containsMatchIn(uri.query.orEmpty())) return null
    if (host in setOf("mixcloud.com", "www.mixcloud.com") && path == "widget/iframe")
        return widgetTrack(uri, MusicSite.MIX)
    val parts = path.split('/')
    if (parts.any { !musicComponent.matches(it) }) return null
    val owner = parts.first()
    val slug = parts.last()
    fun address(domain: String, suffix: String = "") =
        URI("https", domain, "/$path$suffix", null).toASCIIString()
    return when {
        host == "on.soundcloud.com" && parts.size == 1 && slug.length in 5..100 ->
            MusicLink(MusicSite.SOUND, address(host), "", slug, short = true)
        host in setOf("soundcloud.com", "www.soundcloud.com", "m.soundcloud.com") -> {
            if (owner.lowercase() in soundOwners) return null
            val playlist = parts.size == 3 && parts[1] == "sets"
            if (!playlist && (parts.size != 2 || slug.lowercase() in soundActions)) return null
            MusicLink(MusicSite.SOUND, address("soundcloud.com"), owner, slug, playlist)
        }
        host.endsWith(".bandcamp.com") && host.count { it == '.' } == 2 &&
            host.substringBefore('.') !in setOf("www", "daily", "api", "discover") &&
            parts.size == 2 && owner in setOf("track", "album") ->
            MusicLink(MusicSite.BAND, address(host), host.substringBefore('.'), slug, owner == "album")
        host in setOf("palcomp3.com", "www.palcomp3.com", "m.palcomp3.com",
            "palcomp3.com.br", "www.palcomp3.com.br", "m.palcomp3.com.br") &&
            parts.size in 1..2 && owner.lowercase() !in palcoSections && '.' !in owner && '.' !in slug ->
            MusicLink(MusicSite.PALCO, address(host, "/"), owner, slug, collection = parts.size == 1)
        host in setOf("mixcloud.com", "www.mixcloud.com") && parts.size == 2 &&
            owner !in setOf("discover", "categories", "search", "live", "login", "select", "pro", "widget") &&
            slug !in setOf("playlists", "favorites", "followers", "following", "uploads", "live") ->
            MusicLink(MusicSite.MIX, address("www.mixcloud.com", "/"), owner, slug)
        else -> null
    }
}

internal fun String.musicText(size: Int = 300) = take(size)
    .filterNot { it.isISOControl() || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' }.trim()

internal class MusicDocument(val link: MusicLink, val html: Document) {
    fun meta(key: String): String =
        html.selectFirst("meta[property=$key],meta[name=$key]")?.attr("content").orEmpty().trim()

    fun readable(): Boolean {
        val access = PageAccess(URI(link.url), link)
        val palco = link.site == MusicSite.PALCO
        val sound = link.site == MusicSite.SOUND
        if (sound) html.checkSoundPage()
        // Palco can return a blocked app shell with a different canonical URL.
        // Surface the denial before deciding whether this is the requested track.
        if (palco) checkPalcoPage()
        if (palco || sound) access.check(html)
        val addresses = html.select("link[rel=canonical][href]").map { it.attr("href") } +
            html.select("meta[property=og:url][content],meta[name=og:url][content]").map { it.attr("content") }
        if (addresses.size > 16 || addresses.any {
            it.isNotBlank() && !(if (sound) link.soundPermalink(it.trim()) else link.matches(it.trim()))
        }) return false
        if (!palco && !sound) access.check(html)
        return true
    }

    fun recording(): MusicRecording? {
        if (link.collection) return null
        return when (link.site) {
            MusicSite.SOUND -> soundRecording()
            MusicSite.BAND -> bandRecording()
            MusicSite.PALCO -> palcoRecording()
            MusicSite.MIX -> mixRecording()
        }
    }

    fun collection(from: Int, count: Int): CollectionPage? {
        if (!link.collection || from !in 1..100_000 || count !in 1..250) return null
        val album = when (link.site) {
            MusicSite.SOUND -> soundPlaylist()
            MusicSite.BAND -> bandAlbum()
            MusicSite.PALCO -> palcoAlbum()
            MusicSite.MIX -> null
        } ?: return null
        val window = album.items.drop(from - 1).take(count)
        return CollectionPage(album.title, album.author, album.description, album.cover,
            window.filterNotNull().distinctBy { it.url }, album.items.size, window.size)
    }
}

internal data class MusicAlbum(
    val title: String, val author: String, val description: String, val cover: String, val items: List<Clip?>
)

internal data class MusicRecording(
    val link: MusicLink, val title: String, val author: String, val image: String, val seconds: Int,
    val asset: String, val extension: String, val preview: Boolean = false, val verifyMp3: Boolean = false,
    val description: String = "", val views: Long = 0L, val bitrate: Int = 0
) {
    fun json(probe: MusicMp3? = null): JSONObject {
        val shorter = probe != null && seconds > 0 && probe.seconds > 0 &&
            probe.seconds + maxOf(2, seconds / 50) < seconds
        val sample = preview || shorter || link.site == MusicSite.BAND &&
            (seconds <= 0 || probe == null || probe.seconds <= 0)
        val duration = when {
            probe != null && probe.seconds > 0 -> probe.seconds
            sample -> 0
            else -> seconds
        }
        val row = JSONObject().put("url", asset).put("vcodec", "none")
            .put("format_id", "music-${link.site.id}-$extension")
            .put("protocol", if (extension == "m3u8") "m3u8_native" else "https")
            .put("ext", if (extension == "m3u8") "m4a" else extension)
        if (bitrate > 0) row.put("abr", bitrate)
        if (probe != null && probe.bytes > 0) row.put("filesize", probe.bytes)
        return JSONObject().put("id", link.slug).put("extractor", "NativeMusic")
            .put("webpage_url", link.url).put("title", if (sample) "Vista previa · $title" else title)
            .put("snap_preview", sample).put("thumbnail", image).put("uploader", author)
            .put("duration", duration.takeIf { it in 1..604800 } ?: 0).put("description", description)
            .put("view_count", views.coerceAtLeast(0)).put("formats", JSONArray().put(row))
    }
}
