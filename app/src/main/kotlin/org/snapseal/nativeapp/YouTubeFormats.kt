package org.snapseal.nativeapp

import org.json.JSONObject

/** Only an individual public YouTube page with a canonical ID can use the
 * reduced adapter query. A different source key keeps both offers valid
 * while a user is picking an option from the expanded page. */
internal const val WATCH_OFFER = "youtube-public"
internal val Media.canExpandFormats get() = clip.pageSource == WATCH_OFFER || expandableNative

/** An exact, remembered format can use the short lookup. An explicit
 * language or subtitle request still needs the complete track list. */
internal class YouTubeFormatPreferences(
    private val label: String, audio: String, subtitles: String
) {
    val allowBasic = audio.isBlank() && subtitles.isBlank()

    fun accepts(table: Media) = allowBasic && (label.isEmpty() ||
        table.formats.any { it.label == label } || table.additional.any { it.label == label })
}

private fun individualPage(url: String, itemIndex: Int): String? {
    if (itemIndex != 0) return null
    val address = inspectionAddress(url)
    return address.takeIf { NativeYouTube.page(it)?.url == it && shareablePage(it) }
}

/** The provider can report a watch URL for a Short or a Music recording.
 * Verify its ID independently of the display link. Never remap the queue
 * or cache to a different YouTube surface. */
internal fun JSONObject.identifiesPublicVideo(url: String): Boolean {
    val target = NativeYouTube.page(url) ?: return false
    if (has("entries") || text("id") != target.id) return false
    val provider = text("extractor").ifEmpty { text("extractor_key") }
    if (!provider.equals("youtube", ignoreCase = true)) return false
    val page = text("webpage_url")
    return page.isEmpty() || NativeYouTube.page(page)?.id == target.id
}

/** A complete transfer can be available before the full list of formats.
 * Preserve the native page key in the persisted selection. Expansion is an
 * in-memory UI capability, never a reason to force a download through Python. */
internal fun singleProgressivePage(url: String, itemIndex: Int): Boolean {
    val address = individualPage(url, itemIndex) ?: return false
    return address.startsWith("https://www.youtube.com/watch?v=") ||
        address.startsWith("https://www.youtube.com/shorts/") ||
        address.startsWith("https://music.youtube.com/watch?v=")
}

/** A progressive fallback is not the requested table if the publisher
 * also announced a separate audio track or a different image quality.
 * Decide before opening any file. A refused request remains terminal. */
internal fun Media.coversPublicChoices(announced: YouTubePreview?): Boolean {
    if (announced == null) return true
    if (announced.audioBytes > 0 && formats.none { it.audio && !it.mp3 && it.conversion.isEmpty() })
        return false
    val heights = nativeStreams.values.filter { it.video }.mapTo(hashSetOf()) { it.height }
    return heights.containsAll(announced.videoBytes.keys)
}

internal suspend fun probePublicVideo(source: Source, ext: String) = NativeFile().probe(source, ext)

/** Check the actual media header, not just a JSON URL. The common case is
 * one pre-muxed MP4 with several local audio conversions. Probe it once.
 * Do not fabricate a second stream or a subtitle that was not offered. */
internal suspend fun Media.readyProgressive(
    convert: Boolean, expand: Boolean, restricted: Boolean,
    probe: suspend (Source, String) -> NativeProbe = ::probePublicVideo
): Media? {
    if (clip.pageSource != "native-youtube" || clip.live || parts.isNotEmpty() ||
        formats.none { !it.audio } || formats.any { it.audio && !it.mp3 && it.conversion.isBlank() })
        return null
    val selected = linkedMapOf<String, NativeStream>()
    for (option in formats + additional) {
        val plan = nativePlan(option, convert) ?: return null
        if (plan.split || !plan.primary.video || !plan.primary.audio) return null
        if (muxedHlsVod && !plan.primary.hls || !muxedHlsVod && !plan.primary.direct) return null
        selected[plan.primary.id] = plan.primary
    }
    // The HLS reader already checked the common timeline in one media
    // playlist. The transfer rechecks the chosen variant before writing.
    val measured = if (muxedHlsVod) this else {
        if (selected.size !in 1..3) return null
        checkPublicVideoFiles(selected.values, restricted, probe) ?: return null
    }
    return measured.copy(expandableNative = expand && singleProgressivePage(clip.url, clip.itemIndex))
}

/** A partial native page can be a silent clip or a mixture of a validated
 * manifest and direct files. Neither case should require a second resolver.
 * Check up to three of the offered video files, starting with the preferred
 * row. The transfer still checks every chosen resource at the point of use. */
internal suspend fun Media.checkedNativePage(
    restricted: Boolean,
    probe: suspend (Source, String) -> NativeProbe = ::probePublicVideo
): Media {
    if (clip.live || formats.any { it.audio && !it.mp3 && it.conversion.isEmpty() }) return this
    val selected = (formats.asSequence() + additional.asSequence()).filterNot { it.audio }
        .mapNotNull { nativeStreams[it.selector.substringBefore('+')] }
        .filter { it.direct && it.video }.distinctBy { it.id }.take(3).toList()
    if (selected.isEmpty()) return this
    return checkPublicVideoFiles(selected, restricted, probe) ?: error(NO_PUBLIC_FORMATS)
}

private suspend fun Media.checkPublicVideoFiles(
    selected: Collection<NativeStream>, restricted: Boolean,
    probe: suspend (Source, String) -> NativeProbe
): Media? {
    val updated = nativeStreams.toMutableMap()
    for (track in selected) {
        val source = track.source
        val check = if (restricted && youtubeRequest(source.url))
            source.copy(headers = source.headers + ("YouTube-Restrict" to "Strict")) else source
        val verified = probe(check, track.ext)
        if (verified.kind.audio || verified.kind.ext != track.ext ||
            track.declaredLength && track.size > 0 && verified.length > 0 && track.size != verified.length) return null
        updated[track.id] = track.copy(size = verified.length.takeIf { it > 0 } ?: track.size,
            rangeTag = verified.rangeTag, declaredLength = track.declaredLength || verified.length > 0)
    }
    fun measured(row: Format): Format {
        if (row.audio) return row
        val bytes = updated[row.selector]?.size?.takeIf { it > 0 } ?: return row
        return row.copy(bytes = bytes)
    }
    return copy(nativeStreams = updated, formats = formats.map(::measured), additional = additional.map(::measured))
}

internal fun Media.publicWatchOffer(convert: Boolean): Media? {
    if (!singleProgressivePage(clip.url, clip.itemIndex) || clip.live || parts.isNotEmpty() ||
        clip.pageSource.isNotBlank() || formats.none { it.audio && !it.mp3 && it.conversion.isBlank() }) return null
    // A cheaper response is useful only if the advertised choices have a
    // complete native transfer graph, including sound for at least one video.
    if (formats.none { format ->
            if (format.audio) false else nativePlan(format, convert)?.let {
                it.primary.video && (it.primary.audio || it.second?.audio == true)
            } == true
        }) return null
    if ((formats + additional).any { nativePlan(it, convert) == null }) return null
    return copy(clip = clip.copy(pageSource = WATCH_OFFER),
        formats = formats.map { it.copy(pageSource = WATCH_OFFER) },
        additional = additional.map { it.copy(pageSource = WATCH_OFFER) })
}

internal data class SelectedDownload(
    val format: Format, val language: AudioTrack?, val caption: Subtitle?, val title: String
)

/** Rebind by the user's choice, never by the index of a row or a CDN URL.
 * If any part disappeared the previous, still valid offer remains in place. */
internal fun Media.matchSelection(old: SelectedDownload): SelectedDownload? {
    val prior = old.format
    val candidates = (formats + additional).filter {
        it.label == prior.label && it.audio == prior.audio && it.mp3 == prior.mp3 &&
            it.conversion == prior.conversion && it.bitrate == prior.bitrate &&
            it.playlistIndex == prior.playlistIndex
    }
    val format = candidates.firstOrNull { it.selector == prior.selector } ?: candidates.singleOrNull() ?: return null
    val language = old.language?.let { track ->
        val possible = tracks.filter { it.language.equals(track.language, ignoreCase = true) &&
            format.withOptions(it, null) != null }
        possible.firstOrNull { it.id == track.id } ?: possible.singleOrNull { it.label == track.label }
            ?: return null
    }
    val text = old.caption?.let { priorText ->
        captionsFor(format).firstOrNull {
            it.language.equals(priorText.language, ignoreCase = true) &&
                it.auto == priorText.auto
        } ?: return null
    }
    if (format.withOptions(language, text) == null) return null
    return SelectedDownload(format, language, text, old.title)
}
