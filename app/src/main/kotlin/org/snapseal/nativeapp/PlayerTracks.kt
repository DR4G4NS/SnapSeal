package org.snapseal.nativeapp

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.Tracks

/** IDs and groups can change when Media3 opens another rendition. An
 * unambiguous language, label and role can identify the same choice again. */
internal data class PlayerTrackKey(
    val id: String?, val language: String?, val label: String?, val roles: Int
) {
    fun <T> find(items: List<T>, key: (T) -> PlayerTrackKey): T? {
        val same = items.filter {
            val other = key(it)
            language == other.language && label == other.label && roles == other.roles
        }
        return same.singleOrNull { key(it).id == id } ?: same.singleOrNull()?.takeIf {
            language != null || label != null || roles != 0
        }
    }
}

internal class PlayerTrack(val group: Tracks.Group, val index: Int, val key: PlayerTrackKey) {
    val selected get() = group.isTrackSelected(index)
}

@OptIn(UnstableApi::class)
internal fun Tracks.playerTracks(type: Int): List<PlayerTrack> = buildList {
    for (group in groups) {
        if (group.type != type) continue
        for (i in 0 until group.length) {
            if (!group.isTrackSupported(i)) continue
            val format = group.getTrackFormat(i)
            if (format.drmInitData != null || type == C.TRACK_TYPE_TEXT && format.id?.contains(CAPTION_ID) == true)
                continue
            val language = format.language?.takeUnless { it.isBlank() || it == "und" }
            val label = format.label?.takeIf { it.isNotBlank() }
            add(PlayerTrack(group, i, PlayerTrackKey(format.id, language, label, format.roleFlags)))
        }
    }
}

/** Media3 prefixes the ID in merged sources. Only reuse an unmistakable,
 * supported sidecar. If the renderer drops the group, reattach it normally. */
@OptIn(UnstableApi::class)
internal fun Tracks.attachedText(): Pair<Tracks.Group, Int>? {
    for (group in groups) {
        if (group.type != C.TRACK_TYPE_TEXT) continue
        for (i in 0 until group.length) {
            if (!group.isTrackSupported(i)) continue
            val format = group.getTrackFormat(i)
            if (format.drmInitData == null && format.id?.contains(CAPTION_ID) == true) return group to i
        }
    }
    return null
}

/** Only the currently open entry owns these preferences. Never retain a Media3
 * group, write a file address to preferences or apply a choice to the next item. */
internal class PlayerTracks {
    private var audio: PlayerTrackKey? = null
    private var text: PlayerTrackKey? = null
    private var pendingAudio = false
    private var pendingText = false
    val hasText get() = text != null
    var lastEmbedded: PlayerTrackKey? = null
        private set
    var lastExternal: PlayerCaption? = null
        private set

    fun reset() {
        audio = null
        text = null
        lastEmbedded = null
        lastExternal = null
        pendingAudio = false
        pendingText = false
    }

    fun chooseAudio(track: PlayerTrackKey?) {
        pendingAudio = false
        audio = track
    }

    fun chooseText(track: PlayerTrackKey?, previous: PlayerTrackKey?) {
        pendingText = false
        text = track
        val keep = track ?: previous ?: return
        lastEmbedded = keep
        lastExternal = null
    }

    fun sidecar(track: PlayerCaption?) {
        pendingText = false
        text = null
        lastExternal = track
        lastEmbedded = null
    }

    fun forget(track: PlayerCaption?) {
        if (lastExternal == track) lastExternal = null
    }

    fun prepare(audioOnly: Boolean) {
        pendingAudio = audio != null
        pendingText = text != null && !audioOnly
    }

    fun restore(tracks: Tracks, apply: (Int, PlayerTrack) -> Unit) {
        if (pendingAudio && tracks.groups.any { it.type == C.TRACK_TYPE_AUDIO }) {
            pendingAudio = false
            audio?.find(tracks.playerTracks(C.TRACK_TYPE_AUDIO)) { it.key }?.let {
                if (!it.selected) apply(C.TRACK_TYPE_AUDIO, it)
            }
        }
        if (pendingText && tracks.groups.any { it.type == C.TRACK_TYPE_TEXT }) {
            pendingText = false
            text?.find(tracks.playerTracks(C.TRACK_TYPE_TEXT)) { it.key }?.let {
                if (!it.selected) apply(C.TRACK_TYPE_TEXT, it)
            }
        }
    }
}
