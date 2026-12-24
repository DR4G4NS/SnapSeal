package org.snapseal.nativeapp

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.PowerManager
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow

internal const val PLAY_AUTO = "player.autoplay"
internal const val PLAY_PIP = "player.pip"
internal const val PLAY_WIFI = "player.wifi"
internal const val PLAY_LOCK = "player.lockscreen"
internal const val CAPTION_ID = "snapseal-selected-subtitle"

internal class PlayEntry(
    val local: Transfer? = null,
    val clip: Clip? = null,
    val music: Boolean = local?.format?.audio ?: false,
    val short: Boolean = false,
    recordHistory: Boolean = true,
    private val origin: PlayEntry? = null
) {
    // Only entries expanded from this exact tap share a surface. Two requests
    // for the same URL remain independent, as do explicitly opened parts.
    val feedOwner: PlayEntry get() = origin ?: this

    // A link may also arrive through Share, the queue or an external activity.
    // The adult directory's privacy rule applies independently of that route.
    val recordHistory = recordHistory && (clip == null || NativeMature.name(browserHost(clip.url)) == null)
    internal var subtitleFile: SubtitleFile? = null
    internal var sessionLyrics: List<LyricLine>? = null
    @Volatile var live = clip?.live == true
        private set

    fun markLive() { live = true }

    fun displayClip(resolved: Clip? = null): Clip? = (resolved ?: clip)?.let {
        if (live && !it.live) it.copy(live = true) else it
    }

    val title get() = local?.title ?: clip?.title.orEmpty()
    val key get() = local?.uri ?: checkNotNull(clip).let {
        if (it.itemIndex > 0) "${it.itemIndex}:${it.url}" else it.url
    }
}

/** Keep only stable post links and indices in the queue. Signed stream URLs
 * belong to the active item and are resolved again when a later part plays. */
internal fun PlayEntry.publicationItems(data: Media): List<PlayEntry> {
    if (!recordHistory || clip == null || clip.itemIndex > 0 || data.parts.size < 2) return listOf(this)
    return data.parts.distinctBy { it.clip.identity }.map {
        PlayEntry(clip = it.clip, music = music, short = short, origin = this)
    }
}

internal data class PlayerCaption(val uri: Uri, val name: String, val code: String?, val mime: String)

/**
 * A queue can contain both local files and webpages. Resolve the current page
 * just before playback, never a whole playlist of short-lived stream URLs.
 * All mutations and Media3 callbacks are serialized on the service main thread.
 */
@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService(), Player.Listener {
    lateinit var player: ExoPlayer
        private set
    private lateinit var session: MediaSession
    private lateinit var controls: QueueSessionPlayer
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    internal val musicMemory = MusicMemory(this, scope)
    internal val videoPositions = VideoPositions(this, scope)
    internal val resolutions = PlayerQuality(this)
    internal val trackChoices = PlayerTracks()
    private val entries = mutableListOf<PlayEntry>()
    private val naturalOrder = mutableListOf<PlayEntry>()
    internal val shortPreload = ShortPreload(scope)
    internal var shortsContinuation: ShortsContinuation? = null
        private set
    private var useRecommendations = false
    private var pausedShort: PlayEntry? = null
    internal val queue: List<PlayEntry> get() = entries
    internal val current get() = entries.getOrNull(index)
    internal val live get() = current?.live == true || player.isCurrentMediaItemLive
    internal val changes = MutableStateFlow(0L)
    internal var index = -1
        private set
    internal var media: Media? = null
        private set
    internal var quality: VideoVariant? = null
        private set
    internal var audio: AudioTrack? = null
        private set
    internal var caption: PlayerCaption? = null
        private set
    internal var attachedCaption: PlayerCaption? = null
        private set
    private var captionGeneration = 0L
    internal var audioOnly = false
        private set
    internal var audioQueue = false
        private set
    private val preparation = PendingPlayback()
    internal val loading get() = preparation.active
    internal val playPending get() = preparation.playWhenReady
    internal var failure: String? = null
        private set
    internal var remaining = 0
        private set
    internal var dataWarning = false
        private set
    internal var shuffled = false
        private set
    internal var repeating = Player.REPEAT_MODE_OFF
        private set
    internal var related: List<Clip> = emptyList()
        private set
    internal var chapters: List<Chapter> = emptyList()
        private set
    internal var played: PlayEntry? = null
        private set
    private var resolving: Job? = null
    private var countdown: Job? = null
    private var automaticNext: PlayEntry? = null
    private val captionLoads = CaptionLoads(this)
    private var pendingAudioSelection = false
    private var pendingTextSelection = false
    private var preferredAudio: String? = null
    private var preferredText: String? = null
    private var fallbackAudio = false
    private var locked = false
    private var fallbackCount = 0
    private var liveRecovery = false
    private var userSelectedFormat = false
    private val network by lazy { getSystemService(ConnectivityManager::class.java) }
    private val recovery = NetworkRecovery(
        scope, { network.networkReadiness(prefs.getBoolean(PLAY_WIFI, false)) },
        { network.defaultRouteSignals() }, { changed() }
    )
    internal val waitingForNetwork get() = recovery.waiting
    private val lockEvents = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                // A pending provider or a countdown can still start audio after
                // ExoPlayer has stopped rendering the current item.
                if (loading || automaticNext != null || waitingForNetwork) requestPlayback(false)
                return
            }
            locked = intent.action == Intent.ACTION_SCREEN_OFF
            if (locked && !prefs.getBoolean(PLAY_LOCK, true)) requestPlayback(false)
        }
    }

    companion object {
        // The non-exported service and the activity run in the same process.
        var instance: PlaybackService? = null
            private set
    }

    override fun onCreate() {
        super.onCreate()
        player = playerBuilder()
            .setAudioAttributes(AudioAttributes.DEFAULT, true)
            .setHandleAudioBecomingNoisy(true)
            .setSeekBackIncrementMs(10_000)
            .setSeekForwardIncrementMs(10_000)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
        player.addListener(this)
        player.addAnalyticsListener(captionLoads)
        val launch = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra("openPlayer", true)
        val intent = PendingIntent.getActivity(this, 402, launch,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        controls = QueueSessionPlayer(this)
        session = MediaSession.Builder(this, controls).setSessionActivity(intent).build()
        ContextCompat.registerReceiver(this, lockEvents, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
        }, ContextCompat.RECEIVER_NOT_EXPORTED)
        locked = !getSystemService(PowerManager::class.java).isInteractive
        instance = this
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) = session

    override fun onDestroy() {
        videoPositions.finish()
        musicMemory.checkpoint()
        instance = null
        unregisterReceiver(lockEvents)
        recovery.cancel()
        scope.cancel()
        player.removeAnalyticsListener(captionLoads)
        player.removeListener(this)
        session.release()
        player.release()
        super.onDestroy()
    }

    private fun changed() {
        musicMemory.changed()
        changes.value++
        if (::controls.isInitialized) controls.updateQueue()
    }

    internal fun start(
        items: List<PlayEntry>, start: Int = 0, shuffle: Boolean = false,
        shorts: ShortsContinuation? = null, resumeMs: Long = 0L, recommendations: Boolean = true
    ) {
        if (items.isEmpty()) return
        videoPositions.finish()
        musicMemory.begin()
        audioQueue = false
        shortPreload.clear()
        shortsContinuation = shorts
        entries.clear()
        entries.addAll(items)
        naturalOrder.clear()
        naturalOrder.addAll(items)
        useRecommendations = recommendations && items.size == 1 && items.first().clip != null &&
            !items.first().short && items.first().recordHistory
        shuffled = shuffle
        repeating = Player.REPEAT_MODE_OFF
        val selected = start.coerceIn(entries.indices)
        if (shuffle) {
            val first = entries.removeAt(selected)
            entries.shuffle()
            entries.add(0, first)
        }
        jump(if (shuffle) 0 else selected, resumeMs)
    }

    internal fun enqueue(items: List<PlayEntry>, next: Boolean) {
        if (items.isEmpty()) return
        if (current == null) return start(items)
        useRecommendations = false
        naturalOrder.addAll(if (next) naturalOrder.indexOf(current) + 1 else naturalOrder.size, items)
        entries.addAll(if (next) index + 1 else entries.size, items)
        changed()
    }

    /** Append only if the same item is still at the end when the result arrives. */
    internal fun appendShorts(origin: PlayEntry, page: ShortPage): Boolean {
        if (origin !== current || !origin.short || index != entries.lastIndex) return false
        val fresh = page.newEntries(entries)
        shortsContinuation = page.next.takeIf { fresh.isNotEmpty() }
        if (fresh.isEmpty()) return false
        enqueue(fresh, next = false)
        return true
    }

    internal fun remove(position: Int) {
        if (position !in entries.indices) return
        val active = current
        val keepPlaying = if (loading) playPending else
            player.playWhenReady && player.playbackState != Player.STATE_ENDED && player.playerError == null
        naturalOrder.remove(entries.removeAt(position))
        when {
            entries.isEmpty() -> stopPlayback()
            active !in entries -> jump(position.coerceAtMost(entries.lastIndex), play = keepPlaying)
            else -> {
                index = entries.indexOf(active)
                changed()
            }
        }
    }

    internal fun removeFiles(uris: Set<String>) {
        val active = current
        val removed = entries.filter { it.local?.uri in uris }.toSet()
        if (removed.isEmpty()) return
        entries.removeAll(removed)
        naturalOrder.removeAll(removed)
        if (active !in entries) stopPlayback() else {
            index = entries.indexOf(active)
            changed()
        }
    }

    internal fun move(from: Int, to: Int) {
        if (from !in entries.indices || to !in entries.indices) return
        val active = current
        entries.add(to, entries.removeAt(from))
        if (!shuffled) {
            naturalOrder.clear()
            naturalOrder.addAll(entries)
        }
        index = entries.indexOf(active)
        changed()
    }

    internal fun toggleShuffle() {
        if (entries.size < 2) return
        shuffled = !shuffled
        if (shuffled) {
            val active = entries.removeAt(index)
            entries.shuffle()
            entries.add(0, active)
            index = 0
        } else {
            val active = current
            entries.clear()
            entries.addAll(naturalOrder)
            index = entries.indexOf(active)
        }
        changed()
    }

    internal fun repeat(mode: Int) {
        repeating = mode
        player.repeatMode = if (!live && (current?.short == true || mode == Player.REPEAT_MODE_ONE))
            Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
        if (mode == Player.REPEAT_MODE_ONE) cancelCountdown()
        changed()
    }

    internal fun pauseShort() {
        val entry = current ?: return
        if (!entry.short || audioOnly) return
        pausedShort = entry
        shortPreload.clear()
        requestPlayback(false)
    }

    internal fun stopPlayback() {
        recovery.reset()
        videoPositions.finish()
        pausedShort = null
        musicMemory.stop()
        audioQueue = false
        shortPreload.clear()
        shortsContinuation = null
        resolving?.cancel()
        cancelCountdown()
        entries.clear()
        naturalOrder.clear()
        useRecommendations = false
        index = -1
        caption = null
        attachedCaption = null
        trackChoices.reset()
        captionLoads.reset()
        media = null
        played = null
        preparation.clear()
        resolutions.clearTracks()
        failure = null
        related = emptyList()
        chapters = emptyList()
        player.stop()
        player.clearMediaItems()
        changed()
    }

    internal fun jump(
        position: Int, resumeMs: Long = 0L, play: Boolean = true, allowResume: Boolean = true
    ) {
        val entry = entries.getOrNull(position) ?: return
        recovery.reset()
        videoPositions.finish()
        pausedShort = null
        val preload = shortPreload.take(entry)
        cancelCountdown()
        resolving?.cancel()
        player.pause()
        player.stop()
        player.clearMediaItems()
        index = position
        media = null
        played = null
        captionLoads.reset()
        trackChoices.reset()
        attachedCaption = null
        caption = entry.subtitleFile?.takeIf { it.enabled }?.track
        quality = null
        resolutions.begin()
        userSelectedFormat = false
        fallbackCount = 0
        liveRecovery = false
        fallbackAudio = false
        preferredAudio = prefs.getString("audioLanguage", null)?.takeIf { it.isNotBlank() }
        preferredText = if (entry.subtitleFile != null) null
            else prefs.getString("subtitleLanguage", null)?.takeIf { it.isNotBlank() }
        audio = null
        related = emptyList()
        chapters = emptyList()
        failure = null
        preparation.begin(entry, play && (!locked || prefs.getBoolean(PLAY_LOCK, true)))
        audioOnly = entry.music || audioQueue
        pendingAudioSelection = false
        repeat(repeating)
        changed()
        resolving = scope.launch {
            try {
                if (entry.clip != null) {
                    val result = try {
                        preload?.await() ?: app.engine.inspect(entry.clip.url, entry.clip.itemIndex)
                    } finally {
                        preload?.cancel()
                    }
                    ensureActive()
                    if (entry !== current) return@launch
                    check(result.streams.isNotEmpty()) { "No se encontró una fuente reproducible." }
                    val parts = entry.publicationItems(result)
                    if (parts.size > 1) expandPost(entry, parts)
                    val resolved = if (result.parts.isEmpty()) result else result.copy(parts = emptyList())
                    media = resolved
                    quality = resolutions.initial(resolved.variants)
                    if (resolved.clip.live) current?.markLive()
                    if (current?.live != true)
                        chapters = chapterTimes(resolved.chapters, resolved.clip.seconds * 1000L)
                    audio = resolved.playableAudio(quality).forPlaybackLanguage(preferredAudio) { it.language }
                    if (entry.subtitleFile == null) caption = resolved.playableText(quality).preferredCaption(preferredText)?.let {
                        PlayerCaption(it.url.toUri(), it.label, it.language, MimeTypes.TEXT_VTT)
                    }
                    related = resolved.related.filterNot { it.playlist || it.identity == resolved.clip.identity }
                    // A tap on the cover or headphones may have changed
                    // the requested mode while this same lookup was pending.
                    audioOnly = audioOnly || resolved.formats.all { it.audio }
                }
                val startPlaying = if (entry.clip != null) preparation.take(entry) ?: return@launch else play
                videoPositions.begin(canResume = allowResume && resumeMs == 0L)
                prepare(resumeMs, startPlaying)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                ensureActive()
                preparation.clear()
                failure = error.userMessage()
                changed()
            }
        }
    }

    private fun expandPost(entry: PlayEntry, parts: List<PlayEntry>) {
        val original = naturalOrder.indexOf(entry)
        if (original < 0 || entry !== current) return
        useRecommendations = false
        val existing = queue.mapNotNull { it.clip?.identity }.toHashSet()
        val rest = parts.drop(1).filterNot { it.clip?.identity in existing }
        entries[index] = parts.first()
        naturalOrder[original] = parts.first()
        entries.addAll(index + 1, rest)
        naturalOrder.addAll(original + 1, rest)
    }

    internal fun updateRelated(entry: PlayEntry, clips: List<Clip>) {
        if (entry !== current) return
        related = clips.distinctBy { it.identity }.filterNot { it.playlist || it.identity == entry.clip?.identity }
        changed()
    }

    internal fun advance(delta: Int) {
        if (entries.isEmpty()) return
        if (current?.short == true) {
            // A short loops itself. Explicit navigation stops at the two boundaries.
            if (index + delta in entries.indices) jump(index + delta)
            return
        }
        if (delta > 0 && index == entries.lastIndex && repeating != Player.REPEAT_MODE_ALL) {
            nextSuggestion()?.let { next ->
                entries.add(next)
                naturalOrder.add(next)
            }
        }
        if (entries.size == 1) {
            if (live) return
            player.seekTo(0)
            player.play()
            return
        }
        jump((index + delta + entries.size) % entries.size)
    }

    /** The decoder may not have a MediaItem while a provider is resolving.
     * Keep the latest transport intent until this exact entry is prepared. */
    internal fun requestPlayback(play: Boolean) {
        if (!play) cancelCountdown()
        val allowed = play && current != null && !protectedContent &&
            (!locked || prefs.getBoolean(PLAY_LOCK, true))
        if (allowed) pausedShort = null
        recovery.cancel()
        if (loading) {
            if (preparation.update(allowed)) changed()
        } else if (!allowed) player.pause()
        else if (failure != null || player.playerError != null || player.playbackState == Player.STATE_ENDED)
            toggle()
        else player.play()
    }

    internal fun toggle() {
        if (protectedContent) return
        when {
            waitingForNetwork -> requestPlayback(false)
            failure != null || player.playerError != null -> jump(index, if (live) 0L else player.currentPosition)
            loading -> requestPlayback(!playPending)
            player.playbackState == Player.STATE_ENDED && live -> jump(index)
            player.playbackState == Player.STATE_ENDED -> {
                cancelCountdown()
                player.seekTo(0)
                player.play()
            }
            player.playWhenReady -> player.pause()
            else -> player.play()
        }
    }

    /** Switch a feed session back to video without re-resolving the page.
     * Playback intent belongs to the caller and survives a pending switch. */
    internal fun videoFromFeed(owner: PlayEntry) {
        if (current?.feedOwner !== owner || !audioOnly || protectedContent ||
            failure != null || player.playerError != null) return
        if (loading) {
            audioOnly = false
            audioQueue = false
            changed()
        } else if (media?.formats?.any { !it.audio } == true) changeSource(audioOnly = false)
    }

    internal fun listenInBackground() {
        if (current == null || protectedContent || failure != null || player.playerError != null) return
        audioQueue = true
        if (loading) {
            // The pending resolution uses audioQueue when it prepares the
            // source. Preserve the original request, index and queue order.
            audioOnly = true
            requestPlayback(true)
            changed()
            return
        }
        if (!audioOnly) changeSource(audioOnly = true) else changed()
        if (failure == null && !player.playWhenReady && (!locked || prefs.getBoolean(PLAY_LOCK, true)))
            player.play()
    }

    internal fun detachSubtitle(owner: PlayEntry) {
        if (current !== owner || loading) return
        val file = owner.subtitleFile ?: return
        owner.subtitleFile = null
        when (file.track) {
            caption -> changeSource(caption = null)
            attachedCaption -> changeSource()
            else -> changed()
        }
        trackChoices.forget(file.track)
    }

    /** Disabling or restoring the same loaded sidecar need not restart the
     * main stream. Keep its URI for error attribution until actual removal. */
    internal fun switchCaption(next: PlayerCaption?) {
        val owner = current ?: return
        if (audioOnly || loading || protectedContent || next == caption) return
        val attached = attachedCaption
        val loaded = if (attached != null && (next == null || next == attached) &&
            failure == null && player.playerError == null) player.currentTracks.attachedText() else null
        if (loaded == null) return changeSource(caption = next)
        trackChoices.sidecar(attached)
        pendingTextSelection = false
        caption = next
        preferredText = next?.code
        owner.subtitleFile?.let { it.enabled = it.track == next }
        applyTrack(C.TRACK_TYPE_TEXT, loaded.first.takeIf { next != null }, loaded.second)
        changed()
    }

    /** Variants of one manifest can expose multiple audio languages. Select
     * the supported group without reopening that same media URL. */
    private fun switchManifestAudio(next: AudioTrack?): Boolean {
        val data = media ?: return false
        if (failure != null || player.playerError != null || !data.singleAudioManifest(quality, audio, next))
            return false
        val available = player.currentTracks.playerTracks(C.TRACK_TYPE_AUDIO)
        if (available.isEmpty()) return false
        val selected = next?.let { wanted -> available.manifestAudio(wanted) ?: return false }
        trackChoices.chooseAudio(selected?.key)
        audio = next
        preferredAudio = next?.language
        pendingAudioSelection = false
        fallbackAudio = false
        val params = player.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
            .setPreferredAudioLanguage(preferredAudio)
        if (selected != null) params.setOverrideForType(
            TrackSelectionOverride(selected.group.mediaTrackGroup, selected.index))
        player.trackSelectionParameters = params.build()
        changed()
        return true
    }

    internal fun changeSource(
        quality: VideoVariant? = this.quality, audio: AudioTrack? = this.audio,
        caption: PlayerCaption? = this.caption, audioOnly: Boolean = this.audioOnly
    ) {
        if (loading || current == null || protectedContent) return
        if (this.audio != audio && audio != null && media?.playableAudio(quality)?.contains(audio) != true) return
        if (this.quality != quality && !audioOnly && !this.audioOnly && this.audio == audio &&
            this.caption == caption && failure == null && player.playerError == null &&
            media?.sameVideoManifest(this.quality, quality) == true) {
            this.quality = quality
            userSelectedFormat = quality != null
            resolutions.reselect()
            changed()
            return
        }
        if (this.audio != audio && this.quality == quality && this.caption == caption &&
            this.audioOnly == audioOnly && switchManifestAudio(audio)) return
        videoPositions.checkpoint()
        if (this.quality != quality) userSelectedFormat = quality != null
        if (this.audio != audio) {
            trackChoices.chooseAudio(null)
            preferredAudio = audio?.language
            fallbackAudio = false
        }
        if (this.caption != caption) {
            trackChoices.sidecar(caption ?: this.caption)
            preferredText = caption?.code
            if (caption != null && caption.uri.scheme == "content") current?.subtitleFile = SubtitleFile(caption)
            else current?.subtitleFile?.enabled = false
        }
        this.quality = quality
        this.audio = audio
        this.caption = caption
        this.audioOnly = audioOnly
        if (!audioOnly) audioQueue = false
        cancelCountdown()
        val resume = player.currentPosition.coerceAtLeast(0)
        val play = player.playWhenReady || failure != null || player.playerError != null
        try {
            prepare(resume, play)
        } catch (e: Exception) {
            failure = e.userMessage()
            changed()
        }
    }

    private fun prepare(position: Long, play: Boolean) {
        val entry = current ?: return
        val data = media
        recovery.cancel()
        captionLoads.reset()
        // Manual changes and decoder fallback must use the new audio group.
        if (data != null) audio = data.audioForQuality(audio, quality, preferredAudio)
        // Let embedded audio tags reach onMediaMetadataChanged. The session
        // keeps the filename as its fallback when the file has no title tag.
        val info = MediaMetadata.Builder().setTitle(data?.clip?.title ?: entry.title.takeUnless {
            entry.local?.format?.audio == true
        })
            .setArtist(data?.clip?.author?.takeIf { it.isNotBlank() })
            .setArtworkUri(data?.clip?.cover?.takeIf { it.startsWith("https://") }?.toUri())
            .setMediaType(if (audioOnly) MediaMetadata.MEDIA_TYPE_MUSIC else MediaMetadata.MEDIA_TYPE_VIDEO)
            .build()
        // A quality switch or automatic fallback can move to a different text
        // group. A local file and global captions remain valid across qualities.
        val active = caption
        if (data != null && active != null && !audioOnly) {
            val previous = data.subtitles.firstOrNull { it.url == active.uri.toString() }
            if (previous != null && previous.videos.isNotEmpty()) {
                val next = data.playableText(quality).matchingCaption(previous)
                if (next == null) {
                    caption = null
                    preferredText = null
                    trackChoices.forget(active)
                    message("Los subtítulos elegidos no están disponibles en esta calidad.")
                } else if (next.url != previous.url) {
                    caption = PlayerCaption(next.url.toUri(), next.label, next.language, MimeTypes.TEXT_VTT)
                    trackChoices.sidecar(caption)
                }
            }
        }
        val nextCaption = caption?.takeUnless { audioOnly }
        if (attachedCaption != null && nextCaption != null && attachedCaption != nextCaption) {
            // A previous text override belongs to the old source. Release its
            // renderer before changing sidecars, even on the same media URI.
            pendingTextSelection = false
            pendingAudioSelection = false
            player.stop()
            player.clearMediaItems()
        }
        attachedCaption = nextCaption
        val subtitles = attachedCaption?.let {
            val id = "$CAPTION_ID-${++captionGeneration}"
            listOf(MediaItem.SubtitleConfiguration.Builder(it.uri).setId(id)
                .setLanguage(it.code).setLabel(it.name).setMimeType(it.mime)
                .setSelectionFlags(C.SELECTION_FLAG_DEFAULT).build())
        }.orEmpty()
        resolutions.clearTracks()
        val params = player.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
            .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, audioOnly)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, audioOnly ||
                (caption == null && preferredText == null && !trackChoices.hasText))
            .setPreferredAudioLanguage(audio?.language ?: preferredAudio)
            .setPreferredTextLanguage(caption?.code ?: preferredText)
        player.trackSelectionParameters = params.build()
        failure = null
        pendingAudioSelection = false
        pendingTextSelection = subtitles.isNotEmpty()
        if (entry.local != null) {
            val file = MediaItem.Builder().setUri(entry.local.uri.toUri()).setMediaId(entry.key)
                .setMediaMetadata(info).setSubtitleConfigurations(subtitles).build()
            if (attachedCaption?.mime == MimeTypes.APPLICATION_SUBRIP || attachedCaption?.mime == MimeTypes.TEXT_VTT) {
                val source = DefaultDataSource.Factory(this).captionMediaSource(file, attachedCaption)
                if (position <= 0L) player.setMediaSource(source) else player.setMediaSource(source, position)
            } else if (entry.live || position <= 0L) player.setMediaItem(file) else player.setMediaItem(file, position)
        } else {
            checkNotNull(data)
            val video = (quality?.streams ?: data.streams)
            val otherAudio = audio?.source
            val audioSource = otherAudio ?: data.defaultAudio(quality)?.takeUnless { fallbackAudio }
            val parts = when {
                audioOnly && audioSource != null -> listOf(audioSource)
                audioOnly && fallbackAudio -> data.variants.firstOrNull { it.streams.size == 1 }?.streams ?: video
                otherAudio != null && video.isNotEmpty() -> listOf(video.first(), otherAudio)
                else -> video
            }.distinctBy { it.url }
            pendingAudioSelection = otherAudio != null && (parts.size > 1 || otherAudio.manifestMime() != null)
            val sources = parts.mapIndexed { i, part ->
                val http = DefaultHttpDataSource.Factory().setDefaultRequestProperties(part.headers)
                    .setConnectTimeoutMs(15000).setReadTimeoutMs(20000)
                val item = MediaItem.Builder().setUri(part.playbackAddress()).setMediaId(entry.key).setMediaMetadata(info)
                if (i == 0) item.setSubtitleConfigurations(subtitles)
                part.manifestMime()?.let(item::setMimeType)
                val ordinary = DefaultDataSource.Factory(this, http)
                val selected = caption?.uri?.takeIf { i == 0 && subtitles.isNotEmpty() }
                val track = selected?.let { uri -> data.playableText(quality).firstOrNull { it.url == uri.toString() } }
                val factory = ordinary.withCaption(track, selected, prefs.getBoolean("youtubeRestricted", false))
                factory.captionMediaSource(item.build(), if (i == 0) attachedCaption else null)
            }
            check(sources.isNotEmpty()) { "Formato no disponible." }
            val source = if (sources.size == 1) sources.first()
                else MergingMediaSource(true, *sources.toTypedArray())
            // Position zero is the start of a moving DVR window. Let Media3
            // pick the live edge, including on a retry or a track switch.
            if (entry.live || position <= 0L) player.setMediaSource(source)
            else player.setMediaSource(source, position)
            if (entry.live) {
                player.repeatMode = Player.REPEAT_MODE_OFF
                if (player.playbackParameters.speed != 1f) player.setPlaybackSpeed(1f)
            }
        }
        trackChoices.prepare(audioOnly)
        player.prepare()
        // Navigating away during extraction must not start a hidden looping video.
        player.playWhenReady = play && (pausedShort !== entry || audioOnly) &&
            (!locked || prefs.getBoolean(PLAY_LOCK, true))
        changed()
    }

    internal fun selectEmbedded(type: Int, group: Tracks.Group?, index: Int = 0) {
        if (loading || current == null || protectedContent) return
        val tracks = player.currentTracks.playerTracks(type)
        val target = group?.let { selected ->
            tracks.firstOrNull { it.group.mediaTrackGroup == selected.mediaTrackGroup && it.index == index }
                ?: return
        }
        if (type == C.TRACK_TYPE_TEXT) {
            pendingTextSelection = false
            trackChoices.chooseText(target?.key, tracks.firstOrNull { it.selected }?.key)
            caption = null
            current?.subtitleFile?.enabled = false
            preferredText = target?.key?.language
        } else if (type == C.TRACK_TYPE_AUDIO) {
            pendingAudioSelection = false
            trackChoices.chooseAudio(target?.key)
            preferredAudio = target?.key?.language
        } else return
        applyTrack(type, target?.group, index)
        changed()
    }

    private fun applyTrack(type: Int, group: Tracks.Group?, index: Int) {
        val params = player.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(type).setTrackTypeDisabled(type, group == null)
        if (group != null) params.setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, index))
        player.trackSelectionParameters = params.build()
    }

    override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) {
        if (current?.local?.format?.audio == true) controls.localMetadata(mediaMetadata, scope)
    }

    override fun onTracksChanged(tracks: Tracks) {
        if (resolutions.tracksChanged(tracks)) changed()
        if (current != null && !live && chapters.isEmpty()) {
            val tags = trackChapters(tracks, player.duration)
            if (tags.isNotEmpty()) {
                chapters = tags
                changed()
            }
        }
        trackChoices.restore(tracks) { type, selected -> applyTrack(type, selected.group, selected.index) }
        val wanted = audio
        if (pendingAudioSelection && wanted != null && tracks.groups.any { it.type == C.TRACK_TYPE_AUDIO }) {
            pendingAudioSelection = false
            val primary = (quality?.streams ?: media?.streams)?.firstOrNull()
            val secondary = !audioOnly && primary != null && primary.url != wanted.source.url
            tracks.playerTracks(C.TRACK_TYPE_AUDIO).manifestAudio(wanted, secondary)?.let {
                applyTrack(C.TRACK_TYPE_AUDIO, it.group, it.index)
            }
        }
        if (pendingTextSelection) tracks.attachedText()?.let { (group, index) ->
            pendingTextSelection = false
            if (!group.isTrackSelected(index)) applyTrack(C.TRACK_TYPE_TEXT, group, index)
        }
    }

    internal fun cancelCountdown() {
        if (countdown == null && automaticNext == null && remaining == 0 && !dataWarning) return
        dataWarning = false
        countdown?.cancel()
        countdown = null
        automaticNext = null
        remaining = 0
        changed()
    }

    internal fun upcoming(): PlayEntry? = entries.getOrNull(index + 1)
        ?: entries.firstOrNull()?.takeIf { current?.short != true && repeating == Player.REPEAT_MODE_ALL }
        ?: nextSuggestion()

    private fun nextSuggestion(): PlayEntry? {
        if (!useRecommendations) return null
        val suggested = related.firstOrNull { clip -> entries.none { it.clip?.identity == clip.identity } } ?: return null
        return PlayEntry(clip = suggested, music = audioOnly)
    }

    private val continuousPlay get() = allowQueueTransition(
        player.playWhenReady, player.playbackSuppressionReason, locked, prefs.getBoolean(PLAY_LOCK, true)
    )

    private fun canAutoplay(next: PlayEntry): Boolean {
        if (!continuousPlay) return false
        if (next.local != null) return true
        if (!prefs.getBoolean(PLAY_AUTO, true)) return false
        if (!prefs.getBoolean(PLAY_WIFI, false)) return true
        val capabilities = network.getNetworkCapabilities(network.activeNetwork)
        if (capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true) return true
        dataWarning = capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true
        if (dataWarning) changed()
        return false
    }

    private fun onEnded() {
        if (live) return
        val next = upcoming() ?: return
        if (!canAutoplay(next)) return
        countdown?.cancel()
        automaticNext = next
        countdown = scope.launch {
            // Let the timeline callback finish before replacing the current source.
            yield()
            if (current?.clip != null && !audioOnly) {
                for (n in 5 downTo 1) {
                    remaining = n
                    changed()
                    delay(1000)
                }
            }
            remaining = 0
            val latest = upcoming()
            if (next === automaticNext && latest != null && canAutoplay(latest) &&
                player.playbackState == Player.STATE_ENDED) {
                advance(1)
            } else {
                automaticNext = null
                countdown = null
            }
            changed()
        }
    }

    override fun onEvents(player: Player, events: Player.Events) {
        if (automaticNext != null && !continuousPlay) cancelCountdown()
        if (waitingForNetwork && (!continuousPlay || player.playerError == null)) recovery.cancel()
        val item = current
        if (item != null && !item.live && player.isCurrentMediaItemLive &&
            player.currentMediaItem?.mediaId == item.key) {
            item.markLive()
            // A provider can present a live timeline after a static preview.
            // Keep the controller, format actions and queue entry in agreement.
            media = media?.let { it.copy(clip = it.clip.copy(live = true, seconds = 0)) }
            chapters = emptyList()
            player.repeatMode = Player.REPEAT_MODE_OFF
            if (player.playbackParameters.speed != 1f) player.setPlaybackSpeed(1f)
            changed()
        }
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
        if (playbackState == Player.STATE_READY) videoPositions.ready()
        if (playbackState == Player.STATE_ENDED) {
            videoPositions.checkpoint()
            onEnded()
        }
        if (playbackState != Player.STATE_ENDED && (remaining > 0 || dataWarning)) cancelCountdown()
    }

    override fun onPlayerError(error: PlaybackException) {
        if (protectedPlayback(error.errorCode)) return
        val data = media
        val entry = current ?: return
        val http = generateSequence<Throwable>(error) { it.cause }.take(8)
            .filterIsInstance<HttpDataSource.HttpDataSourceException>().firstOrNull()
        val sidecar = attachedCaption
        val failed = http?.dataSpec?.uri ?: sidecar?.uri?.takeIf { captionLoads.failed(error) }
        val status = (http as? HttpDataSource.InvalidResponseCodeException)?.responseCode
        val captionFailed = failed != null && failed == sidecar?.uri
        if (!captionFailed && (terminalPlayback(error.errorCode, status) || data == null)) return
        val position = player.currentPosition
        val play = player.playWhenReady
        // Wait for ExoPlayer to finish publishing the error before replacing a
        // failed source. A user action or another entry always takes priority.
        scope.launch {
            yield()
            if (entry !== current || player.playerError !== error) return@launch
            if (entry.canResumeNetwork(error.errorCode, status, play) && recovery.schedule(
                    allowed = { current === entry && player.playerError === error && continuousPlay },
                    resume = {
                        if (live) player.seekToDefaultPosition()
                        // With the current source still set, Media3 resumes VOD at
                        // the last position and preserves track selections.
                        player.prepare()
                    }
                )) return@launch
            when {
                live && !liveRecovery && error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW -> {
                    liveRecovery = true
                    player.seekToDefaultPosition()
                    player.prepare()
                    return@launch
                }
                captionFailed -> {
                    trackChoices.forget(sidecar)
                    if (caption == sidecar) {
                        caption = null
                        entry.subtitleFile?.enabled = false
                        preferredText = null
                        message("No se pudieron cargar los subtítulos.")
                    }
                }
                data == null -> return@launch
                failed != null && failed.toString() == audio?.source?.url &&
                    failed.toString() != (quality?.streams ?: data.streams).firstOrNull()?.url -> {
                    audio = null
                    preferredAudio = null
                    message("No se pudo cargar esa pista. Se usará el audio original.")
                }
                failed != null && audioOnly && !fallbackAudio &&
                    failed.toString() == data.audioStream?.url && data.streams.firstOrNull()?.url != failed.toString() -> {
                    fallbackAudio = true
                }
                else -> {
                    if (audioOnly || userSelectedFormat || fallbackCount >= 2) return@launch
                    if (error.errorCode !in setOf(PlaybackException.ERROR_CODE_DECODING_FAILED,
                            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
                            PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
                            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
                            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
                            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED)) return@launch
                    val first = (quality?.streams ?: data.streams).firstOrNull()?.url
                    val maxHeight = resolutions.limit(if (fallbackCount == 0) 720 else 480)
                    quality = data.variants.filter {
                        it.streams.isNotEmpty() && it.streams.first().url != first && it.height in 1..maxHeight
                    }.maxByOrNull { it.height } ?: return@launch
                    fallbackCount++
                }
            }
            try {
                prepare(position, play && continuousPlay)
            } catch (failure: Exception) {
                this@PlaybackService.failure = failure.userMessage()
                changed()
            }
        }
    }

    override fun onPositionDiscontinuity(
        oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int
    ) {
        if (reason == Player.DISCONTINUITY_REASON_SEEK) {
            videoPositions.checkpoint()
            musicMemory.checkpoint()
        }
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        if (!isPlaying) {
            videoPositions.playing(false)
            musicMemory.playing(false)
            return
        }
        val entry = current ?: return
        if (locked && !prefs.getBoolean(PLAY_LOCK, true)) {
            player.pause()
            return
        }
        recovery.reset()
        pausedShort = null
        if (played !== entry) {
            played = entry
            entry.local?.takeIf { entry.recordHistory && it.uri.startsWith("content://") }?.let { recordLocalPlay(it) }
            changed()
        }
        videoPositions.playing(true)
        musicMemory.playing(true)
    }
}
