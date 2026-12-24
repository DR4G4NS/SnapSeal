package org.snapseal.nativeapp

import java.net.URI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** A metadata-only card must never become a transfer or a compatibility request. */
internal class NativeOpenMusicOnly :
    IllegalStateException("Esta ficha musical se abre en el sitio oficial.")

internal enum class OpenMusicService(val displayName: String) {
    SHAZAM("Shazam"), DEEZER("Deezer"), SPOTIFY("Spotify"), TIDAL("Tidal"), ANGHAMI("Anghami")
}

internal data class OpenMusicLink(
    val service: OpenMusicService, val url: String, val kind: String, val id: String
) {
    val short get() = kind == "short"
    val single get() = kind == "track" || kind == "song"
    val collection get() = kind == "album" || kind == "playlist"

    fun identifies(other: OpenMusicLink?) = service == other?.service && kind == other.kind && id == other.id
}

internal data class OpenMusicPage(
    val origin: OpenMusicLink, val title: String, val artist: String, val seconds: Int,
    val player: String? = null, val preview: String? = null,
    val downloads: List<OpenMusicFile> = emptyList(),
    val tracks: List<OpenMusicTrack> = emptyList(),
    val episodeFeed: AnghamiEpisodeFeed? = null
)

/** Only official pages and explicitly linked podcast feeds. Never synthesize a player or API request. */
internal object NativeOpenMusic {
    private val domains = listOf("spotify.com", "spotify.link", "shazam.com", "deezer.com", "tidal.com", "anghami.com")
    private val shazam = Regex("""/(?:[a-z]{2}(?:-[a-z]{2})?/)?(song|track)/([0-9]{1,18})(?:/[^/]{1,450})?/?""")
    private val deezer = Regex("""/(?:[a-z]{2}(?:-[a-z]{2})?/)?(track|album|playlist|artist|show|episode)/([0-9]{1,18})/?""")
    private val spotify = Regex("""/(?:intl-[a-z]{2}/)?(?:embed/)?(track|album|playlist|artist|show|episode)/([0-9a-zA-Z]{22})/?""")
    private val anghami = Regex("""/(?:[a-z]{2}/)?(song|video|episode|album|artist|playlist|podcast)/([1-9][0-9]{0,17})/?""")
    private val anghamiEmbed = Regex("""/embed/(song|video|episode)/([1-9][0-9]{0,17})/?""")
    private val tidal = Regex("""/(?:browse/)?(track|video|album|artist)/([0-9]{1,18})/?""")
    private val tidalTrack = Regex("""/(?:browse/)?album/[0-9]{1,18}/(track)/([0-9]{1,18})/?""")
    private val tidalCollection = Regex("""/(?:browse/)?(playlist|mix|upload)/([A-Za-z0-9_-]{3,110})/?""")
    private val deezerShort = Regex("""/s/([A-Za-z0-9_-]{4,64})/?""")
    private val spotifyShort = Regex("""/([A-Za-z0-9_-]{4,64})/?""")
    private val widget = Regex("""/widget/(?:dark|light)/(track|album|playlist|artist|show|episode)/([0-9]{1,18})/?""")
    private val deniedParams = Regex("""(?i)(?:^|[&;])(?:[^=&;]*(?:token|auth|session|cookie|password|api.?key|credential|secret)[^=&;]*)=""")

    fun owns(host: String) = domains.any { host == it || host.endsWith(".$it") }

    fun link(raw: String): OpenMusicLink? {
        val safe = rememberedUrl(publicAsset(raw) ?: return null) ?: return null
        val uri = URI(safe)
        val host = uri.host.lowercase()
        if (uri.port !in listOf(-1, 443) || uri.normalize().rawPath != uri.rawPath ||
            uri.rawPath.count { it == '/' } != uri.path.count { it == '/' } ||
            uri.path.any { it == '\\' || it.isISOControl() }) return null
        val path = uri.path
        val page = safe.substringBefore('?')
        fun publication(service: OpenMusicService, pattern: Regex): OpenMusicLink? {
            val fields = pattern.matchEntire(path)?.groupValues ?: return null
            return OpenMusicLink(service, page, fields[1], fields[2])
        }
        return when (host) {
            "www.shazam.com", "shazam.com" -> publication(OpenMusicService.SHAZAM, shazam)
            "www.deezer.com", "deezer.com" -> publication(OpenMusicService.DEEZER, deezer)
            "open.spotify.com" -> publication(OpenMusicService.SPOTIFY, spotify)
            "play.anghami.com", "www.anghami.com", "anghami.com" -> publication(OpenMusicService.ANGHAMI, anghami)
            "tidal.com", "www.tidal.com", "listen.tidal.com" ->
                publication(OpenMusicService.TIDAL, tidal) ?: publication(OpenMusicService.TIDAL, tidalTrack)
                    ?: publication(OpenMusicService.TIDAL, tidalCollection)
            "link.deezer.com" -> deezerShort.matchEntire(path)?.let {
                OpenMusicLink(OpenMusicService.DEEZER, page, "short", it.groupValues[1])
            }
            "spotify.link" -> spotifyShort.matchEntire(path)?.let {
                OpenMusicLink(OpenMusicService.SPOTIFY, page, "short", it.groupValues[1])
            }
            else -> null
        }
    }

    internal fun follow(current: OpenMusicLink, raw: String): OpenMusicLink {
        val next = link(raw) ?: throw ProtectedMedia()
        if (!current.identifies(next) && !(current.short && !next.short && current.service == next.service))
            throw ProtectedMedia()
        return next
    }

    suspend fun load(origin: OpenMusicLink): OpenMusicPage? = withContext(Dispatchers.IO) {
        read(origin, NativeWeb::text)
    }

    internal suspend fun read(
        origin: OpenMusicLink, fetch: suspend (String, Int, Map<String, String>, (String) -> Boolean) -> String
    ): OpenMusicPage? {
        if (link(origin.url) != origin) return null
        var publication = origin
        val body = fetch(origin.url, 4_000_000, mapOf("Accept" to "text/html,application/xhtml+xml")) {
            publication = follow(publication, it)
            true
        }
        if (publication.short) return null
        val card = openMusicPage(publication, body) ?: return null
        return card.episodeFeed?.load(card, fetch) ?: card
    }

    /** Only an explicitly authorized file may leave the card. Resolve again from its
     * publication on a queued save. Other providers continue to expose metadata only. */
    internal suspend fun extract(
        url: String, read: suspend (OpenMusicLink) -> OpenMusicPage? = ::load
    ): JSONObject {
        val origin = link(url)?.takeIf {
            it.service == OpenMusicService.ANGHAMI && it.kind in setOf("song", "video", "episode")
        } ?: throw NativeOpenMusicOnly()
        val response = try {
            read(origin)
        } catch (failure: NativeHttpError) {
            if (failure.status == 404 || failure.status == 410) throw NativeOpenMusicOnly()
            throw failure
        }
        val page = response?.takeIf { origin.identifies(it.origin) } ?: throw NativeOpenMusicOnly()
        return page.downloadDocument() ?: throw NativeOpenMusicOnly()
    }

    fun officialPlayer(origin: OpenMusicLink, raw: String): String? {
        val value = rememberedUrl(publicAsset(raw) ?: return null) ?: return null
        val uri = URI(value)
        if (uri.port !in listOf(-1, 443)) return null
        val valid = when (origin.service) {
            OpenMusicService.SHAZAM, OpenMusicService.TIDAL -> false
            OpenMusicService.ANGHAMI -> uri.host.equals("play.anghami.com", true) &&
                !deniedParams.containsMatchIn(uri.query.orEmpty()) &&
                anghamiEmbed.matchEntire(uri.rawPath)?.let {
                    it.groupValues[1] == origin.kind && it.groupValues[2] == origin.id
                } == true
            OpenMusicService.DEEZER -> uri.host == "widget.deezer.com" &&
                widget.matchEntire(uri.rawPath)?.let {
                    it.groupValues[1] == origin.kind && it.groupValues[2] == origin.id
                } == true
            OpenMusicService.SPOTIFY -> "/embed/" in uri.rawPath && origin.identifies(link(value))
        }
        // Never honor autoplay or unrelated widget parameters.
        return value.substringBefore('?').takeIf { valid }
    }

    /** Keep a provider-declared URL opaque and in memory. The catalog and transfer engine never see it. */
    fun previewAllowed(origin: OpenMusicLink, raw: String): Boolean {
        if (!origin.single) return false
        val uri = URI(publicAsset(raw) ?: return false)
        val path = uri.rawPath
        if (uri.port !in listOf(-1, 443) || uri.rawFragment != null || path != uri.path ||
            uri.normalize().rawPath != path || deniedParams.containsMatchIn(uri.query.orEmpty())) return false
        val host = uri.host.lowercase()
        return when (origin.service) {
            OpenMusicService.SPOTIFY -> host == "p.scdn.co" &&
                path.matches(Regex("""/mp3-preview/[a-zA-Z0-9_-]{16,120}"""))
            OpenMusicService.DEEZER -> (host == "cdnt-preview.dzcdn.net" ||
                host.matches(Regex("""cdns-preview-[a-z0-9]\.dzcdn\.net"""))) &&
                (path.startsWith("/api/") || path.startsWith("/stream/")) && path.endsWith(".mp3")
            OpenMusicService.SHAZAM -> host == "audio-ssl.itunes.apple.com" &&
                path.startsWith("/itunes-assets/Audio") && path.endsWith(".m4a")
            OpenMusicService.TIDAL, OpenMusicService.ANGHAMI -> false
        }
    }
}
