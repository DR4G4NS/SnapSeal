package org.snapseal.nativeapp

import java.net.URI
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

private val linkPattern = Regex("""https://[^\s<>"\u0000-\u001f]+""", RegexOption.IGNORE_CASE)

fun linkIn(text: String): String? {
    val match = linkPattern.find(text)?.value?.trimEnd('.', ',', ';', '!', '?', ']', '}', '»', '”', '\'')
        ?: return null
    val url = if (match.endsWith(')') && match.count { it == ')' } > match.count { it == '(' })
        match.dropLast(1) else match
    return url.takeIf {
        it.length <= 8192 && runCatching {
            val uri = URI(it)
            !uri.host.isNullOrBlank() && uri.userInfo == null && uri.port <= 65535
        }.getOrDefault(false)
    }
}

fun linksIn(text: String): List<String> = linkPattern.findAll(text.take(65536))
    .mapNotNull { linkIn(it.value) }.distinct().take(250).toList()

fun isChannelUrl(url: String): Boolean = runCatching {
    val uri = URI(url)
    (uri.host == "youtube.com" || uri.host.endsWith(".youtube.com")) &&
        Regex("^/(?:@[^/]+|(?:channel|user|c)/[^/]+)(?:/.*)?$").matches(uri.path)
}.getOrDefault(false)

fun isCollectionUrl(url: String): Boolean = runCatching {
    val uri = URI(url)
    isChannelUrl(url) || (uri.host == "youtube.com" || uri.host.endsWith(".youtube.com")) &&
        uri.path == "/playlist" || (uri.host == "soundcloud.com" || uri.host.endsWith(".soundcloud.com")) &&
        "/sets/" in uri.path || uri.host.endsWith(".bandcamp.com") && "/album/" in uri.path ||
        uri.host.contains("palcomp3.", ignoreCase = true) &&
        musicPageLink(url)?.let { it.site == MusicSite.PALCO && it.collection } == true
}.getOrDefault(false)

fun fileTitle(text: String): String = text.replace(Regex("""[\\/:*?"<>|\p{Cntrl}\p{Cf}]"""), " ")
    .replace(Regex("\\s+"), " ").trim(' ', '.').take(70).trimEnd { it.isHighSurrogate() || it == '.' }
    .ifBlank { "SnapSeal" }

fun bytesText(bytes: Long): String = when {
    bytes <= 0 -> ""
    bytes < 1024 * 1024 -> "${(bytes + 1023) / 1024} KB"
    bytes < 1024L * 1024 * 1024 -> String.format(Locale.US, "%.1f MB", bytes / 1048576.0)
    else -> String.format(Locale.US, "%.2f GB", bytes / 1073741824.0)
}

fun durationText(seconds: Int) = when {
    seconds <= 0 -> ""
    seconds < 3600 -> String.format(Locale.US, "%d:%02d", seconds / 60, seconds % 60)
    else -> String.format(Locale.US, "%d:%02d:%02d", seconds / 3600, seconds % 3600 / 60, seconds % 60)
}

data class Clip(
    val url: String, val title: String, val author: String = "", val cover: String = "",
    val seconds: Int = 0, val channelUrl: String = "", val views: Long = 0, val description: String = "",
    val published: String = "", val playlist: Boolean = false, val entryCount: Int = 0,
    val itemIndex: Int = 0, val avatar: String = "", val live: Boolean = false,
    val pageSource: String = "", val automaticName: Boolean = false
) {
    val identity get() = url to itemIndex
}

data class Format(
    val label: String, val selector: String, val audio: Boolean, val bytes: Long = 0,
    val mp3: Boolean = false, val bitrate: Int = 192, val audioLanguage: String = "",
    val subtitle: String = "", val autoSubtitle: Boolean = false, val conversion: String = "",
    val playlistIndex: Int = 0, val selectedAudio: String = "", val pageSource: String = ""
)

data class Source(val url: String, val headers: Map<String, String>, val protocol: String,
                  val hlsVariables: Map<String, String> = emptyMap())
data class VideoVariant(val label: String, val streams: List<Source>, val program: String? = null,
                        val videoId: String = "")
data class SubtitlePart(val url: String, val startMs: Long, val endMs: Long)
data class Subtitle(val language: String, val label: String, val url: String, val auto: Boolean = false,
                    val ext: String = "vtt", val headers: Map<String, String> = emptyMap(),
                    val videos: Set<String> = emptySet(), val parts: List<SubtitlePart> = emptyList(),
                    val hlsVariables: Map<String, String> = emptyMap()) {
    internal fun forVideo(id: String) = videos.isEmpty() || id in videos
}
data class AudioTrack(
    val language: String, val label: String, val source: Source, val id: String, val ext: String = "",
    val videos: Set<String>? = null, val alternateFor: String? = null
) {
    internal fun forVideo(video: String) = videos == null || video in videos
}
data class Chapter(val title: String, val startMs: Long)
data class Comment(
    val author: String, val body: String, val likes: Int, val replies: Int, val avatar: String,
    val id: String = "", val parent: String = "", val channel: String = "", val creator: Boolean = false,
    val pinned: Boolean = false, val heart: Boolean = false, val timestamp: Long = 0L
) {
    // Separate from the value, so equality, copy and diagnostic text never include cursor data.
    internal var discussion: CommentReplies? = null
}
data class Media(
    val clip: Clip, val formats: List<Format>, val streams: List<Source>, val audioStream: Source? = null,
    val variants: List<VideoVariant> = emptyList(), val subtitles: List<Subtitle> = emptyList(),
    val tracks: List<AudioTrack> = emptyList(), val chapters: List<Chapter> = emptyList(),
    val related: List<Clip> = emptyList(), val additional: List<Format> = emptyList(),
    val parts: List<Media> = emptyList(),
    val details: Map<String, FormatDetails> = emptyMap(),
    val nativeStreams: Map<String, NativeStream> = emptyMap(),
    val playbackProgram: String? = null,
    val playbackVideo: String = "",
    val photos: List<Clip> = emptyList(),
    internal val expandableNative: Boolean = false,
    internal val muxedHlsVod: Boolean = false
) {
    private val scopedText = subtitles.any { it.videos.isNotEmpty() }
    internal fun captionsFor(id: String) = if (scopedText) subtitles.filter { it.forVideo(id) }
        .distinctBy { it.language } else subtitles
    internal fun captionsFor(format: Format) = if (format.audio) emptyList() else
        captionsFor(format.selector.substringBefore('+'))
    internal fun playableText(quality: VideoVariant?) = captionsFor(quality?.videoId ?: playbackVideo)
    internal fun hasText(quality: VideoVariant?) = if (scopedText)
        subtitles.any { it.forVideo(quality?.videoId ?: playbackVideo) } else subtitles.isNotEmpty()
    private fun programFor(quality: VideoVariant?) = if (quality == null) playbackProgram else quality.program
    internal fun playableAudio(quality: VideoVariant?): List<AudioTrack> {
        val program = programFor(quality)
        val video = quality?.videoId ?: playbackVideo
        return tracks.filter { manifestScope(it.id) == program && it.forVideo(video) }
    }
    internal fun defaultAudio(quality: VideoVariant?): Source? =
        quality?.streams?.getOrNull(1) ?: audioStream?.takeIf {
            programFor(quality) == playbackProgram &&
                (quality == null || tracks.none { track -> track.source == it && !track.forVideo(quality.videoId) })
        }
}

fun JSONObject.text(key: String): String = optString(key).takeUnless { it == "null" }.orEmpty()
fun JSONArray?.items(): List<JSONObject> = if (this == null) emptyList()
    else (0 until length()).mapNotNull { optJSONObject(it) }

internal class ProtectedMedia : IllegalStateException("Este contenido está protegido.")

object Metadata {
    private fun clip(data: JSONObject, url: String): Clip {
        val art = data.text("thumbnail").ifBlank {
            val covers = data.optJSONArray("thumbnails").items()
            (covers.firstOrNull { it.optInt("width") in 450..800 } ?: covers.lastOrNull())?.text("url").orEmpty()
        }
        return Clip(
            url, data.text("title").ifBlank { URI(url).host },
            data.text("channel").ifBlank { data.text("uploader") },
            linkIn(art).orEmpty(), data.optInt("duration"),
            linkIn(data.text("channel_url")) ?: linkIn(data.text("uploader_url")).orEmpty(),
            data.optLong("view_count"), data.text("description").take(12000), data.text("upload_date"),
            isCollectionUrl(url) || data.text("_type") == "playlist", data.optInt("playlist_count"),
            avatar = listOf("channel_thumbnail", "uploader_avatar", "uploader_thumbnail", "channel_avatar")
                .firstNotNullOfOrNull { field -> linkIn(data.text(field)) }.orEmpty(),
            live = data.optBoolean("is_live") || data.text("live_status") == "is_live"
        )
    }

    fun results(data: JSONObject): List<Clip> = data.optJSONArray("entries").items().mapNotNull {
        val url = linkIn(it.text("webpage_url")) ?: linkIn(it.text("url")) ?: return@mapNotNull null
        clip(it, url)
    }.distinctBy { it.url }

    private val allowedHeaders = listOf("User-Agent", "Referer", "Origin", "Accept", "Accept-Language")
    private fun readSource(row: JSONObject, url: String): Source {
        val headers = row.optJSONObject("http_headers")
        val protocol = row.text("protocol")
        val variables = if (protocol.startsWith("m3u8")) row.hlsVariables() else emptyMap()
        if (headers == null || headers.length() == 0) return Source(url, emptyMap(), protocol, variables)
        return Source(url, allowedHeaders.mapNotNull { k ->
            headers.text(k).takeIf { it.isNotBlank() && '\n' !in it && '\r' !in it }?.let { k to it }
        }.toMap(), protocol, variables)
    }

    private val audioExtensions = setOf("mp3", "m4a", "m4b", "aac", "wav", "flac", "opus", "ogg", "weba", "aiff", "aif", "mka", "alac")
    private val captionKey = Regex("[A-Za-z0-9_-]{1,32}")
    private val webAudio = setOf("WEBM", "OPUS")
    private val mp4Family = setOf("MP4", "MOV", "TS")

    /** Parsed once for this table. Sorting and matching variants must never re-read the
     * JSON or perform a second search for audio for every comparison. */
    private class Input(val row: JSONObject, val source: Source, youtube: Boolean, archive: Boolean) {
        private val rawId = row.text("format_id")
        val id = rawId.takeIf { value ->
            value.isNotEmpty() && value.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' ||
                it == '_' || it == '.' || it == '-' }
        }
        val program = manifestScope(rawId)
        val dash = originalTrackId(rawId).startsWith("dash-")
        private val reported = row.text("ext").lowercase(Locale.ROOT)
        val ext = reported.uppercase(Locale.ROOT)
        val video = row.text("vcodec") != "none" && reported !in audioExtensions
        val codec = row.text("acodec")
        val archiveFile = archive && video && rawId.startsWith("archive-") && row.has("archive_audio")
        val unknownAudio = archiveFile && row.text("archive_audio") == "unknown"
        val audio = codec != "none" && !unknownAudio
        val height = if (youtube && video) row.youtubeFormatHeight() else row.optInt("height")
        val quality = row.optDouble("tbr", 0.0) + row.optDouble("abr", 0.0)
        val size = row.optLong("filesize").takeIf { it > 0 } ?: row.optLong("filesize_approx")
        val bitrate = row.optInt("abr")
        val channels = row.optInt("audio_channels")
        val language = row.text("language")
        val hls = source.protocol.contains("m3u8")
        val manifest = row.text("manifest_url")
        val defaultAudio = row.optBoolean("hls_audio_default")
        val youtubeDefault = youtube && row.optBoolean("youtube_default_audio")
        val alternateFor = if (!youtube || video || source.protocol != "https") null else
            row.text("youtube_alternate_of").takeIf { base ->
                base.length in 1..6 && base.all { it in '0'..'9' } && rawId.startsWith("$base-")
            }
        val group = row.text("hls_audio_group").takeIf { it.isNotBlank() }
            ?.let { Triple(program, manifest, it) }
        var separate: Input? = null
        val muxed get() = audio && separate == null

        fun nativeStream(key: String, budget: NativeDashBudget): NativeStream {
            val container = when (reported) {
                "mp4" -> if (!video) "m4a" else "mp4"
                "m4v" -> "mp4"
                "weba" -> "webm"
                "oga" -> "ogg"
                "ogv" -> if (video) "ogv" else "ogg"
                else -> reported
            }
            val stream = NativeStream(key, source, container, height.coerceAtLeast(0), size.coerceAtLeast(0), video, muxed,
                audioGroup = group?.third.orEmpty(),
                declaredLength = key != "native-file" && size > 0 && row.optLong("filesize") == size)
            return if (source.protocol == "http_dash_segments")
                NativeDashSelection.from(stream, row, budget) ?: stream else stream
        }
    }

    /** A repeated selector must not display one rendition and schedule a different one. */
    private fun unambiguous(inputs: List<Input>): List<Input> {
        val first = HashMap<String, Input>(inputs.size)
        var repeated = false
        val conflicts = mutableSetOf<String>()
        for (input in inputs) {
            val id = input.id ?: continue
            val earlier = first.putIfAbsent(id, input) ?: continue
            repeated = true
            if (earlier.row === input.row) continue
            // A single multiplexed HLS playlist may also be advertised as its
            // own audio rendition. Keep the video without pairing it to itself.
            if (earlier.hls && earlier.source == input.source && earlier.manifest == input.manifest &&
                earlier.group == input.group && earlier.audio && input.audio && earlier.video != input.video) {
                if (input.video) first[id] = input
                continue
            }
            if (earlier.source != input.source || earlier.row.toString() != input.row.toString()) conflicts.add(id)
        }
        if (!repeated) return inputs
        return inputs.filter { it.id == null || (it.id !in conflicts && first[it.id] === it) }
    }

    internal fun captions(data: JSONObject, automatic: Boolean): List<Subtitle> {
        val rows = data.optJSONObject(if (automatic) "automatic_captions" else "subtitles") ?: return emptyList()
        return rows.keys().asSequence().filter { it != "live_chat" && it.matches(captionKey) }
            .mapNotNull { code -> rows.optJSONArray(code)?.preferredCaption(code, automatic) }
            .sortedBy { it.label }.toList()
    }

    private fun JSONArray.preferredCaption(code: String, automatic: Boolean): Subtitle? {
        fun validate(row: JSONObject): Subtitle? {
            if (row.isProtectedMedia()) return null
            val url = publicAsset(row.text("url")) ?: return null
            return row.tableSubtitle(code, url, automatic, allowedHeaders)
        }

        // A language can have several representations before its first usable WebVTT.
        // Defer their URL and header processing until all WebVTT candidates fail.
        for (i in 0 until length()) {
            val row = optJSONObject(i) ?: continue
            if (row.text("ext") == "vtt") validate(row)?.let { return it }
        }
        for (i in 0 until length()) {
            val row = optJSONObject(i) ?: continue
            if (NativeTimedText.supports(row.text("ext"))) validate(row)?.let { return it }
        }
        return null
    }

    fun languageName(code: String, display: String = "es"): String {
        val lang = Locale.forLanguageTag(code.substringBefore("-orig").replace('_', '-'))
        return lang.getDisplayName(Locale.forLanguageTag(display)).ifBlank { code }
            .replaceFirstChar { it.uppercase() }
    }

    private fun JSONObject.isProtectedMedia(): Boolean {
        val flag = text("has_drm")
        return flag.isNotEmpty() && flag != "0" && !flag.equals("false", true)
    }

    /** Multi-video posts reuse a single public URL. Keep the source's 1-based entry numbers. */
    fun post(data: JSONObject, url: String, ffmpeg: Boolean, requested: Int = 0): Media {
        if (data.isProtectedMedia()) throw ProtectedMedia()
        val rows = data.optJSONArray("entries") ?: return read(data, url, ffmpeg)
        var restricted = false
        val parts = buildList {
            for (position in 0 until rows.length()) {
                val row = rows.optJSONObject(position) ?: continue
                val index = row.optInt("playlist_index").takeIf { it > 0 }
                    ?: requested.takeIf { it > 0 && rows.length() == 1 } ?: (position + 1)
                if (requested > 0 && index != requested) continue
                val media = try {
                    read(row, url, ffmpeg)
                } catch (_: ProtectedMedia) {
                    restricted = true
                    continue
                } catch (_: IllegalStateException) {
                    continue
                }
                val label = media.clip.title.ifBlank { data.text("title") }
                val title = if (rows.length() > 1 || index > 1 || data.optInt("playlist_count") > 1)
                    "${fileTitle(label).take(62)} · $index" else label
                add(media.copy(clip = media.clip.copy(title = title, itemIndex = index),
                    formats = media.formats.map { it.copy(playlistIndex = index) },
                    additional = media.additional.map { it.copy(playlistIndex = index) }))
            }
        }
        if (restricted && parts.isEmpty()) throw ProtectedMedia()
        val first = parts.firstOrNull() ?: error(NO_PUBLIC_FORMATS)
        return if (parts.size > 1) first.copy(parts = parts) else first
    }

    fun read(data: JSONObject, url: String, ffmpeg: Boolean): Media {
        val live = data.optBoolean("is_live") || data.text("live_status") == "is_live"
        if (data.isProtectedMedia()) throw ProtectedMedia()
        val supplied = data.optJSONArray("formats").items().ifEmpty { listOf(data) }
        // Validate a complete address once for both playback and transfer.
        // Do not extract a URL substring from a malformed format field.
        val addresses = MediaAddresses()
        val provider = data.text("extractor").ifBlank { data.text("extractor_key") }
        val youtube = provider.equals("youtube", true) || provider.isBlank() && youtubeRequest(url)
        val candidates = unambiguous(supplied.mapNotNull { row ->
            val protocol = row.text("protocol")
            if (live && !protocol.contains("m3u8") || row.isProtectedMedia() || protocol == "mhtml")
                return@mapNotNull null
            val raw = row.text("url")
            if (!raw.startsWith("https://") || addresses.asset(raw) != raw) return@mapNotNull null
            Input(row, readSource(row, raw), youtube, provider == "NativeArchive").takeIf { it.video || it.audio }
        })
        if (candidates.isEmpty() && supplied.any { it.isProtectedMedia() }) throw ProtectedMedia()
        if (live && candidates.isEmpty()) error("Este directo todavía no ha terminado.")
        // The Palco song endpoint lists an untyped HLS playlist ahead of the direct MP3.
        // It is an audio-only item, even when the manifest container is reported as MP4.
        val rows = if (data.text("extractor").equals("PalcoMP3:song", ignoreCase = true)) {
            candidates.filter { !it.video && it.audio }.ifEmpty { candidates }
        } else candidates
        val audio = rows.filter { !it.video && it.audio }
            .sortedWith(compareByDescending<Input> { it.youtubeDefault }.thenByDescending { it.quality })
        fun List<Input>.preferred() = firstOrNull {
            it.ext == "M4A" && it.id != null && it.channels <= 2 && it.source.protocol == "https"
        } ?: firstOrNull { it.ext == "M4A" && it.id != null && it.channels <= 2 }
            ?: firstOrNull { it.ext == "M4A" && it.id != null } ?: firstOrNull { it.id != null }
        val bestAudio = audio.preferred()
        val byProgram = audio.filter { it.group == null }.groupBy { it.program }
        val preferredAudio = byProgram.mapValues { it.value.preferred() }
        val webmAudio = byProgram.mapValues { (_, list) ->
            val compatible = list.filter { it.ext == "WEBM" && it.id != null }
            compatible.firstOrNull { it.channels <= 2 } ?: compatible.firstOrNull()
        }
        // HLS may advertise a separate group while omitting CODECS. Only match
        // renditions of the same manifest and programme.
        val hlsAudio = audio.filter { it.hls && it.manifest.isNotBlank() && it.id != null }
        val grouped = hlsAudio.filter { it.group != null }.groupBy { it.group }
        val groupDefaults = grouped.mapValues { (_, entries) ->
            entries.firstOrNull { it.defaultAudio } ?: entries.first()
        }
        val ungrouped = hlsAudio.filter { it.group == null }.groupBy { it.manifest to it.program }
        fun Input.separateTrack(): Input? {
            if (group != null) return groupDefaults[group]
            if (height <= 0 || codec.isNotEmpty() && codec != "none" || ungrouped.isEmpty()) return null
            val tracks = ungrouped[manifest to program] ?: return null
            val language = this.language.ifBlank { bestAudio?.language.orEmpty() }
            var original: Input? = null
            var fallback: Input? = null
            for (track in tracks) {
                if (track.source.url == source.url) continue
                if (language.isNotBlank() && track.language == language) return track
                if (original == null && track.defaultAudio) original = track
                if (fallback == null && (language.isBlank() || track.language.isBlank())) fallback = track
            }
            return original ?: fallback
        }
        for (row in rows) if (row.hls && row.video) row.separate = row.separateTrack()
        fun Input.companionAudio(): Input? {
            if (archiveFile) return null
            if (separate != null || group != null) return separate
            if (ext == "WEBM") webmAudio[program]?.let { return it }
            return preferredAudio[program]
        }
        // A silent DASH edition remains available even if another document
        // contains sound. Never fall back to a different rendition's audio.
        val soundPrograms = rows.filter { it.audio }.mapTo(mutableSetOf()) { it.program }
        fun Input.silent() = if (archiveFile) !unknownAudio && !this.audio else program !in soundPrograms
        val videos = rows.filter { it.video && (it.archiveFile || it.silent() || it.muxed ||
                ffmpeg && it.companionAudio() != null) }
            .sortedWith(compareByDescending<Input> { it.height }
                .thenByDescending { it.ext == "MP4" }
                .thenByDescending { it.muxed }
                .thenByDescending { it.quality })
        val formats = buildList {
            for (row in videos.distinctBy { it.height to it.ext }) {
                val id = row.id ?: if (rows.size == 1) "best" else continue
                val companion = if (row.muxed) null else row.companionAudio()
                val height = row.height
                val container = when {
                    companion == null -> row.ext
                    row.ext == "WEBM" && companion.ext !in webAudio -> "MKV"
                    row.ext in mp4Family && companion.ext in webAudio -> "MKV"
                    else -> row.ext
                }
                val label = (if (height > 0) "${height}p" else "Original") + " · " + container +
                    if (row.silent()) " · Sin audio" else ""
                val size = if (companion == null) row.size
                    else if (companion.size > 0 && row.size > 0) row.size + companion.size else 0
                add(Format(label, if (companion == null) id else "$id+${companion.id}", false, size))
            }
            for (row in (listOfNotNull(bestAudio) + audio).distinctBy { it.ext }) {
                val rate = row.bitrate
                val label = row.ext + if (rate > 0) " · $rate kbps" else " · Original"
                add(Format(label, row.id ?: "bestaudio", true, row.size))
            }
            if (ffmpeg && rows.any { it.audio } && audio.none { it.ext == "MP3" }) {
                add(Format("MP3 · 192 kbps", "bestaudio/best", true, data.optLong("duration") * 24000, true))
            }
        }
        if (formats.isEmpty()) error(NO_PUBLIC_FORMATS)
        val combined = videos.firstOrNull { it.muxed && it.height <= 1080 }
        val visual = videos.firstOrNull { it.height in 360..1080 } ?: videos.firstOrNull()
        val streams = when {
            combined != null -> listOf(combined)
            visual == null -> listOfNotNull(bestAudio ?: audio.firstOrNull())
            visual.muxed -> listOf(visual)
            else -> listOfNotNull(visual, visual.companionAudio())
        }.map { it.source }
        val variants = videos.distinctBy { it.height }.map { video ->
            val height = video.height
            val stream = video.source
            val parts = if (video.muxed) listOf(stream)
                else listOfNotNull(stream, video.companionAudio()?.source)
            VideoVariant(if (height == 0) "Original" else "${height}p", parts, video.program, video.id.orEmpty())
        }
        val groupVideos = videos.filter { it.group != null }
            .groupBy { it.group }.mapValues { (_, entries) -> entries.mapNotNull { it.id }.toSet() }
        // The same language often has separate AAC and Opus representations.
        // Limit each DASH rendition to the video IDs that accept its container.
        val dashVideos = videos.filter { it.dash }
            .groupBy { it.program }.mapValues { (_, rows) ->
                rows.groupBy { it.companionAudio()?.ext }
                    .mapValues { (_, entries) -> entries.mapNotNull { it.id }.toSet() }
            }
        val trackLabels = mutableMapOf<String, String>()
        val tracks = audio.sortedWith(compareByDescending<Input> { it.ext == "M4A" }
            .thenByDescending { it.channels <= 2 })
            .mapNotNull { row ->
                val code = row.language.ifBlank { return@mapNotNull null }
                val stream = row.source
                val id = row.id ?: return@mapNotNull null
                val dash = row.dash
                val members = row.group?.let { groupVideos[it].orEmpty() } ?:
                    if (dash) dashVideos[row.program]?.let { it[row.ext].orEmpty() } else null
                val name = trackLabels.getOrPut(code) { languageName(code) }
                val channels = row.channels
                val label = buildString {
                    append(name)
                    if (dash && members == null) append(" · ").append(row.ext)
                    if (dash && channels in 3..64) append(" · $channels canales")
                }
                AudioTrack(code, label, stream, id, row.ext, members, row.alternateFor)
            }.distinctBy { Triple(manifestScope(it.id), it.videos, it.language to it.label) }
        val subtitles = (captions(data, false) + manifestSubtitles(videos.map { it.row }) + captions(data, true))
            .distinctBy { it.language to it.videos }
        val chapters = data.optJSONArray("chapters").items().map {
            Chapter(it.text("title"), (it.optDouble("start_time", 0.0) * 1000).toLong())
        }
        val extra = buildList {
            if (ffmpeg && rows.any { it.audio }) {
                val rates = if (youtubeRequest(url)) listOf(70, 128, 160, 256, 320) else listOf(128, 160, 256, 320)
                if (audio.none { it.ext == "MP3" }) for (rate in rates) {
                    add(Format("MP3 · $rate kbps", "bestaudio/best", true,
                        data.optLong("duration") * rate * 125, true, rate))
                }
                if (audio.none { it.ext == "M4A" })
                    add(Format("M4A · AAC", "bestaudio/best", true, conversion = "m4a"))
                add(Format("Opus · 128 kbps", "bestaudio/best", true, conversion = "opus", bitrate = 128))
            }
            for (row in audio.distinctBy { it.ext to it.bitrate }) {
                if (row.id == null) continue
                val label = when {
                    row.bitrate > 0 -> "${row.ext} · ${row.bitrate} kbps"
                    // A known-rate derivative can precede a VBR original when
                    // the catalogue gives no duration for the recording.
                    row.ext == "MP3" && row.id.startsWith("archive-") &&
                        data.text("extractor") == "NativeArchive" &&
                        row.row.optBoolean("archive_original") -> "MP3 · Original"
                    else -> continue
                }
                val choice = Format(label, row.id, true, row.size)
                if (formats.none { it.label == choice.label }) add(choice)
            }
        }
        val sourcesById = HashMap<String, JSONObject>(rows.size)
        val streamsById = LinkedHashMap<String, NativeStream>(rows.size)
        val dashBudget = NativeDashBudget()
        for (row in rows) {
            // The anonymous, single audio row is offered as "bestaudio".
            // Keep the same key for both its details and its transfer.
            val id = row.id ?: if (rows.size != 1) continue else if (row.video) "best" else "bestaudio"
            sourcesById[id] = row.row
            streamsById[id] = row.nativeStream(id, dashBudget)
        }
        val details = (formats + extra).associate { it.label to formatDetails(it, sourcesById) }
        val audioForPlayback = when {
            combined != null -> if (combined.group == null) preferredAudio[combined.program]
                else grouped[combined.group]?.preferred()
            visual == null -> bestAudio
            else -> visual.companionAudio()
        }
        return Media(clip(data, url), formats, streams, audioForPlayback?.source, variants, subtitles,
            tracks, chapters, data.optJSONArray("related_videos").items().mapNotNull {
                linkIn(it.text("url"))?.let { url -> clip(it, url) }
            }, extra, details = details, nativeStreams = streamsById,
            playbackProgram = (combined ?: visual ?: bestAudio)?.program,
            playbackVideo = (combined ?: visual)?.id.orEmpty())
    }
}

/** Never present a muxed source as if it supported replacing its audio in-place. */
fun Format.withOptions(track: AudioTrack?, captions: Subtitle?): Format? {
    if (!audio && captions != null && !captions.forVideo(selector.substringBefore('+'))) return null
    val ytFormat = when {
        track == null -> selector
        audio && (mp3 || conversion.isNotEmpty()) -> track.id
        audio && selector == track.id -> selector
        audio && selector == track.alternateFor && label.substringBefore(" · ") == track.ext -> track.id
        audio && originalTrackId(selector).startsWith("dash-") && originalTrackId(track.id).startsWith("dash-") &&
            manifestScope(selector) == manifestScope(track.id) && label.substringBefore(" · ") == track.ext -> track.id
        !audio && '+' in selector && track.forVideo(selector.substringBefore('+')) &&
            manifestScope(selector.substringBefore('+')) == manifestScope(track.id) &&
            (track.ext in setOf("M4A", "MP4", "MP3", "AAC") && label.endsWith("MP4") ||
            track.ext == "WEBM" && label.endsWith("WEBM") || label.endsWith("MKV")) ->
            selector.substringBefore('+') + "+" + track.id
        else -> return null
    }
    // A different audio stream invalidates the original pair's reported size.
    val total = if (ytFormat != selector && !mp3 && conversion.isEmpty()) 0L else bytes
    return copy(selector = ytFormat, bytes = total, audioLanguage = track?.language.orEmpty(),
        selectedAudio = track?.id.orEmpty(), subtitle = if (audio) "" else captions?.language.orEmpty(),
        autoSubtitle = !audio && captions?.auto == true)
}
