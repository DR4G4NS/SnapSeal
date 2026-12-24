package org.snapseal.nativeapp

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi

private val dashRepresentation = Regex("""dash-[0-9]+-(.+)""")

/** Prefer the declared representation over an arbitrary rendition in the
 * same language. A source without an MPD selector is matched by tag. */
internal fun <T> List<T>.matchAudio(wanted: AudioTrack, key: (T) -> PlayerTrackKey): T? {
    val id = dashRepresentation.matchEntire(originalTrackId(wanted.id))?.groupValues?.get(1)
    if (id != null) {
        // MergingMediaSource prefixes both group and format IDs.
        val identified = filter { key(it).id?.substringAfterLast(':') == id }
        identified.forPlaybackLanguage(wanted.language) { key(it).language }?.let { return it }
        identified.singleOrNull()?.takeIf { key(it).language == null }?.let { return it }
    }
    return forPlaybackLanguage(wanted.language) { key(it).language }
}

/** MergingMediaSource prefixes each group ID with its zero-based source
 * number. Never let embedded audio in the first source override a separately
 * requested stream. A single supplemental track often has no language tag. */
@OptIn(UnstableApi::class)
internal fun List<PlayerTrack>.manifestAudio(wanted: AudioTrack, secondary: Boolean = false): PlayerTrack? {
    val candidates = if (!secondary) this else filter { it.group.mediaTrackGroup.id.startsWith("1:") }
    return candidates.matchAudio(wanted) { it.key } ?: if (secondary)
        candidates.firstOrNull { it.key.language == null } else null
}

/** External audio still has to be opened to discover its tracks. Only
 * compare already-loaded manifest audio with Media3's supported groups. */
internal fun PlaybackService.offeredAudio(): List<AudioTrack> {
    val data = media ?: return emptyList()
    val offered = data.playableAudio(quality)
    if (offered.isEmpty()) return offered
    val available = player.currentTracks.playerTracks(C.TRACK_TYPE_AUDIO)
    if (available.isEmpty()) return offered
    return offered.filter {
        !data.singleAudioManifest(quality, audio, it) || available.manifestAudio(it) != null
    }
}
