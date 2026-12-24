package org.snapseal.nativeapp

import android.content.Context
import androidx.annotation.OptIn
import androidx.core.content.edit
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.TrackGroup
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi

private const val PLAY_HEIGHT = "player.videoHeight"
private const val MAX_HEIGHT = 16_384

/** A public manifest may have no filename extension. Protocol is specific to
 * the source itself, never inferred from its query parameters or host. */
internal fun Source.manifestMime(): String? {
    val path = url.substringBefore('?').substringBefore('#')
    return when {
        protocol.contains("m3u8", true) -> MimeTypes.APPLICATION_M3U8
        protocol.equals("dash", true) -> MimeTypes.APPLICATION_MPD
        path.endsWith(".mpd", true) -> MimeTypes.APPLICATION_MPD
        path.endsWith(".m3u8", true) -> MimeTypes.APPLICATION_M3U8
        else -> null
    }
}

/** Segment-based DASH rows represent different tracks of one MPD. Hand
 * that single URL to Media3 and select its supported levels in the player. */
internal fun List<VideoVariant>.separateSources(primary: Source?): List<VideoVariant> {
    if (isEmpty() || primary?.manifestMime() == null) return this
    val oneManifest = all { variant ->
        variant.streams.isNotEmpty() && variant.streams.all { it == primary }
    }
    return if (oneManifest) emptyList() else this
}

internal fun Media.singleAudioManifest(
    quality: VideoVariant?, current: AudioTrack?, next: AudioTrack?
): Boolean {
    val sources = quality?.streams ?: streams
    val primary = sources.firstOrNull() ?: return false
    return primary.manifestMime() != null && sources.all { it == primary } &&
        listOfNotNull(defaultAudio(quality), current?.source, next?.source).all { it == primary }
}

/** Equal addresses alone are insufficient. Two programs can share a CDN
 * endpoint but require different headers, audio or subtitle groups. */
internal fun Media.sameVideoManifest(current: VideoVariant?, next: VideoVariant?): Boolean {
    val before = current?.streams ?: streams
    val after = next?.streams ?: streams
    if (before.firstOrNull()?.manifestMime() == null || before.distinct() != after.distinct()) return false
    val oldProgram = if (current == null) playbackProgram else current.program
    val newProgram = if (next == null) playbackProgram else next.program
    return oldProgram == newProgram && defaultAudio(current) == defaultAudio(next) &&
        playableAudio(current) == playableAudio(next) && playableText(current) == playableText(next)
}

/** The chosen language survives a rendition which lacks it. Never carry an
 * old group's audio URL into the new one, even for a regional fallback. */
internal fun Media.audioForQuality(
    current: AudioTrack?, quality: VideoVariant?, preferred: String?
): AudioTrack? {
    val offered = playableAudio(quality)
    if (current != null && current in offered) return current
    return offered.forPlaybackLanguage(preferred ?: current?.language) { it.language }
}

internal val Context.playbackHeight get() = prefs.getInt(PLAY_HEIGHT, 0).takeIf { it in 1..MAX_HEIGHT } ?: 0

internal fun Context.rememberHeight(height: Int) {
    prefs.edit {
        if (height in 1..MAX_HEIGHT) putInt(PLAY_HEIGHT, height) else remove(PLAY_HEIGHT)
    }
}

internal val VideoVariant.height: Int
    get() = label.trim().removeSuffix("p").toIntOrNull()?.takeIf { it in 1..MAX_HEIGHT } ?: 0

/** Prefer the highest available resolution up to the requested height. A
 * source without a numbered quality keeps its own default. */
internal fun List<VideoVariant>.forHeight(height: Int): VideoVariant? {
    if (height !in 1..MAX_HEIGHT) return null
    val known = filter { it.height > 0 && it.streams.isNotEmpty() }
    return known.filter { it.height <= height }.maxByOrNull { it.height } ?: known.minByOrNull { it.height }
}

internal fun qualityName(height: Int) = when {
    height <= 0 -> "Automática"
    height <= 360 -> "Ahorro de datos"
    height <= 480 -> "Media"
    height < 1080 -> "Alta"
    else -> "Muy alta"
}

internal fun Context.qualityCaption(height: Int, automaticHeight: Int = 0): String {
    val show = if (height > 0) height else automaticHeight
    val title = uiText(qualityName(height))
    return if (show > 0) "$title · ${show}p" else title
}

/** Multiple renditions of a single HLS or DASH manifest can be switched in
 * the running decoder. They are separate from extractor-provided stream URLs. */
internal data class VideoLevel(val height: Int, val group: TrackGroup, val index: Int)

@OptIn(UnstableApi::class)
internal fun Tracks.videoLevels(includeSingle: Boolean = false): List<VideoLevel> {
    val levels = mutableListOf<VideoLevel>()
    for (group in groups) {
        if (group.type != C.TRACK_TYPE_VIDEO) continue
        for (i in 0 until group.length) {
            val format = group.getTrackFormat(i)
            if (format.height !in 1..MAX_HEIGHT || !group.isTrackSupported(i) || format.drmInitData != null) continue
            levels.add(VideoLevel(format.height, group.mediaTrackGroup, i))
        }
    }
    return levels.distinctBy { it.height }.sortedByDescending { it.height }
        .takeIf { includeSingle || it.size > 1 }.orEmpty()
}

@OptIn(UnstableApi::class)
internal class PlayerQuality(private val service: PlaybackService) {
    private var requested = 0
    var levels = emptyList<VideoLevel>()
        private set

    private val variants get() = service.media?.let { it.variants.separateSources(it.streams.firstOrNull()) }.orEmpty()
    // A source menu can span several manifests. Its selection governs which
    // URL to open AND the supported level to pin within that URL.
    private val menuLevels get() = if (variants.isEmpty()) levels else emptyList()
    val available get() = levels.isNotEmpty() || variants.isNotEmpty()
    private val matched: VideoLevel? get() {
        val limit = service.quality?.height ?: if (variants.isEmpty()) requested else 0
        if (limit == 0) return null
        return levels.firstOrNull { it.height <= limit } ?: levels.lastOrNull()
    }

    fun begin() {
        requested = if (service.current?.clip != null) service.playbackHeight else 0
        clearTracks()
    }

    fun initial(choices: List<VideoVariant>) =
        choices.separateSources(service.media?.streams?.firstOrNull()).forHeight(requested)
    fun limit(fallback: Int) = if (requested > 0) minOf(requested, fallback) else fallback

    fun clearTracks() {
        levels = emptyList()
    }

    fun tracksChanged(tracks: Tracks): Boolean {
        val next = if (service.audioOnly || service.current?.clip == null) emptyList()
            else tracks.videoLevels(includeSingle = variants.isNotEmpty())
        if (levels == next) return false
        levels = next
        if (matched != null) reselect()
        return true
    }

    private fun remember(height: Int) {
        requested = height
        if (service.current?.recordHistory == true) service.rememberHeight(height)
    }

    fun reselect() {
        val player = service.player
        val params = player.trackSelectionParameters.buildUpon().clearOverridesOfType(C.TRACK_TYPE_VIDEO)
        matched?.let { params.setOverrideForType(TrackSelectionOverride(it.group, it.index)) }
        val next = params.build()
        if (next != player.trackSelectionParameters) player.trackSelectionParameters = next
    }

    fun display(context: Context, short: Boolean): String {
        val height = service.player.videoSize.height
        val label = if (levels.isEmpty()) service.quality?.label else matched?.let { "${it.height}p" }
        if (label != null) return context.uiText(label)
        if (!short) return context.qualityCaption(0, height)
        return if (height > 0) "${context.uiText("Auto")} · ${height}p" else context.uiText("Auto")
    }

    fun show(activity: MainActivity) {
        val owner = service.current ?: return
        val data = service.media ?: return
        val native = menuLevels
        val sources = variants.filter { it.streams.isNotEmpty() }.sortedByDescending { it.height }
        if (native.isEmpty() && sources.isEmpty()) return
        val labels = buildList {
            add(activity.qualityCaption(0, service.player.videoSize.height))
            if (native.isNotEmpty()) native.forEach { add(activity.qualityCaption(it.height)) }
            else sources.forEach { add(if (it.height > 0) activity.qualityCaption(it.height) else activity.uiText(it.label)) }
        }
        val selected = if (native.isNotEmpty()) native.indexOfFirst { it == matched } + 1
            else sources.indexOf(service.quality) + 1
        activity.choices("Calidad", labels, selected) { index ->
            if (service.current !== owner || service.media !== data || service.audioOnly || service.protectedContent ||
                service.loading || menuLevels != native) return@choices
            if (native.isNotEmpty()) {
                remember(native.getOrNull(index - 1)?.height ?: 0)
                reselect()
            } else {
                val variant = sources.getOrNull(index - 1)
                if (variant == null || variant.height > 0) remember(variant?.height ?: 0)
                if (service.quality != variant) service.changeSource(quality = variant)
            }
        }
    }
}
