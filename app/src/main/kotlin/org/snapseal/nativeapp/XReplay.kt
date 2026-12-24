package org.snapseal.nativeapp

import java.net.URI
import kotlin.math.abs
import org.json.JSONObject

/** Metadata can arrive after X has already loaded a master playlist. A
 * finished video rendition supplies a duration even before first playback. */
internal suspend fun xPlaylistWithDuration(
    source: Source, expand: suspend (Source) -> List<JSONObject>
): List<JSONObject> {
    val rows = expand(source)
    val video = rows.firstOrNull { it.optInt("height") > 0 && it.text("vcodec") != "none" } ?: return rows
    if (video.optInt("duration") > 0 || video.optBoolean("is_live")) return rows
    val url = screenAsset(video.text("url")) ?: return rows
    val uri = URI(url)
    if (uri.host != "video.twimg.com" || !uri.path.endsWith(".m3u8") || url == source.url) return rows
    val details = expand(Source(url, emptyMap(), "m3u8_native")).singleOrNull() ?: return rows
    if (details.optBoolean("is_live")) return rows.onEach { it.put("is_live", true) }
    val seconds = details.optInt("duration")
    return if (seconds in 1..604800) rows.onEach { it.put("duration", seconds) } else rows
}

private val replayCode = Regex("[a-zA-Z0-9_-]{8,32}")
private val replayPath = Regex("""/Transcoding/(?:[a-zA-Z0-9._~-]+/){2,14}[a-zA-Z0-9_-]+\.m3u8""")
private val renditionPath = Regex("""/(?:[a-zA-Z0-9._~+,:=@-]+/){2,20}[a-zA-Z0-9_-]+\.m3u8""")

/** A finished broadcast is distinct from a tweet video. The X article must
 * name one broadcast, the player must expose a finite duration, and there
 * must be exactly one public replay master. The CDN includes no tweet ID.
 * Also compare player dimensions and duration to the actual media playlist. */
internal class XReplay private constructor(
    val id: String, val master: String, private val width: Int, private val height: Int, private val seconds: Int,
    private val observed: Set<String>
) {
    fun samePlayer(other: XReplay?): Boolean = other != null && id == other.id &&
        master == other.master && width == other.width && height == other.height &&
        // With a rendered frame expand() matches the exact resolution.
        // Before the first frame the observed playlists are the evidence.
        seconds == other.seconds && (width > 0 || observed == other.observed)

    companion object {
        private fun allowed(url: String, rendition: Boolean = false): URI? {
            if (url.length !in 32..1024 || screenAsset(url) != url) return null
            val uri = URI(url)
            if (!uri.host.endsWith(".pscp.tv") || uri.port != -1 || uri.rawFragment != null ||
                uri.rawQuery !in setOf(null, "type=replay") ||
                !uri.rawPath.matches(if (rendition) renditionPath else replayPath) ||
                !uri.rawPath.contains("/hls/") || uri.rawPath.split('/').any { it == "." || it == ".." }) return null
            return uri
        }

        internal fun parse(row: JSONObject, current: SocialPost?, post: SocialPost): XReplay? {
            if (current == null || !current.samePost(post) || post.photo || post.slot > 1) return null
            val id = row.text("broadcast").takeIf { replayCode.matches(it) } ?: return null
            val master = row.text("replay")
            val url = allowed(master) ?: return null
            if (url.rawQuery != "type=replay" || !url.rawPath.substringAfterLast('/').contains("master")) return null
            val width = row.optInt("width")
            val height = row.optInt("height")
            val seconds = row.optInt("seconds")
            if (seconds !in 2..86400) return null
            // Before the decoder has rendered a frame, require evidence that this
            // player loaded a concrete rendition of the same replay as well.
            val variants = row.optJSONArray("renditions")
            val observed = buildSet {
                if (variants != null && variants.length() in 1..16) {
                    for (n in 0 until variants.length()) {
                        val raw = variants.optString(n)
                        val child = allowed(raw, rendition = true) ?: continue
                        if (child.host == url.host && child.rawQuery == "type=replay" &&
                            child.rawPath.substringAfterLast('/').contains("playlist")) add(raw)
                    }
                }
            }
            if (width == 0 && height == 0) {
                if (observed.isEmpty()) return null
            } else if (width !in 32..16384 || height !in 32..16384) return null
            return XReplay(id, master, width, height, seconds, observed)
        }
    }

    internal suspend fun expand(
        source: Source,
        read: suspend (String) -> String = { url ->
            NativeWeb.text(url, NATIVE_HLS_MANIFEST_LIMIT, emptyMap()) { next -> next == url }
        }
    ): List<JSONObject> {
        if (source.url != master || source.headers.isNotEmpty() || source.protocol != "m3u8_native")
            return emptyList()
        val top = parseNativeHls(read(master), master)
        if (!top.master || top.variants.size !in 1..16) return emptyList()
        val host = URI(master).host
        if ((top.variants + top.audio + top.subtitles).any { allowed(it.url, rendition = true)?.host != host }) return emptyList()
        val variant = top.variants.firstOrNull {
            if (width > 0) it.attributes["RESOLUTION"] == "${width}x$height"
            else it.url in observed && it.attributes.containsKey("RESOLUTION")
        } ?: return emptyList()
        val details = parseNativeHls(read(variant.url), variant.url, top.variables)
        if (details.master || !details.ended || details.parts.isEmpty() ||
            abs(details.parts.sumOf { it.duration } - seconds) > 2.0) return emptyList()
        return top.formats(emptyMap())
    }
}
