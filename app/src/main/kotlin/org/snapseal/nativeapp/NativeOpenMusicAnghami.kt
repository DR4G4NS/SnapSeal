package org.snapseal.nativeapp

import java.net.URI
import java.time.Duration
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.nodes.Document

/** Only files which the verified publication explicitly authorizes for download.
 * A player tag, cover, Open Graph audio or short sample alone cannot supply one. */
internal data class OpenMusicFile(val url: String, val ext: String, val audio: Boolean, val height: Int,
                                  val bytes: Long = 0)

internal fun OpenMusicPage.downloadDocument(): JSONObject? {
    if (origin.service != OpenMusicService.ANGHAMI || origin.kind !in setOf("song", "video", "episode") ||
        downloads.isEmpty() || preview != null) return null
    val formats = JSONArray()
    for (file in downloads) {
        val identity = if (origin.kind == "episode") "-" + manifestId(origin.id, file.url) else ""
        val selector = "anghami-${origin.kind}-${origin.id}-${file.height}-${file.ext}$identity"
        formats.put(JSONObject().put("format_id", selector).put("protocol", "https")
            .put("url", file.url).put("ext", file.ext).put("height", file.height)
            .put("vcodec", if (file.audio) "none" else "unknown").put("acodec", "unknown")
            .apply { if (file.bytes > 0) put("filesize", file.bytes) })
    }
    return JSONObject().put("id", origin.id).put("title", title).put("extractor", "Anghami")
        .put("webpage_url", origin.url).put("uploader", artist).put("duration", seconds).put("formats", formats)
        .apply {
            if (origin.kind == "episode") {
                // NativePlan can otherwise refresh by the label "MP3" alone.
                val files = downloads.map { it.url }.sorted().toTypedArray()
                identifyManualPlayer("native-manual-" + manifestId("anghami-episode", origin.id, *files))
            }
        }
}

internal val anghamiSampleMarker = Regex(
    """(?i)(?:^|[^a-z])(?:preview|sample|trailer|teaser|excerpt|snippet|avance|prévia)(?:[^a-z]|$)"""
)
private val audioKinds = setOf("mp3", "m4a", "aac", "ogg", "opus", "flac", "wav")
private val videoKinds = setOf("mp4", "webm", "mov")
private val permit = listOf("allowDownload", "downloadEnabled", "isDownloadable", "canDownload", "downloadable")
private val sampleFlags = listOf("isPreview", "preview", "previewOnly", "isPreviewOnly", "isSample",
    "isTrailer", "isExcerpt", "isTeaser")
private val optionalPlayerTags = "aside,nav,footer,template,[data-recommendations],.related,.recommendations"
internal fun JSONObject.anghamiSample() =
    sampleFlags.any { text(it).trim().lowercase() in setOf("true", "1", "yes") }

internal fun JSONObject.guardPublication() {
    socialGuard(this)
    if (permit.any { text(it).lowercase() in setOf("false", "0", "no", "disabled") } ||
        listOf("requiresSubscription", "ageVerificationRequired", "isPremium", "subscriptionRequired",
            "isExclusive", "downloadDisabled").any { text(it).trim().lowercase() in setOf("true", "1", "yes") })
        throw ProtectedMedia()
}

private fun JSONObject.typeName() = text("@type").substringAfterLast('/')
private fun JSONObject.lengthSeconds(): Int {
    val raw = text("duration")
    val seconds = raw.toLongOrNull() ?: runCatching { Duration.parse(raw).seconds }.getOrNull()
    return seconds?.takeIf { it in 1..86_400 }?.toInt() ?: 0
}

internal fun OpenMusicLink.anghamiFile(raw: String, height: Int, type: String,
                                       mime: String = "", publisher: String? = null): OpenMusicFile? {
    val value = screenAsset(raw) ?: return null
    val uri = URI(value)
    val host = uri.host.lowercase()
    if (host != "anghami.com" && !host.endsWith(".anghami.com") &&
        !(kind == "episode" && host == publisher) || uri.port !in setOf(-1, 443) ||
        uri.rawPath != uri.path || uri.normalize().path != uri.path ||
        uri.rawQuery != null || uri.fragment != null || anghamiSampleMarker.containsMatchIn(host + uri.path) ||
        !publicVideoPath(uri) || uri.path.split('/').any { it.lowercase() in setOf("api", "redirect", "go") } ||
        mediaUrl(value) != value || linkIn(value) != value) return null
    val ext = uri.path.substringAfterLast('.', "").lowercase()
    val audio = ext in audioKinds
    if (!audio && ext !in videoKinds || kind == "video" && audio || kind == "song" && !audio) return null
    if (audio && type in setOf("VideoObject", "MusicVideoObject") ||
        !audio && type in setOf("AudioObject", "MusicRecording")) return null
    val contentType = mime.substringBefore(';').trim().lowercase()
    if (contentType.isNotBlank() && contentType != (if (audio) "audio/$ext" else "video/$ext")) {
        val types = when (ext) {
            "mp3" -> setOf("audio/mpeg")
            "m4a" -> setOf("audio/mp4", "audio/x-m4a")
            "ogg", "opus" -> setOf("audio/ogg")
            "mov" -> setOf("video/quicktime")
            else -> emptySet()
        }
        if (contentType !in types) return null
    }
    return OpenMusicFile(value, ext, audio, if (audio) 0 else height.takeIf { it in 90..8640 } ?: 0)
}

/** The canonical document was checked by openMusicPage. Require a second binding to the
 * exact publication before using a download action, never a neighbouring album or playlist. */
internal fun anghamiPage(origin: OpenMusicLink, doc: Document, meta: (String) -> String,
                         episode: AnghamiEpisode? = null): OpenMusicPage? {
    val kinds = when (origin.kind) {
        "video" -> setOf("VideoObject", "MusicVideoObject")
        "song" -> setOf("AudioObject", "MusicRecording")
        "episode" -> setOf("AudioObject", "VideoObject", "PodcastEpisode")
        else -> emptySet()
    }
    val widgets = mutableSetOf<String>()
    fun widget(raw: String) { NativeOpenMusic.officialPlayer(origin, raw)?.let(widgets::add) }
    widget(meta("twitter:player"))
    for (frame in doc.select("iframe[src]").take(16)) {
        if (frame.episodeArea() && frame.closest(optionalPlayerTags) == null) widget(frame.absUrl("src"))
    }
    episode?.item?.let { widget(it.text("embedUrl")) }
    val matches = mutableListOf<JSONObject>()
    if (episode != null) episode.item?.let(matches::add)
    else for (script in doc.select("script[type=application/ld+json]").take(12)) {
        if (script.closest(optionalPlayerTags) != null) continue
        val root = socialJson(script.data().trim())
        val rows = when (root) {
            is JSONObject -> listOf(root) + root.optJSONArray("@graph").items()
            is JSONArray -> root.items()
            else -> continue
        }
        for (row in rows.take(80)) {
            val item = row.optJSONObject("mainEntity") ?: row
            if (item.typeName() !in kinds) continue
            val url = item.text("url").ifBlank { item.text("mainEntityOfPage") }
            if (!origin.identifies(NativeOpenMusic.link(url))) continue
            if (row !== item) row.guardPublication()
            item.guardPublication()
            matches += item
        }
    }
    val asserted = matches.singleOrNull()
    val title = asserted.socialValue("name").ifBlank { meta("og:title") }
        .ifBlank { meta("twitter:title") }.ifBlank { episode?.title.orEmpty() }.musicLabel()
    if (title.isBlank()) return null
    val author = artistLabel(asserted?.opt("byArtist") ?: asserted?.opt("author")).ifBlank {
        meta("author").musicLabel().ifBlank { episode?.author.orEmpty() }
    }
    val duration = if (kinds.isEmpty()) 0 else asserted?.lengthSeconds()?.takeIf { it > 0 } ?:
        listOf("music:duration", "og:video:duration", "video:duration").firstNotNullOfOrNull {
            meta(it).toIntOrNull()?.takeIf { seconds -> seconds in 1..86_400 }
        } ?: 0
    val files = mutableListOf<OpenMusicFile>()
    val previews = mutableSetOf<String>()
    fun consider(item: JSONObject, inherited: Boolean = false) {
        item.guardPublication()
        val length = item.lengthSeconds()
        val path = item.text("contentUrl")
        for (key in listOf("previewUrl", "sampleUrl", "trailerUrl")) previews.add(item.text(key))
        if (item.anghamiSample() || anghamiSampleMarker.containsMatchIn(item.text("name")) ||
            duration > 0 && length > 0 && length + 1 < duration) {
            previews.add(path)
            return
        }
        widget(item.text("embedUrl"))
        val allowed = inherited || permit.any { item.optBoolean(it) }
        fun add(raw: String, mediaType: String = "") {
            val type = if (episode == null) item.typeName() else item.episodeType().orEmpty()
            val mime = mediaType.ifEmpty { item.socialValue("encodingFormat") }
            origin.anghamiFile(raw, item.optInt("height"), type, mime)?.let(files::add)
        }
        if (allowed) add(path)
        val actions = item.optJSONArray("potentialAction")?.items()
            ?: listOfNotNull(item.optJSONObject("potentialAction"))
        for (action in actions.take(12)) {
            if (!action.schemaType("DownloadAction")) continue
            if (episode != null && !origin.episodeDownloadAction(action)) continue
            action.guardPublication()
            val target = action.opt("target")
            val address = when (target) {
                is String -> target
                is JSONObject -> target.socialValue("url", "urlTemplate")
                else -> ""
            }
            if (target is JSONObject) target.guardPublication()
            if (address.isNotBlank() && (path.isBlank() || path == address) &&
                !anghamiSampleMarker.containsMatchIn(action.text("name")) &&
                !action.anghamiSample()) add(address,
                (target as? JSONObject).socialValue("encodingFormat").ifBlank { action.socialValue("encodingFormat") })
        }
    }
    if (kinds.isNotEmpty() && matches.size <= 1 && !anghamiSampleMarker.containsMatchIn(title) &&
        episode?.allowFiles != false &&
        asserted?.anghamiSample() != true) {
        if (asserted != null) {
            consider(asserted)
            val allowed = permit.any { asserted.optBoolean(it) }
            val names = if (episode == null) listOf("audio", "video", "associatedMedia")
                else listOf("audio", "video", "associatedMedia", "encoding")
            for (name in names) {
                val array = asserted.optJSONArray(name)
                if (array != null && array.length() > 16) throw NativeLimit()
                val options = array?.items() ?: listOfNotNull(asserted.optJSONObject(name))
                for (media in options) {
                    if (episode != null) {
                        if (media.episodeType() !in setOf("AudioObject", "VideoObject") ||
                            origin.matchesEpisode(media) == false) continue
                    } else if (media.typeName() !in kinds || media.has("url") &&
                        !origin.identifies(NativeOpenMusic.link(media.text("url")))) continue
                    consider(media, allowed)
                }
            }
        }
        val identity = "data-${origin.kind}-id"
        for (action in doc.select("a[download][href]").take(32)) {
            if (hiddenMediaElement(action) || action.closest(optionalPlayerTags) != null ||
                episode != null && !origin.episodeOwner(action)) continue
            val owner = action.closest("[data-song-id],[data-video-id],[data-episode-id]") ?: continue
            if (owner.attr(identity) != origin.id) continue
            if (action.closest("[data-download-disabled=true],[data-allow-download=false],[data-downloadable=false]," +
                "[data-download-enabled=false],[data-can-download=false]," +
                "[data-requires-login=true],[data-subscription-required=true],[data-drm]") != null) throw ProtectedMedia()
            if (action.closest("[disabled],[aria-disabled=true],[inert],[data-preview=true],[data-is-preview=true]") != null)
                continue
            val label = listOf(action.text(), action.attr("download"), action.attr("aria-label"), action.attr("title"))
            if (label.any(anghamiSampleMarker::containsMatchIn)) continue
            origin.anghamiFile(action.absUrl("href"), action.attr("data-height").toIntOrNull() ?: 0, "",
                action.attr("type"))
                ?.let(files::add)
        }
    }
    val unique = files.distinct().filterNot { it.url in previews }.groupBy { it.ext to it.height }
        .values.mapNotNull { it.singleOrNull() }.take(16)
    // A refused or ambiguous source must never cause a second request.
    val feed = if (episode?.allowFiles == true && asserted != null && files.isEmpty() &&
        previews.none(String::isNotBlank) && !anghamiSampleMarker.containsMatchIn(title) &&
        !asserted.anghamiSample() &&
        listOf("contentUrl", "potentialAction", "audio", "video", "associatedMedia", "encoding")
            .none(asserted::has) &&
        doc.select("a[download][href]").none { origin.episodeOwner(it) })
        AnghamiEpisodeFeed.declared(doc, asserted) else null
    return OpenMusicPage(origin, title, author, duration, player = widgets.singleOrNull(), downloads = unique,
        episodeFeed = feed)
}
