package org.snapseal.nativeapp

import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.nodes.Document

private val channelId = Regex("""UC[A-Za-z0-9_-]{22}""")
private val captionCode = Regex("""[A-Za-z]{2,3}(?:[-_][A-Za-z0-9]{1,8}){0,3}""")
private val datePrefix = Regex("""\d{4}-\d{2}-\d{2}""")
private val chapterLine = Regex("""^\s*(?:[-*•]\s*)?((?:\d{1,3}:)?\d{1,3}:[0-5]\d)\s+[-–—|:]?\s*(\S.*)$""")

private fun JSONObject.display(key: String): String {
    val value = opt(key)
    if (value is String) return value
    if (value !is JSONObject) return ""
    return value.text("simpleText").ifBlank { value.text("content") }.ifBlank {
        value.optJSONArray("runs").ytRows(60).joinToString("") { it.text("text") }
    }
}

private fun publicImage(value: String): Boolean {
    val host = youtubeHttps(value)?.host?.lowercase() ?: return false
    return host.endsWith(".ytimg.com") || host.endsWith(".ggpht.com") || host.endsWith(".googleusercontent.com")
}

private fun JSONObject?.cover(): String? {
    val row = this ?: return null
    val sources = row.optJSONArray("thumbnails") ?: row.optJSONArray("sources")
    val choices = sources.ytRows(24).filter { publicImage(it.text("url")) }.toList()
    return (choices.firstOrNull { it.optInt("width") in 450..800 } ?: choices.lastOrNull())?.text("url")
}

/** A public preview can describe the selected item, never authorize playback. */
internal fun youtubePublicCard(
    page: NativeYouTube.Page, document: Document, restricted: Boolean, checkOnly: Boolean = false
): JSONObject? {
    val tags = document.head().children().filter { it.nameIs("meta") }
    fun meta(key: String) = tags.firstOrNull { it.attr("property").equals(key, true) }?.attr("content").orEmpty()
    if (NativeYouTube.page(meta("og:url"))?.id != page.id) return null
    val kind = meta("og:type").lowercase()
    if (kind != "video" && !kind.startsWith("video.") && kind !in setOf("music.song", "music.video")) return null
    if (restricted) {
        val safe = tags.firstOrNull { it.attr("itemprop").equals("isFamilyFriendly", true) }?.attr("content")
        if (checkOnly && safe.equals("false", true)) throw YouTubeAccessDenied(YouTubeRestriction.RESTRICTED)
        if (!safe.equals("true", true)) return null
    }
    if (checkOnly) return null
    val title = meta("og:title").trim().take(512).ifEmpty { return null }
    val description = meta("og:description").take(12_000)
    val duration = meta("video:duration").toIntOrNull()?.coerceAtLeast(0) ?: 0
    val out = JSONObject().put("id", page.id).put("webpage_url", page.url).put("extractor", "youtube")
        .put("title", title).put("description", description).put("duration", duration)
        .put("formats", JSONArray()).put("related_videos", JSONArray())
        .put("chapters", chapters(null, page.id, duration.toLong(), description))
    meta("og:image").takeIf(::publicImage)?.let { out.put("thumbnail", it) }
    return out
}

/** A second page may confirm a Music track only if both publishers name the
 * same video and recording. Do not infer an album, cover, alternate recording
 * or a video version from a song title or a playlist position. */
internal class YouTubeMusicCard(val watch: String, private val title: String, private val seconds: Int) {
    fun matches(video: JSONObject?, micro: JSONObject, playback: JSONObject): Boolean {
        if (video == null || video.optBoolean("isUpcoming") || playback.optBoolean("is_live")) return false
        val name = video.display("title").ifBlank { micro.display("title") }.trim()
        val duration = playback.optLong("duration")
        return name == title && (seconds == 0 || duration > 0 && kotlin.math.abs(duration - seconds) <= 1)
    }
}

internal fun youtubeMusicCard(
    page: NativeYouTube.Page, document: Document, restricted: Boolean
): YouTubeMusicCard? {
    if (!page.url.startsWith("https://music.youtube.com/watch?v=")) return null
    val head = document.head().children()
    val canonical = head.singleOrNull { it.nameIs("link") && it.attr("rel").equals("canonical", true) }
    if (canonical?.attr("href") != page.url) return null
    val meta = head.filter { it.nameIs("meta") }
    fun single(field: String) = meta.singleOrNull { it.attr("property").equals(field, true) }?.attr("content")
    if (single("og:site_name") != "YouTube Music" || single("og:url") != page.url ||
        single("og:title").isNullOrBlank() || single("og:type") == null) return null
    if (meta.any { it.attr("property").startsWith("og:restrictions", true) ||
            it.attr("itemprop").equals("isFamilyFriendly", true) && !it.attr("content").equals("true", true) })
        return null
    val card = youtubePublicCard(page, document, restricted) ?: return null
    if (meta.any { it.attr("property").equals("video:duration", true) } &&
        single("video:duration")?.toIntOrNull()?.takeIf { it in 1..604_800 } == null) return null
    return YouTubeMusicCard("https://www.youtube.com/watch?v=${page.id}", card.text("title"), card.optInt("duration"))
}

internal fun youtubePlaybackHeader(video: JSONObject, micro: JSONObject): JSONObject {
    val live = video.optBoolean("isLive") || micro.optJSONObject("liveBroadcastDetails")?.optBoolean("isLiveNow") == true
    val duration = video.optLong("lengthSeconds", micro.optLong("lengthSeconds")).coerceIn(0L, Int.MAX_VALUE.toLong())
    return JSONObject().put("duration", duration).put("is_live", live)
}

internal fun youtubeMetadata(
    page: NativeYouTube.Page, response: JSONObject, video: JSONObject, micro: JSONObject, data: JSONObject?,
    out: JSONObject = youtubePlaybackHeader(video, micro), restricted: Boolean = false
): JSONObject {
    val live = out.optBoolean("is_live")
    val duration = out.optLong("duration")
    val author = video.display("author").ifBlank { micro.display("ownerChannelName") }
    val channel = video.text("channelId").ifBlank { micro.text("externalChannelId") }
    val description = video.display("shortDescription").ifBlank { micro.display("description") }.take(12_000)
    out.put("id", page.id).put("webpage_url", page.url).put("extractor", "youtube")
        .put("title", video.display("title").ifBlank { micro.display("title") }.take(512))
        .put("channel", author.take(256)).put("description", description)
        .put("view_count", video.optLong("viewCount", micro.optLong("viewCount")).coerceAtLeast(0L))
    if (channelId.matches(channel)) {
        out.put("channel_id", channel).put("channel_url", "https://www.youtube.com/channel/$channel")
    }
    val date = micro.text("uploadDate").ifBlank { micro.text("publishDate") }.take(10)
    if (datePrefix.matches(date)) out.put("upload_date", date.replace("-", ""))
    (video.optJSONObject("thumbnail").cover() ?: micro.optJSONObject("thumbnail").cover())
        ?.let { out.put("thumbnail", it) }
    val next = data?.ytAt("contents", "twoColumnWatchNextResults")
    val owner = next?.ytAt("results", "results")?.optJSONArray("contents").ytRows(20)
        .mapNotNull { it.ytAt("videoSecondaryInfoRenderer", "owner", "videoOwnerRenderer") }
        .firstOrNull { it.ytAt("navigationEndpoint", "browseEndpoint")?.text("browseId") == channel }
    owner?.optJSONObject("thumbnail").cover()?.let { out.put("channel_thumbnail", it) }
    out.put("related_videos", youtubeRelated(data, page.id, restricted))
    if (!live) out.put("chapters", chapters(data, page.id, duration, description))
    captions(out, response.ytAt("captions", "playerCaptionsTracklistRenderer")?.optJSONArray("captionTracks"))
    return out
}

/** Keep the exact timed-text URL and its actual representation. In particular,
 * an XML response cannot be passed to Media3 as if it were WebVTT. */
private fun captions(output: JSONObject, tracks: JSONArray?) {
    val manual = JSONObject()
    val automatic = JSONObject()
    for (track in tracks.ytRows(120)) {
        val code = track.text("languageCode").takeIf(captionCode::matches) ?: continue
        val url = track.text("baseUrl")
        val uri = youtubeHttps(url) ?: continue
        val host = uri.host.lowercase()
        if (host != "youtube.com" && !host.endsWith(".youtube.com") && !host.endsWith(".googlevideo.com")) continue
        if (uri.path != "/api/timedtext" && !uri.path.endsWith(".vtt", true)) continue
        val query = uri.query.orEmpty().split('&')
        val videos = query.filter { it.substringBefore('=') == "v" }
        if (videos.isNotEmpty() && videos.singleOrNull() != "v=${output.text("id")}") continue
        val fmt = query.firstOrNull { it.startsWith("fmt=") }?.substring(4)
        val ext = when {
            fmt in listOf("vtt", "srt", "ttml", "json3", "srv1", "srv2", "srv3") -> fmt
            uri.path.endsWith(".vtt", true) || track.text("mimeType") == "text/vtt" -> "vtt"
            else -> "xml"
        }
        val group = if (track.text("kind") == "asr" || track.text("vssId").startsWith("a."))
            automatic else manual
        val list = group.optJSONArray(code) ?: JSONArray().also { group.put(code, it) }
        if (list.ytRows(120).none { it.text("url") == url }) list.put(JSONObject()
            .put("url", url).put("ext", ext).put("name", track.display("name").take(160)))
    }
    if (manual.length() > 0) output.put("subtitles", manual)
    if (automatic.length() > 0) output.put("automatic_captions", automatic)
}

private fun clockSeconds(value: String): Int? {
    val parts = value.trim().split(':')
    if (parts.size !in 2..3) return null
    var result = 0
    for ((index, part) in parts.withIndex()) {
        if (part.isEmpty() || part.length > 3 || !part.all { it in '0'..'9' }) return null
        val number = part.toInt()
        if (index > 0 && number > 59) return null
        result = result * 60 + number
    }
    return result
}

private fun chapters(data: JSONObject?, id: String, duration: Long, description: String): JSONArray {
    val entries = sortedMapOf<Long, String>()
    fun add(ms: Long, title: String) {
        if (entries.size >= 500 || title.isBlank() || ms !in 0..604_800_000L ||
            duration > 0L && ms >= duration * 1000) return
        entries.putIfAbsent(ms, title.trim().take(256))
    }
    val markers = data?.ytAt("playerOverlays", "playerOverlayRenderer", "decoratedPlayerBarRenderer",
        "decoratedPlayerBarRenderer", "playerBar", "multiMarkersPlayerBarRenderer")?.optJSONArray("markersMap")
    for (group in markers.ytRows(12)) {
        val list = group.optJSONObject("value")?.optJSONArray("chapters")
        for (row in list.ytRows(500)) {
            val chapter = row.optJSONObject("chapterRenderer") ?: continue
            add(chapter.optLong("timeRangeStartMillis", -1L), chapter.display("title"))
        }
        if (entries.isNotEmpty()) break
    }
    if (entries.isEmpty()) for (panel in data?.optJSONArray("engagementPanels").ytRows(30)) {
        val list = panel.ytAt("engagementPanelSectionListRenderer", "content", "macroMarkersListRenderer")
            ?.optJSONArray("contents")
        for (row in list.ytRows(500)) {
            val item = row.optJSONObject("macroMarkersListItemRenderer") ?: continue
            val endpoint = item.ytAt("onTap", "watchEndpoint") ?: continue
            if (endpoint.text("videoId") != id) continue
            val ms = endpoint.optLong("startTimeSeconds", -1L)
            if (ms in 0..604_800L) add(ms * 1000, item.display("title"))
        }
        if (entries.isNotEmpty()) break
    }
    if (entries.isEmpty()) {
        for (line in description.lineSequence().take(500)) {
            val match = chapterLine.matchEntire(line) ?: continue
            val seconds = clockSeconds(match.groupValues[1]) ?: continue
            add(seconds * 1000L, match.groupValues[2])
        }
        if (entries.size < 2 || 0L !in entries) entries.clear()
    }
    val result = JSONArray()
    for ((ms, title) in entries) result.put(JSONObject().put("title", title).put("start_time", ms / 1000.0))
    return result
}

