package org.snapseal.nativeapp

import java.net.URI
import org.json.JSONArray
import org.json.JSONObject

/** Public provider documents. Keep endpoints fixed and only interpolate validated identifiers. */
internal object NativeProviders {
    private val archiveId = Regex("""/(?:embed|details)/([A-Za-z0-9_-][A-Za-z0-9_.-]{1,179})/?""")
    private val peerId = Regex("""/(?:videos/(?:watch|embed)|w)/([A-Za-z0-9-]{18,64})/?""")
    private val customPeer = Regex("""/videos/watch/([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})/?""")
    internal val peerHosts = setOf("framatube.org", "peertube.tv", "peertube.fr", "video.blender.org",
        "videos.cern.ch", "video.fosdem.org")
    private val fileTypes = setOf("mp4", "webm", "m4a", "mp3", "ogg")
    private fun belongs(host: String, bare: String) = host == bare || host.endsWith(".$bare")

    // Direct files and exact publication routes have already run. A timeline, profile, obsolete
    // domain or unsupported player on these sites must not become its first recommendation.
    private val explicitSites = manualArticleHosts + peerHosts + setOf(
        "google.com", "youtube.com", "youtube-nocookie.com", "youtu.be", "archive.org", "joinpeertube.org",
        "dailymotion.com", "dai.ly", "twitch.tv", "reddit.com", "redd.it", "vimeo.com", "iqiyi.com",
        "youku.com", "youku.tv", "iq.com", "tudou.com", "4shared.com", "vidio.com", "mthai.com", "bola.com", "funnyordie.com",
        "soundcloud.com", "mixcloud.com", "bandcamp.com", "palcomp3.com", "palcomp3.com.br",
        "snapchat.com", "threads.com", "threads.net", "ig.me", "fb.watch", "pin.it", "amp.twimg.com",
        "metacafe.com", "liveleak.com", "vine.co", "vine.com", "videos.sapo.pt", "vid.me", "musical.ly",
        "bit.ly", "goo.gl", "share.musemuse.cn", "tt.site"
    )

    fun skipGeneric(uri: URI): Boolean {
        val host = uri.host.orEmpty().lowercase()
        return NativeOpenMusic.owns(host) || SocialSite.entries.any { it.owns(host) } ||
            explicitSites.any { belongs(host, it) }
    }

    /** Unknown PeerTube instances require a full user-supplied watch permalink,
     * never a frame from a third-party document. */
    internal fun target(uri: URI, userLink: Boolean = false): EmbedTarget? {
        val host = uri.host.lowercase()
        if (host == "archive.org" || host == "www.archive.org") {
            val id = archiveId.matchEntire(uri.rawPath)?.groupValues?.get(1) ?: return null
            return EmbedTarget(EmbedService.ARCHIVE, id, "https://archive.org/details/$id")
        }
        val route = when {
            host in peerHosts -> peerId
            userLink && !skipGeneric(uri) -> customPeer
            else -> return null
        }
        val id = route.matchEntire(uri.rawPath)?.groupValues?.get(1) ?: return null
        return EmbedTarget(EmbedService.PEER, "$host/$id", "https://$host/videos/watch/$id")
    }

    suspend fun extract(url: String): JSONObject? {
        val uri = URI(url)
        val host = uri.host.lowercase()
        return when {
            host == "dai.ly" || belongs(host, "dailymotion.com") -> NativeDaily.read(url)
            NativeOpenMusic.owns(host) -> NativeOpenMusic.extract(url)
            NativeDrive.owns(host) -> NativeDrive.extract(url)
            host in peerHosts || host == "archive.org" || host == "www.archive.org" ||
                uri.rawPath.startsWith("/videos/watch/") -> publicFiles(url, archiveHeaders = NativeWeb::open)
            else -> null
        }
    }

    internal suspend fun publicFiles(
        url: String, archiveHeaders: ArchiveHeaders? = null,
        fetch: suspend (String, Int, Map<String, String>, (String) -> Boolean) -> String = NativeWeb::text
    ): JSONObject? {
        val target = target(embedUri(url) ?: return null, userLink = true) ?: return null
        val host = URI(target.url).host
        val id = target.key.substringAfter('/')
        val archive = target.service == EmbedService.ARCHIVE
        val path = if (archive) "/metadata/$id" else "/api/v1/videos/$id"
        val raw = fetch("https://$host$path", 4_000_000, mapOf("Accept" to "application/json")) {
            val destination = embedUri(it)
            destination != null && destination.host.equals(host, true) && destination.rawPath == path
        }
        val data = JSONObject(raw)
        if (!archive) return peer(host, id, data)
        val document = NativeArchive.read(id, data) ?: return null
        if (archiveHeaders != null) NativeArchiveTracks.inspect(id, document, archiveHeaders)
        return document
    }

    private fun peerFile(row: JSONObject): JSONObject? {
        socialGuard(row)
        val address = sequenceOf("fileUrl", "fileDownloadUrl").mapNotNull { screenAsset(row.text(it)) }
            .firstOrNull { URI(it).path.substringAfterLast('.', "").lowercase() in fileTypes } ?: return null
        val uri = URI(address)
        if (uri.port !in listOf(-1, 443) || uri.fragment != null || privateEmbedQuery(uri)) return null
        val ext = uri.path.substringAfterLast('.').lowercase()
        val height = row.optInt("height", row.optJSONObject("resolution")?.optInt("id") ?: 0).coerceIn(0, 16_384)
        val video = row.optBoolean("hasVideo", height > 0 || ext == "mp4" || ext == "webm")
        val sound = row.optBoolean("hasAudio", true)
        if (!video && !sound) return null
        val key = manifestId(uri.host.lowercase(), uri.rawPath, height.toString())
        return JSONObject().put("url", address).put("ext", ext).put("format_id", "peer-$key")
            .put("protocol", "https").put("filesize", row.optLong("size").coerceAtLeast(0L))
            .put("height", height).put("width", row.optInt("width")).put("fps", row.optInt("fps"))
            .apply {
                if (!video) put("vcodec", "none")
                if (!sound) put("acodec", "none")
            }
    }

    internal fun peer(host: String, id: String, data: JSONObject): JSONObject? {
        if (id !in listOf(data.text("uuid"), data.text("shortUUID"))) return null
        socialGuard(data)
        if (!data.optBoolean("downloadEnabled") || data.optBoolean("blacklisted") ||
            data.optJSONObject("privacy")?.optInt("id") !in listOf(1, 2)) throw ProtectedMedia()
        if (data.optBoolean("isLive")) return null
        val lists = data.optJSONArray("streamingPlaylists").items()
        if (lists.size > 16) throw NativeLimit()
        val formats = linkedMapOf<String, JSONObject>()
        fun add(records: JSONArray?) {
            if (records != null && records.length() > 64) throw NativeLimit()
            for (row in records.items()) {
                val item = peerFile(row) ?: continue
                val selector = item.text("format_id")
                if (selector !in formats && formats.size < 40) formats[selector] = item
            }
        }
        add(data.optJSONArray("files"))
        for (list in lists) {
            socialGuard(list)
            add(list.optJSONArray("files"))
        }
        // A series of already declared MP4 files can be shown without opening the HLS master.
        if (formats.isEmpty()) {
            val links = lists.mapNotNull { screenAsset(it.text("playlistUrl")) }.distinct().filter {
                val uri = URI(it)
                uri.port in listOf(-1, 443) && uri.fragment == null && !privateEmbedQuery(uri) &&
                    uri.path.endsWith(".m3u8", true)
            }
            val link = links.singleOrNull() ?: return null
            formats["hls"] = JSONObject().put("url", link).put("ext", "mp4").put("format_id", "peer-hls")
                .put("protocol", "m3u8_native")
        }
        val cover = data.text("previewPath").takeIf { it.startsWith("/") && !it.startsWith("//") }
        return JSONObject().put("id", id).put("title", data.text("name"))
            .put("thumbnail", cover?.let { screenAsset("https://$host$it") }.orEmpty())
            .put("description", data.text("description")).put("duration", data.optInt("duration"))
            .put("channel", data.optJSONObject("channel")?.text("displayName").orEmpty())
            .put("view_count", data.optLong("views")).put("formats", JSONArray(formats.values))
    }
}
