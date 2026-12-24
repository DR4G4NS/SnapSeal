package org.snapseal.nativeapp

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.media3.common.C
import androidx.media3.common.ForwardingSimpleBasePlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.source.ForwardingTimeline
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A paused seek to the end, a lost audio route, or a focus interruption
 * must not launch the next item through a different audio output. */
internal fun allowQueueTransition(
    playWhenReady: Boolean, suppressionReason: Int, locked: Boolean, playWhileLocked: Boolean
) = playWhenReady && suppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE &&
    (!locked || playWhileLocked)

/** Resolution may outlive the play command that triggered it. A pause or
 * disconnection supersedes that command, and a stale result cannot consume
 * the play intent for a newer queue entry. */
internal class PendingPlayback {
    private var owner: PlayEntry? = null
    val active get() = owner != null
    var playWhenReady = false
        private set

    fun begin(entry: PlayEntry, play: Boolean) {
        owner = entry.takeIf { it.clip != null }
        playWhenReady = active && play
    }

    fun update(play: Boolean): Boolean {
        if (!active || playWhenReady == play) return false
        playWhenReady = play
        return true
    }

    fun take(entry: PlayEntry): Boolean? {
        if (entry !== owner) return null
        val result = playWhenReady
        clear()
        return result
    }

    fun clear() {
        owner = null
        playWhenReady = false
    }
}

private fun String.sessionText() = trim().take(300).filterNot { it.isISOControl() }.takeUnless {
    it.isBlank() || it.contains("://") || it.startsWith('/')
}

/** Never use the file URI, provider URL or extractor key as a session ID.
 * Titles for previews and private downloads stay inside the app. */
internal fun PlayEntry.sessionLabel(resolved: Clip? = null): Pair<String, String?> {
    if (!recordHistory || local?.privateDownload == true) return "SnapSeal" to null
    val title = resolved?.title?.sessionText() ?: this.title.sessionText() ?: "SnapSeal"
    return title to (resolved?.author ?: clip?.author)?.sessionText()
}

/** Re-encode only the active local artwork. Metadata and the original file
 * bytes stay out of the system queue, whose payload travels through Binder. */
private fun sessionArtwork(source: ByteArray): ByteArray? {
    if (source.size !in 1..8 * 1024 * 1024) return null
    return runCatching {
        val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(source))) { decoder, info, _ ->
            val width = info.size.width
            val height = info.size.height
            val side = maxOf(width, height)
            require(side in 1..32_768)
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            if (side > 400) decoder.setTargetSize((width * 400 / side).coerceAtLeast(1),
                (height * 400 / side).coerceAtLeast(1))
        }
        try {
            val buffer = ByteArrayOutputStream()
            if (bitmap.compress(Bitmap.CompressFormat.JPEG, 82, buffer) && buffer.size() <= 128 * 1024)
                buffer.toByteArray() else null
        } finally { bitmap.recycle() }
    }.getOrNull()
}

/** A finished HLS recording may retain EXT-X-PROGRAM-DATE-TIME. ExoPlayer
 * can play that window, while SimpleBasePlayer.MediaItemData only accepts
 * wall-clock fields for live windows. Normalize the controller's copy before
 * State.getPlaylist materializes it. The underlying timeline, period offsets
 * and seekable media time must remain intact. */
@OptIn(UnstableApi::class)
internal class SessionTimeline(source: Timeline) : ForwardingTimeline(source) {
    override fun getWindow(windowIndex: Int, window: Timeline.Window, defaultPositionProjectionUs: Long): Timeline.Window =
        super.getWindow(windowIndex, window, defaultPositionProjectionUs).apply {
            if (liveConfiguration == null) {
                presentationStartTimeMs = C.TIME_UNSET
                windowStartTimeMs = C.TIME_UNSET
                elapsedRealtimeEpochOffsetMs = C.TIME_UNSET
            }
        }
}

/**
 * ExoPlayer holds only the source in use. Android sees an ordered queue of
 * descriptive items and may select one by index without resolving its peers.
 * SimpleBasePlayer translates the snapshot into consistent timeline, index,
 * playback and command events for controllers and the notification.
 */
@OptIn(UnstableApi::class)
internal class QueueSessionPlayer(private val service: PlaybackService) :
    ForwardingSimpleBasePlayer(service.player) {

    private inner class Slot(val entry: PlayEntry, val id: String) {
        fun item(clip: Clip? = null, music: Boolean = entry.music): MediaItem {
            val (title, artist) = entry.sessionLabel(clip)
            val artwork = if (entry.recordHistory && clip != null)
                screenAsset(clip.cover)?.takeIf { mediaUrl(it) == null }?.let(::rememberedUrl)?.toUri() else null
            val info = MediaMetadata.Builder().setTitle(title).setArtist(artist).setArtworkUri(artwork)
                .setMediaType(if (music) MediaMetadata.MEDIA_TYPE_MUSIC else MediaMetadata.MEDIA_TYPE_VIDEO)
                .setIsPlayable(true).setIsBrowsable(false).build()
            return MediaItem.Builder().setMediaId(id).setMediaMetadata(info).build()
        }

        val queued = MediaItemData.Builder(id).setMediaItem(item())
            .setDurationUs(entry.clip?.seconds?.takeIf { it > 0 && !entry.live }?.times(1_000_000L) ?: C.TIME_UNSET)
            .build()
    }

    private var nextId = 0L
    private var slots = emptyList<Slot>()
    private var selected = C.INDEX_UNSET
    private var currentItem: MediaItem? = null
    private var cachedTimeline: Timeline? = null
    private var cachedSource: Timeline? = null
    private var cachedTracks = Tracks.EMPTY
    private var activeSong: MediaItem? = null
    private var artworkJob: Job? = null

    fun localMetadata(metadata: MediaMetadata, scope: CoroutineScope) {
        val slot = slots.getOrNull(selected) ?: return
        val entry = slot.entry
        val file = entry.local ?: return
        if (entry !== service.current || !file.format.audio || !entry.recordHistory || file.privateDownload ||
            service.player.currentMediaItem?.mediaId != entry.key) return
        val base = slot.queued.mediaItem
        val tags = base.mediaMetadata.buildUpon()
            .setTitle(metadata.title?.toString()?.sessionText() ?: base.mediaMetadata.title)
            .setArtist(metadata.artist?.toString()?.sessionText() ?: metadata.albumArtist?.toString()?.sessionText())
            .setAlbumTitle(metadata.albumTitle?.toString()?.sessionText())
            .build()
        val item = base.buildUpon().setMediaMetadata(tags).build()
        artworkJob?.cancel()
        activeSong = item
        updateQueue()
        val picture = metadata.artworkData ?: return
        artworkJob = scope.launch {
            val cover = withContext(Dispatchers.Default) { sessionArtwork(picture) } ?: return@launch
            if (activeSong !== item || service.current !== entry) return@launch
            val info = tags.buildUpon().setArtworkData(cover, MediaMetadata.PICTURE_TYPE_FRONT_COVER).build()
            activeSong = item.buildUpon().setMediaMetadata(info).build()
            updateQueue()
        }
    }

    fun updateQueue() {
        val entries = service.queue
        if (slots.size != entries.size || slots.indices.any { slots[it].entry !== entries[it] }) {
            val existing = slots.associateByTo(HashMap()) { it.entry }
            slots = entries.map { entry ->
                existing.remove(entry) ?: Slot(entry, "snapseal-${++nextId}")
            }
            cachedTimeline = null
        }
        if (selected != service.index) {
            selected = service.index
            cachedTimeline = null
        }
        val slot = slots.getOrNull(selected)
        if (activeSong != null && activeSong?.mediaId != slot?.id) {
            artworkJob?.cancel()
            artworkJob = null
            activeSong = null
        }
        val item = activeSong ?: slot?.item(service.media?.clip, service.audioOnly)
        if (item != currentItem) {
            currentItem = item
            cachedTimeline = null
        }
        if (item == null) {
            cachedSource = null
            cachedTracks = Tracks.EMPTY
        }
        invalidateState()
    }

    private fun commands(source: Player.Commands): Player.Commands {
        val commands = source.buildUpon().removeAll(
            Player.COMMAND_CHANGE_MEDIA_ITEMS, Player.COMMAND_SET_MEDIA_ITEM,
            Player.COMMAND_SET_PLAYLIST_METADATA, Player.COMMAND_SET_VIDEO_SURFACE,
            Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
            Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM
        )
        if (service.canSkip(1)) commands.addAll(Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
        if (service.canSkip(-1)) commands.addAll(Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
        if (service.live || service.loading) commands.removeAll(Player.COMMAND_SEEK_BACK, Player.COMMAND_SEEK_FORWARD,
            Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM, Player.COMMAND_SEEK_TO_DEFAULT_POSITION)
        if (service.live) commands.removeAll(Player.COMMAND_SET_REPEAT_MODE, Player.COMMAND_SET_SPEED_AND_PITCH)
        if (service.current?.short == true) commands.removeAll(Player.COMMAND_SET_REPEAT_MODE, Player.COMMAND_SET_SHUFFLE_MODE)
        if (service.protectedContent) commands.removeAll(Player.COMMAND_PLAY_PAUSE, Player.COMMAND_PREPARE)
        if (slots.size > 1) commands.add(Player.COMMAND_SEEK_TO_MEDIA_ITEM)
        return commands.build()
    }

    override fun getState(): State {
        val state = super.getState()
        val result = state.buildUpon().setAvailableCommands(commands(state.availableCommands))
        val item = currentItem ?: return result.build()
        val owner = slots[selected].entry
        val pending = service.loading && owner === service.current
        val repeat = when {
            service.live -> Player.REPEAT_MODE_OFF
            owner.short -> Player.REPEAT_MODE_ONE
            else -> service.repeating
        }
        result.setCurrentMediaItemIndex(selected).setRepeatMode(repeat).setShuffleModeEnabled(service.shuffled)
        if (pending) result.setPlayerError(null).setPlaybackState(Player.STATE_BUFFERING).setIsLoading(true)
            .setPlayWhenReady(service.playPending, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setContentPositionMs(0L)

        val source = state.timeline.takeIf { !pending && it.windowCount == 1 }
        // A local audio track can carry the entire APIC frame, including
        // megabytes of original image data. Android gets the thumbnail above.
        val tracks = if (owner.recordHistory && owner.local?.privateDownload != true &&
            owner.local?.format?.audio != true) state.currentTracks else Tracks.EMPTY
        // Reuse the complete timeline while the position, volume or play state
        // changes. Only the current source ever has periods or a seekable range.
        val cached = cachedTimeline
        if (cached != null && cachedSource === source && cachedTracks == tracks)
            return result.setPlaylist(cached, tracks, item.mediaMetadata).build()
        val publishedSource = if (source == null) slots[selected].queued else state.buildUpon()
            .setPlaylist(SessionTimeline(source), tracks, item.mediaMetadata).build().playlist.single()
        val active = publishedSource.buildUpon().setUid(item.mediaId)
            .setTracks(tracks).setMediaItem(item).setMediaMetadata(item.mediaMetadata).setManifest(null).build()
        val published = slots.mapIndexed { i, slot -> if (i == selected) active else slot.queued }
        val updated = result.setPlaylist(published).build()
        cachedSource = source
        cachedTracks = tracks
        cachedTimeline = updated.timeline
        return updated
    }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        when (seekCommand) {
            Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM ->
                if (service.canSkip(1)) service.advance(1)
            Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM ->
                if (service.canSkip(-1)) service.advance(-1)
            Player.COMMAND_SEEK_TO_MEDIA_ITEM -> {
                val target = slots.getOrNull(mediaItemIndex)?.entry
                if (target != null && service.queue.getOrNull(mediaItemIndex) === target) {
                    if (target !== service.current) {
                        service.jump(mediaItemIndex, positionMs.coerceAtLeast(0L),
                            play = playWhenReady, allowResume = positionMs == C.TIME_UNSET)
                    } else if (!service.live && !service.loading) {
                        if (positionMs == C.TIME_UNSET) service.player.seekToDefaultPosition()
                        else service.player.seekTo(positionMs.coerceAtLeast(0L))
                    }
                }
            }
            else -> return super.handleSeek(0, positionMs, seekCommand)
        }
        return Futures.immediateVoidFuture()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        service.requestPlayback(playWhenReady)
        return Futures.immediateVoidFuture()
    }

    override fun handleSetRepeatMode(repeatMode: Int): ListenableFuture<*> {
        if (!service.live && service.current?.short != true) service.repeat(repeatMode)
        return Futures.immediateVoidFuture()
    }

    override fun handleSetShuffleModeEnabled(shuffleModeEnabled: Boolean): ListenableFuture<*> {
        if (shuffleModeEnabled != service.shuffled && service.current?.short != true) service.toggleShuffle()
        return Futures.immediateVoidFuture()
    }

    override fun handleStop(): ListenableFuture<*> {
        service.stopPlayback()
        return Futures.immediateVoidFuture()
    }
}
