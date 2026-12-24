package org.snapseal.nativeapp

import java.io.IOException
import java.net.URI
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import org.json.JSONArray
import org.json.JSONObject

// Only whole progressive videos and master playlists of this player can be offered.
// Renditions, initialization fragments and a neighbouring tweet never identify a post.
private val xFile = Regex("""^/(ext_tw_video|amplify_video)/(\d{3,32})/(?:pu/)?(?:vid/(?:avc1/|av01/|hvc1/)?(?:(\d{2,5})x(\d{2,5})/)?[A-Za-z0-9_-]{2,192}\.mp4|pl/[A-Za-z0-9_-]{2,192}\.m3u8)$""")
private val xAnimated = Regex("""^/tweet_video/([A-Za-z0-9_-]{2,128})\.mp4$""")
private val xPoster = Regex("""^/(ext_tw_video|amplify_video)_thumb/(\d{3,32})/(?:pu/)?img/[a-zA-Z0-9_.-]+$""")
private val gifPoster = Regex("""^/tweet_video_thumb/([A-Za-z0-9_-]{2,128})(?:\.[a-zA-Z]{3,5})?$""")
private val xParameter = Regex("""(?:tag=\d{1,5}|container=(?:fmp4|ts)|v=[A-Za-z0-9_-]{1,48}|(?:format|name)=[A-Za-z0-9_-]{1,24})""")

private fun xAsset(value: String, cdn: String): URI? {
    if (value.length !in 22..1024 || screenAsset(value) != value) return null
    val link = URI(value)
    if (link.host != cdn || link.port !in setOf(-1, 443) || link.rawFragment != null) return null
    val fields = link.rawQuery?.split('&').orEmpty()
    if (fields.size > 4 || fields.any { !xParameter.matches(it) }) return null
    return link
}

private fun xPosterKey(address: String): String? {
    val path = xAsset(address, "pbs.twimg.com")?.rawPath ?: return null
    xPoster.matchEntire(path)?.let { return it.groupValues[1] + "/" + it.groupValues[2] }
    return gifPoster.matchEntire(path)?.let { "tweet_video/" + it.groupValues[1] }
}

internal data class XVisibleSource(
    val url: String, val key: String, val height: Int, val width: Int, val playlist: Boolean
)

private fun xVideoSource(value: String): XVisibleSource? {
    val path = xAsset(value, "video.twimg.com")?.rawPath ?: return null
    xAnimated.matchEntire(path)?.let {
        return XVisibleSource(value, "tweet_video/" + it.groupValues[1], 0, 0, false)
    }
    val (type, id, w, h) = xFile.matchEntire(path)?.destructured ?: return null
    val width = w.toIntOrNull() ?: 0
    val height = h.toIntOrNull() ?: 0
    if (width > 16384 || height > 16384) return null
    return XVisibleSource(value, "$type/$id", height, width, path.endsWith(".m3u8"))
}

/** The user's selection is always the permalink. Optional CDN variants exist
 * only in memory. The browser does not export cookies, headers or blob data. */
internal class XVisibleVideo(
    val post: SocialPost, val clip: Clip, val sources: List<XVisibleSource>, val replay: XReplay? = null,
    val soleAttachment: Boolean = false
) {
    suspend fun expand(source: Source) = when {
        replay != null -> replay.expand(source)
        clip.seconds > 0 -> NativeHls.expand(source)
        else -> xPlaylistWithDuration(source, NativeHls::expand)
    }

    fun document(): JSONObject? {
        if (sources.isEmpty()) return null
        val formats = JSONArray()
        for (source in sources) {
            val suffix = if (source.playlist) "hls" else "mp4-${source.height}"
            val row = JSONObject().put("format_id", "social-x-visible-$suffix")
                .put("protocol", if (source.playlist) "m3u8_native" else "https")
                .put("url", source.url).put("ext", "mp4")
            if (source.height != 0) row.put("height", source.height).put("width", source.width)
            formats.put(row)
        }
        val record = JSONObject().put("title", clip.title).put("webpage_url", post.url)
            .put("uploader", clip.author).put("thumbnail", clip.cover).put("duration", clip.seconds)
            .put("formats", formats)
        if (post.slot == 0) return record
        return JSONObject().put("_type", "multi_video")
            .put("entries", JSONArray().put(record.put("playlist_index", post.slot)))
    }
}

private fun xVisibleVideo(row: JSONObject, current: SocialPost?): WebMedia? {
    if (row.text("kind") != "x-post" || row.optBoolean("blocked")) return null
    val candidate = xPermalink(row.text("url")) ?: return null
    if (candidate.photo || current?.photo == true) return null
    if (current != null && (!current.samePost(candidate) || current.slot > 0 && current.slot != candidate.slot))
        return null
    val post = if (current != null && candidate.slot == 0) current else candidate
    val poster = row.text("poster")
    val owner = xPosterKey(poster)
    val sources = mutableListOf<XVisibleSource>()
    var key = owner
    for (field in listOf("direct", "resources")) {
        if (field == "resources" && owner == null) continue
        val urls = row.optJSONArray(field) ?: continue
        for (n in 0 until minOf(12, urls.length())) {
            val source = xVideoSource(urls.optString(n)) ?: continue
            if (key == null) key = source.key
            if (key != source.key || sources.any { it.playlist == source.playlist && it.height == source.height })
                continue
            sources.add(source)
        }
    }
    val replay = if (sources.isEmpty() && owner == null) XReplay.parse(row, current, post) else null
    if (replay != null) sources.add(XVisibleSource(replay.master, "replay/" + replay.id, 0, 0, true))
    val author = post.author.takeIf { it.isNotEmpty() }?.let { "@$it" } ?: "X"
    val title = socialText(row.text("title")).take(140).ifBlank { "$author · ${post.id}" }
    val seconds = row.optInt("seconds").takeIf { it in 1..604800 } ?: 0
    val clip = Clip(post.url, title, author, poster.takeIf { owner != null }.orEmpty(), seconds,
        itemIndex = post.slot)
    val height = row.optInt("height").takeIf { it in 1..16384 } ?: 0
    return WebMedia(clip, false, row.optBoolean("playing"), height, embedded = true,
        xVideo = XVisibleVideo(post, clip, sources, replay, row.optBoolean("sole")))
}

private val xProfilePath = Regex("""/[A-Za-z0-9_]{1,32}(?:/media)?/?""")
private val xPrivateRoutes = setOf("notifications", "messages", "inbox", "bookmarks", "chat", "settings",
    "login", "signup", "account", "compose", "direct", "i", "dm", "logout", "auth")

internal fun xBrowserSources(data: JSONObject, page: String): BrowserSources {
    val uri = URI(page)
    val path = if (data.has("xPath")) data.text("xPath") else uri.rawPath.orEmpty()
    // Never accept an origin, a query, a fragment or an encoded path from the document.
    if (!uri.xWebHost() || data.has("xPath") && !path.startsWith('/') ||
        path.length > 128 || path.contains("//") || path.any { it in "?%#\\" })
        return BrowserSources(blocked = true)
    val effective = if (path == uri.rawPath) page else "https://${uri.host}$path"
    val current = xPermalink(effective)
    if (current == null && path !in setOf("", "/", "/home", "/explore", "/search") &&
        (!path.matches(xProfilePath) || path.trim('/').substringBefore('/').lowercase() in xPrivateRoutes))
        return BrowserSources(blocked = true)
    if (!screenPageAllowed(effective)) return BrowserSources(blocked = true)
    val clips = data.optJSONArray("media").items().take(12).mapNotNull { xVisibleVideo(it, current) }
        .groupBy { checkNotNull(it.xVideo).post.let { post -> post.id to post.slot } }
        .values.map { group ->
            val selected = group.maxBy { (if (it.playing) 2 else 0) + (if (it.xVideo!!.sources.isNotEmpty()) 1 else 0) }
            val identities = group.flatMap { it.xVideo!!.sources }.map { it.key }.distinct()
            if (identities.size < 2) selected else {
                // Different attachments with no slot cannot be selected by DOM
                // order. Keep the permalink and ask the post resolver for the album.
                val neutral = selected.item.copy(cover = "", seconds = 0)
                selected.copy(item = neutral, height = 0, playing = false,
                    xVideo = XVisibleVideo(selected.xVideo!!.post, neutral, emptyList()))
            }
        }.sortedByDescending { it.playing }
    val pictures = if (current == null) emptyList() else
        pagePictureRows(data.optJSONArray("pictures").items(), current.url).filter {
            xAsset(it.cover, "pbs.twimg.com")?.rawPath?.startsWith("/media/") == true
        }.take(4)
    return BrowserSources(clips, pictures, renderedPage = effective.takeIf { data.has("xPath") })
}

internal fun MainActivity.chooseVisibleVideo(video: XVisibleVideo) {
    choose(video.post.url, audio = false, ready = null, itemIndex = video.post.slot) { _, _, _ ->
        app.engine.inspectVisibleVideo(video)
    }
}

/** Show the chooser immediately, even if no player was mounted at tap time.
 * Resolve from this tab first, then fall back to the public permalink. */
internal fun MainActivity.choosePendingX(
    post: SocialPost, page: String, view: android.webkit.WebView, signal: XPlayerSignal
) {
    val selected = XTabSelection(view, post, page)
    choose(post.url, audio = false, ready = null, itemIndex = post.slot) { _, _, _ ->
        pendingXMedia(
            publicPost = { app.engine.inspect(post.url, post.slot) },
            wake = signal::changed,
            awaitPlayer = { selected.awaitPlayer(signal, it) },
            confirm = selected::confirm,
            fromPlayer = { app.engine.inspectVisiblePost(it) }
        )
    }
}

/** A public page can finish before the attached WebView has mounted its
 * player. A transient failure there does not mean the player's source is
 * missing. Keep the original time budget, and never retry the failed request. */
internal suspend fun pendingXMedia(
    publicPost: suspend () -> Media, wake: () -> Unit,
    awaitPlayer: suspend ((Boolean) -> Boolean) -> XVisiblePost?,
    confirm: suspend () -> Unit, fromPlayer: suspend (XVisiblePost) -> Media
): Media = coroutineScope {
    val ready = AtomicBoolean()
    val permalink = async(start = CoroutineStart.LAZY) {
        try {
            Result.success(publicPost().also { ready.set(true) })
        } catch (e: Exception) {
            if (e is CancellationException || e.stopFormatLookup || e is NativeLimit) throw e
            if (e !is IOException && (e !is IllegalStateException ||
                    e.message !in setOf(UNSUPPORTED, NOT_FOUND, NO_FORMATS, NO_PUBLIC_FORMATS))) throw e
            Result.failure(e)
        }
    }
    permalink.invokeOnCompletion { wake() }
    try {
        val visible = awaitPlayer { missing ->
            if (missing) permalink.start()
            ready.get()
        }
        val result = if (visible != null) {
            permalink.cancel()
            fromPlayer(visible)
        } else {
            if (!permalink.isActive && !permalink.isCompleted) confirm()
            permalink.await().getOrThrow()
        }
        confirm()
        result
    } finally {
        permalink.cancel()
    }
}
