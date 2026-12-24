package org.snapseal.nativeapp

import java.net.URI
import java.net.URLEncoder
import java.util.Base64
import java.util.Locale
import org.json.JSONObject

enum class Category(val label: String, val filter: Int) {
    ALL("Todos", 0), VIDEO("Vídeos", 1), PLAYLIST("Listas", 3), CHANNEL("Canales", 2),
    SHORTS("Shorts", 9), MUSIC("Música", 0)
}

enum class SearchProvider { YOUTUBE, SOUNDCLOUD }

data class QueryFilters(
    val category: Category = Category.VIDEO,
    val date: Int = 0,
    val duration: Int = 0,
    val order: Int = 0,
    val hd: Boolean = false,
    val captions: Boolean = false,
    val provider: SearchProvider = SearchProvider.YOUTUBE
) {
    fun url(query: String): String {
        val q = URLEncoder.encode(query.trim().take(240), "UTF-8")
        if (provider == SearchProvider.SOUNDCLOUD) return "https://soundcloud.com/search/sounds?q=$q"
        if (category == Category.MUSIC)
            return "https://music.youtube.com/search?q=$q&sp=" + URLEncoder.encode(SONG_FILTER, "UTF-8")
        // Public search filters, represented by YouTube as a base64 protobuf.
        val filters = mutableListOf<Byte>()
        fun flag(field: Int, value: Int) {
            if (value > 0) {
                filters.add((field * 8).toByte())
                filters.add(value.toByte())
            }
        }
        flag(1, date)
        flag(2, category.filter)
        flag(3, duration)
        if (hd) flag(4, 1)
        if (captions) flag(5, 1)
        val data = mutableListOf<Byte>()
        if (order > 0) { data.add(8); data.add(order.toByte()) }
        data.add(18)
        data.add(filters.size.toByte())
        data.addAll(filters)
        val token = URLEncoder.encode(Base64.getEncoder().encodeToString(data.toByteArray()), "UTF-8")
        return "https://www.youtube.com/results?search_query=$q&sp=$token"
    }
}

fun Clip.encodeClip() = JSONObject().apply {
    put("url", url); put("title", title); put("author", author)
    // Live status is transient. The extractor verifies the page again when it is opened.
    put("cover", cover); put("seconds", seconds); put("channel", channelUrl)
    if (pageSource.isNotBlank()) put("pageSource", pageSource)
    if (automaticName) put("autoName", true)
    put("views", views); put("published", published); put("playlist", playlist); put("count", entryCount); put("index", itemIndex)
}

fun decodeClip(row: JSONObject) = Clip(
    row.text("url"), row.text("title"), row.text("author"), row.text("cover"),
    row.optInt("seconds"), row.text("channel"), row.optLong("views"),
    published = row.text("published"), playlist = row.optBoolean("playlist"), entryCount = row.optInt("count"), itemIndex = row.optInt("index"),
    automaticName = row.optBoolean("autoName"),
    pageSource = row.text("pageSource").takeIf {
        it.matches(Regex("[a-z0-9-]{1,40}")) ||
            it.startsWith("spotlight-") && it.removePrefix("spotlight-") == Spotlight.id(row.text("url"))
    }.orEmpty()
)

fun Clip.channel(): Clip? = when {
    isChannelUrl(url) -> this
    channelUrl.isNotEmpty() -> Clip(channelUrl, author.ifBlank { "Canal" }, author, cover = avatar, playlist = true)
    else -> null
}

fun String.listLink(): String? {
    if (isCollectionUrl(this)) return this
    val uri = runCatching { URI(this) }.getOrNull() ?: return null
    val name = uri.host?.lowercase(Locale.ROOT) ?: return null
    if (name != "youtu.be" && name != "youtube.com" && !name.endsWith(".youtube.com")) return null
    val key = uri.rawQuery.orEmpty().split('&').firstOrNull { it.startsWith("list=") }?.substringAfter('=')
    return key?.takeIf { it.matches(Regex("[A-Za-z0-9_-]{2,100}")) }
        ?.let { "https://www.youtube.com/playlist?list=$it" }
}

data class CollectionPage(
    val title: String, val author: String, val description: String, val cover: String,
    val clips: List<Clip>, val count: Int = 0, val received: Int = clips.size
)

fun suggestedName(url: String): String = runCatching {
    val uri = URI(url)
    val id = uri.rawQuery.orEmpty().split('&').firstOrNull { it.startsWith("v=") }?.drop(2)
    if (youtubeRequest(url) && id?.matches(Regex("[A-Za-z0-9_-]{11}")) == true) "YouTube · $id"
    else uri.path.substringAfterLast('/').substringBeforeLast('.').ifBlank { uri.host }
}.getOrNull() ?: "SnapSeal"

internal fun resolvedFileTitle(json: String): String? {
    if (json.length !in 3..8192 || !json.startsWith('"') || !json.endsWith('"')) return null
    val value = runCatching { org.json.JSONTokener(json).nextValue() as? String }.getOrNull() ?: return null
    return value.takeUnless { it.isBlank() || it == "NA" || "://" in it }?.let(::fileTitle)
}

fun batchFormats(canConvert: Boolean): List<Format> = buildList {
    add(Format("Mejor vídeo disponible", if (canConvert) "bv*+ba/b/bv" else "b/bv", false))
    for (height in listOf(2160, 1440, 1080, 720, 480, 360, 240, 144)) {
        // Explicit resolutions take precedence. A direct MP4 may not advertise its height.
        val combined = "b[height<=$height][ext=mp4]/b[height<=$height]/b[height<=?$height]"
        val split = "bv[height<=$height][ext=mp4]+ba[ext=m4a]/bv[height<=$height]+ba"
        add(Format("Hasta ${height}p", if (canConvert) "$split/$combined/bv[height<=$height]" else "$combined/bv[height<=$height]", false))
    }
    add(Format("Mejor audio disponible", "ba", true))
    if (canConvert) {
        add(Format("M4A · AAC", "ba/b", true, conversion = "m4a"))
        add(Format("Opus · 160 kbps", "ba/b", true, bitrate = 160, conversion = "opus"))
        for (rate in listOf(128, 160, 192, 256, 320)) {
            add(Format("MP3 · $rate kbps", "ba/b", true, mp3 = true, bitrate = rate))
        }
    }
}

/** The web results for the Shorts filter use a dedicated shelf, skipped by flat playlists. */
fun parseShorts(html: String, restricted: Boolean = false): List<Clip> {
    val marker = "\"shortsLockupViewModel\":"
    val result = mutableListOf<Clip>()
    var cursor = 0
    while (result.size < 50) {
        val index = html.indexOf(marker, cursor)
        if (index < 0) break
        cursor = index + marker.length
        val row = runCatching {
            org.json.JSONTokener(html.substring(cursor, minOf(html.length, cursor + 120000)))
                .nextValue() as JSONObject
        }.getOrNull() ?: continue
        if (row.optBoolean("isPrivate") || !row.optBoolean("isPlayable", true) ||
            restricted && !row.optBoolean("isFamilySafe", true)) continue
        val id = row.optJSONObject("onTap")?.optJSONObject("innertubeCommand")
            ?.optJSONObject("reelWatchEndpoint")?.text("videoId")
            ?: row.text("entityId").substringAfter("shorts-shelf-item-")
        if (!id.matches(Regex("[A-Za-z0-9_-]{11}"))) continue
        val meta = row.optJSONObject("overlayMetadata")
        val title = meta?.optJSONObject("primaryText")?.text("content").orEmpty()
        val detail = meta?.optJSONObject("secondRow")?.optJSONArray("metadataParts")
            ?.optJSONObject(0)?.optJSONObject("text")?.text("content").orEmpty()
        val art = row.optJSONObject("thumbnailViewModel")?.optJSONObject("thumbnailViewModel")
            ?.optJSONObject("image")?.optJSONArray("sources")?.optJSONObject(0)?.text("url")
        val avatar = row.optJSONObject("avatar")?.optJSONObject("avatarViewModel")
            ?.optJSONObject("image")?.optJSONArray("sources")?.optJSONObject(0)?.text("url")
        result += Clip("https://www.youtube.com/shorts/$id", title.ifBlank { "Shorts" }, detail,
            linkIn(art.orEmpty()) ?: "https://i.ytimg.com/vi/$id/hqdefault.jpg",
            avatar = linkIn(avatar.orEmpty()).orEmpty())
    }
    return result.distinctBy { it.url }
}
