package org.snapseal.nativeapp

private val directMediaExtensions = setOf(
    "mp4", "m4a", "m4b", "mp3", "aac", "webm", "mkv", "ogg", "ogv", "opus", "flac", "wav", "mov", "ts", "avi", "flv"
)

/** The in-memory transfer graph is discarded after parsing. A queued item keeps stable IDs only. */
data class NativeStream(
    val id: String, val source: Source, val ext: String, val height: Int = 0,
    val size: Long = 0L, val video: Boolean = false, val audio: Boolean = false,
    val rangeTag: String? = null, val audioGroup: String = "",
    val declaredLength: Boolean = false,
    internal val adapterDash: NativeDashSelection? = null
) {
    val hls get() = source.protocol.startsWith("m3u8")
    val direct get() = (source.protocol.isEmpty() || source.protocol == "https") && ext in directMediaExtensions
    internal val playableKind get() = NativeKind(ext, !video)
}

internal data class NativePlan(
    val clip: Clip, val format: Format, val primary: NativeStream,
    val second: NativeStream?, val captions: Subtitle?, val convertTo: String, val chapters: List<Chapter> = emptyList()
) {
    val split get() = second != null
    val estimatedBytes get() = if (primary.size > 0 && (second == null || second.size > 0))
        primary.size + (second?.size ?: 0L) else 0L
}

private val maxHeight = Regex("""height<=\??(\d{2,5})""")

/** Fresh provider rows may reuse their opaque IDs for another quality. Keep
 * the displayed pair, including an explicit language change, or fail closed. */
private fun Media.matchesDashChoice(choice: Format): Boolean {
    if (choice.audio) {
        if (choice.mp3 || choice.conversion.isNotEmpty()) return true
        return (formats + additional).any {
            it.audio && it.selector == choice.selector && it.label == choice.label
        }
    }
    val video = choice.selector.substringBefore('+')
    val offered = formats.singleOrNull {
        !it.audio && it.label == choice.label && it.selector.substringBefore('+') == video
    } ?: return false
    if (choice.selectedAudio.isBlank()) return offered.selector == choice.selector
    val track = tracks.singleOrNull {
        it.id == choice.selectedAudio && it.language == choice.audioLanguage
    } ?: return false
    return offered.withOptions(track, null)?.selector == choice.selector
}

/** Both a precise choice and a batch ceiling must resolve against the fresh set of streams. */
internal fun Media.nativePlan(option: Format, canConvert: Boolean): NativePlan? {
    if (clip.live || nativeStreams.isEmpty()) return null
    if (option.playlistIndex > 0 && clip.itemIndex > 0 && option.playlistIndex != clip.itemIndex) return null
    // Refuse incompatible selections before refresh can rebind them by label.
    if ('+' in option.selector && manifestScope(option.selector.substringBefore('+')) !=
        manifestScope(option.selector.substringAfter('+'))) return null
    val codec = if (option.mp3) "mp3" else option.conversion
    if (codec.isNotEmpty() && (codec !in setOf("m4a", "opus", "mp3") || !canConvert)) return null
    if (option.subtitle.isNotEmpty() && (!canConvert || option.audio)) return null
    if (nativeStreams[option.selector.substringBefore('+')]?.adapterDash != null &&
        !matchesDashChoice(option)) return null
    fun streams(choice: Format): List<NativeStream>? {
        val ids = choice.selector.split('+')
        if (ids.size !in 1..2) return null
        val nodes = ids.map { nativeStreams[it] ?: return null }
        if (nodes.any { !(it.direct || (it.hls || it.source.protocol == "dash") && canConvert) }) return null
        if (nodes.size == 2 && !nodes.first().sameDashOffer(nodes[1])) return null
        if (nodes.size == 2 && (!canConvert || !nodes.first().video || nodes[1].video || !nodes[1].audio ||
            manifestScope(nodes[0].id) != manifestScope(nodes[1].id) || nodes[0].audioGroup != nodes[1].audioGroup))
            return null
        if (nodes.size == 2 && originalTrackId(nodes.first().id).startsWith("dash-") &&
            tracks.firstOrNull { it.id == nodes[1].id }?.forVideo(nodes.first().id) == false) return null
        return nodes
    }

    val available = (formats + additional).filter { !it.mp3 && it.conversion.isEmpty() }
    // CDNs can rotate the host and path as well as the query string. After a queued
    // item expires, rebind only an unambiguous choice from this very same publication.
    val sameEntry = clip.itemIndex == option.playlistIndex &&
        option.pageSource.isNotBlank() && option.pageSource == clip.pageSource
    if (option.pageSource.isNotBlank() && !sameEntry) return null
    val replacement by lazy(LazyThreadSafetyMode.NONE) {
        (formats + additional).singleOrNull {
            it.label == option.label && it.audio == option.audio && it.mp3 == option.mp3 &&
                it.conversion == option.conversion && it.bitrate == option.bitrate &&
                it.playlistIndex == option.playlistIndex && it.pageSource == option.pageSource
        }
    }
    val desiredAudio = option.selectedAudio.takeIf { it.isNotEmpty() }?.let { id ->
        tracks.firstOrNull { it.id == id && it.language == option.audioLanguage }
            ?: tracks.singleOrNull {
                sameEntry && it.language == option.audioLanguage && it.language.isNotBlank() &&
                    (!originalTrackId(id).startsWith("dash-") || replacement?.withOptions(it, null) != null)
            }
            ?: return null
    }
    val direct = streams(option)?.takeIf { desiredAudio == null || it.last().id == desiredAudio.id }
    // An Archive selector is the identity of an exact filename. A new
    // derivative with the same bitrate or resolution is a different file.
    if (direct == null && clip.pageSource.startsWith("native-archive-") &&
        option.selector.startsWith("archive-")) return null
    // A different SoundCloud file can have the same bitrate and label.
    // Only legacy extension-based selectors may use the old label match.
    if (direct == null && option.selector.startsWith("music-sc-file-")) return null
    val renewed = if (direct != null || !sameEntry) null else {
        replacement?.withOptions(desiredAudio, null)?.let { streams(it) }
    }
    val selected = when {
        direct != null -> direct
        renewed != null -> renewed
        option.selectedAudio.isNotBlank() -> return null
        option.audio && option.selector in setOf("bestaudio", "bestaudio/best", "ba", "ba/b") -> {
            val raw = available.asSequence().filter { it.audio }.mapNotNull { streams(it) }
                .firstOrNull { it.size == 1 && it.first().audio }
            raw ?: if (codec.isNotEmpty()) available.asSequence().filterNot { it.audio }
                .mapNotNull { streams(it) }.mapNotNull { it.lastOrNull { row -> row.audio } }
                .minByOrNull { it.height.takeIf { height -> height > 0 } ?: Int.MAX_VALUE }
                ?.let(::listOf) else null
        }
        !option.audio && (option.selector in setOf("best", "b", "bv", "bv*+ba/b/bv", "b/bv") ||
            option.selector.startsWith("bv[height") || option.selector.startsWith("b[height")) -> {
            val limit = maxHeight.find(option.selector)?.groupValues?.get(1)?.toIntOrNull() ?: Int.MAX_VALUE
            available.asSequence().filterNot { it.audio }.mapNotNull { streams(it) }
                .filter { it.first().video && it.first().height <= limit }
                .maxByOrNull { it.first().height }
        }
        else -> null
    } ?: return null
    val first = selected.first()
    if (option.selector == "music-sc-mp3" && option.audio && codec.isEmpty()) {
        // Legacy direct SoundCloud MP3s stored only a measured response
        // length (or zero). Never compare against a new bitrate estimate.
        if (available.none { it.selector == first.id && it.audio && it.label == option.label }) return null
        if (option.bytes > 0 && first.declaredLength && first.size > 0 && option.bytes != first.size) return null
    }
    if (option.audio && (!first.audio || first.video && codec.isEmpty())) return null
    if (!option.audio && !first.video) return null
    val subtitle = if (option.subtitle.isEmpty()) null else captionsFor(first.id).firstOrNull {
        it.language == option.subtitle && it.auto == option.autoSubtitle
    } ?: return null
    return NativePlan(clip, option, first, selected.getOrNull(1), subtitle, codec, chapters)
}
