package org.snapseal.nativeapp

import android.content.ComponentName
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.text.TextUtils
import android.util.Size
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.core.view.isNotEmpty
import androidx.core.view.isVisible
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ViewModelProvider
import java.lang.ref.WeakReference
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(UnstableApi::class)
class Playback(private val activity: MainActivity) {
    val mini = activity.row().apply { visibility = View.GONE }
    private val token by lazy(LazyThreadSafetyMode.NONE) {
        SessionToken(activity, ComponentName(activity, PlaybackService::class.java))
    }
    private var connection: ListenableFuture<MediaController>? = null
    private var service: PlaybackService? = null
    private var baseHost: LinearLayout? = null
    private var baseIndex = 0
    private var activeLayer: View? = null
    private var screen: PlayerScreen? = null
    private var card: PlayerInline? = null
    private var startingCard = false
    private val pending = mutableListOf<(PlaybackService) -> Unit>()
    private var updates: Job? = null
    private val retained = ViewModelProvider(activity)[PlayerPresentation::class.java]
    private var history: PlayEntry? = retained.played?.get()
    private var feed = retained.feed
    private val feedEntry get() = feed?.item
    private var miniEntry: PlayEntry? = null
    private var onlineMini: PlayerMini? = null
    private var restoration: Job? = null
    private var remembered: SavedMusic? = null
    private val memoryChanges = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (remembered != null && (key == null || key == "generation")) {
            remembered = null
            placeMini()
        }
    }
    private var miniTitle: TextView? = null
    private var miniPlay: ImageView? = null
    private var miniNext: ImageView? = null
    private var miniCover: String? = null
    private var libraryUri: String? = null
    private var libraryPlaying = false
    private var libraryPending = false
    private var documentResult: ((Uri) -> Unit)? = null
    private val document = activity.registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val receive = documentResult
        documentResult = null
        screen?.externalActivity(false)
        if (uri != null) receive?.invoke(uri)
    }
    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) { refresh() }
    }

    init {
        activity.addOnConfigurationChangedListener {
            screen?.configurationChanged()
            card?.configurationChanged(it.orientation)
            placeMini()
        }
        activity.addOnPictureInPictureModeChangedListener { screen?.pipChanged(it.isInPictureInPictureMode) }
        if (Build.VERSION.SDK_INT < 31) {
            activity.addOnUserLeaveHintListener {
                if (documentResult == null) screen?.pictureInPicture(automatic = true)
            }
        }
        activity.lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onPause(owner: LifecycleOwner) {
                screen?.suspendWork()
                card?.suspendWork()
            }
            override fun onStop(owner: LifecycleOwner) {
                clearCard()
                retained.page = screen?.presentation()
                retained.feed = feed
                retained.played = history?.let { WeakReference(it) }
                onlineMini?.let { retained.anchor = it.anchor }
                screen?.hidden()
            }
            override fun onResume(owner: LifecycleOwner) {
                retained.page = null
                retained.feed = null
                screen?.resumeWork()
                if (screen == null && feedEntry != null) refresh()
                if (documentResult == null) screen?.externalActivity(false)
            }
        })
        activity.addOnNewIntentListener { onIntent(it) }
        val restored = retained.take()
        if (PlaybackService.instance != null) {
            if (restored != null && !activity.intent.getBooleanExtra("openPlayer", false)) {
                connected { active ->
                    if (activeLayer == null && restored.matches(active.current, active.audioOnly))
                        show(active, restored)
                }
            } else {
                connect()
                onIntent(activity.intent)
            }
        }
        if (PlaybackService.instance?.current == null) {
            // Restoring the invitation must not bind to the service, load an
            // image, fetch a stream, alter history or request audio focus.
            restoration = activity.lifecycleScope.launch {
                val saved = activity.loadRememberedMusic() ?: return@launch
                if (pending.isNotEmpty() || PlaybackService.instance?.current != null ||
                    !saved.validFor(activity) || activity.isDestroyed) return@launch
                remembered = saved
                activity.musicRestore.registerOnSharedPreferenceChangeListener(memoryChanges)
                activity.window.decorView.post { if (!activity.isDestroyed) placeMini() }
            }
        }
    }

    private fun savedQueue(): SavedMusic? {
        val snapshot = remembered ?: return null
        if (snapshot.validFor(activity)) return snapshot
        remembered = null
        return null
    }

    private fun resumeSaved(index: Int? = null) {
        val saved = savedQueue() ?: return
        val selected = index ?: saved.selected
        if (selected !in saved.clips.indices) return
        connected(replace = true) { active ->
            if (savedQueue() !== saved || active.current != null) return@connected
            val position = if (selected == saved.selected) saved.positionMs else 0L
            active.start(saved.clips.map { PlayEntry(clip = it, music = true) }, selected, resumeMs = position)
            active.musicMemory.restored(saved)
            show(active)
        }
    }

    private fun forgetSaved() {
        if (savedQueue() != null) activity.clearPlaybackQueue()
        remembered = null
        placeMini()
    }

    private fun onIntent(intent: Intent) {
        if (intent.getBooleanExtra("openPlayer", false) && PlaybackService.instance != null) {
            intent.removeExtra("openPlayer")
            connected { show(it) }
        }
    }

    internal fun pickDocument(receive: (Uri) -> Unit) {
        if (documentResult != null) return
        documentResult = receive
        screen?.externalActivity(true)
        try {
            // Providers often advertise .lrc, .srt and .vtt as octet-stream.
            document.launch(arrayOf("*/*"))
        } catch (_: android.content.ActivityNotFoundException) {
            documentResult = null
            screen?.externalActivity(false)
            activity.message("No se encontró un selector de archivos.")
        }
    }

    private fun connect() {
        if (connection != null) return
        val future = retained.reconnect() ?: MediaController.Builder(activity.applicationContext, token).buildAsync()
        connection = future
        future.addListener({
            if (activity.isDestroyed || future !== connection || future.isCancelled) return@addListener
            val active = PlaybackService.instance
            if (active == null || runCatching { future.get() }.isFailure) {
                pending.clear()
                activity.message("No se pudo abrir el reproductor.")
                disconnect()
                return@addListener
            }
            service = active
            active.player.addListener(listener)
            updates = activity.lifecycleScope.launch { active.changes.collect { refresh() } }
            val actions = pending.toList()
            pending.clear()
            actions.forEach { it(active) }
        }, activity.mainExecutor)
    }

    private fun connected(replace: Boolean = false, action: (PlaybackService) -> Unit) {
        if (service != null && service !== PlaybackService.instance) disconnect()
        val current = service
        if (current != null) {
            action(current)
        } else {
            if (replace) pending.clear()
            pending.add(action)
            connect()
        }
    }

    private fun refresh() {
        val active = service ?: return
        if (active !== PlaybackService.instance) return
        if (active.current != null) {
            restoration?.cancel()
            restoration = null
            remembered = null
        }
        val playing = active.played
        if (playing !== history) {
            history = playing
            if (playing?.clip != null && playing.recordHistory) {
                val original = playing.clip
                // A resolved URL may be a temporary stream. Keep the requested publication and part.
                val info = active.media?.clip
                activity.addHistory(info?.copy(url = original.url, itemIndex = original.itemIndex) ?: original)
            }
        }
        displayMini(active)
        screen?.syncPictureInPicture()
        val uri = active.current?.local?.uri
        val running = uri != null && active.player.isPlaying
        if (uri != libraryUri || running != libraryPlaying) {
            libraryUri = uri
            libraryPlaying = running
            if (!libraryPending) {
                // MainActivity constructs the player before the library.
                libraryPending = true
                activity.window.decorView.post {
                    libraryPending = false
                    if (!activity.isDestroyed) activity.files.updatePlayback()
                }
            }
        }
        screen?.update()
    }

    /** Keep a single bar in the closest flexible page. A bottom sheet is a
     * FrameLayout, so the visible page keeps its own bar under the dim layer. */
    internal fun dock(layer: View?) {
        activeLayer = layer
        screen?.visibleLayer(layer)
        if (layer !== screen?.root) {
            screen?.suspendWork()
            // A transient sheet keeps the active video visible underneath.
            if (layer is LinearLayout) screen?.hidden()
        } else screen?.resumeWork()
        screen?.syncPictureInPicture()
        val active = service?.takeIf { it === PlaybackService.instance }
        if (active != null) displayMini(active) else placeMini()
        // Some library pages fill their content immediately after push().
        if (layer is LinearLayout) layer.post {
            if (activeLayer === layer && !activity.isDestroyed) placeMini()
        }
    }

    private fun placeMini() {
        val initial = baseHost ?: (mini.parent as? LinearLayout)?.also {
            baseHost = it
            baseIndex = it.indexOfChild(mini)
        } ?: return
        val layers = initial.parent as? FrameLayout ?: return
        val active = service?.takeIf { it === PlaybackService.instance && it.current != null }
        val saved = if (active == null) savedQueue() else null
        val entry = active?.current ?: saved?.entry
        val secure = (activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0
        val layer = activeLayer
        // Never cover a sheet, picture-in-picture window, secure page or the player itself.
        if ((active?.audioOnly == true || saved != null) &&
            entry?.clip != null && !activity.isInPictureInPictureMode && !secure &&
            (layer == null || layer is LinearLayout && layer.orientation == LinearLayout.VERTICAL) &&
            !activity.isFinishing && !activity.isDestroyed) {
            val floating = onlineMini ?: PlayerMini(activity, { show(it) }, ::openQueue, ::stop,
                { resumeSaved() }, ::forgetSaved, retained.anchor).also { onlineMini = it }
            floating.show(layers, active, entry, saved)
        } else onlineMini?.remove()
        var host = initial
        val top = activeLayer?.let { layers.indexOfChild(it) } ?: -1
        if (mini.isVisible && top > 0) {
            for (i in top downTo 1) {
                val page = layers.getChildAt(i) as? LinearLayout ?: continue
                if (page.orientation != LinearLayout.VERTICAL) continue
                val flexible = (0 until page.childCount).any { child ->
                    val params = page.getChildAt(child).layoutParams as? LinearLayout.LayoutParams
                    (params?.weight ?: 0f) > 0f
                }
                if (flexible) {
                    host = page
                    break
                }
            }
        }
        val previous = mini.parent as? ViewGroup
        if (previous === host) return
        previous?.removeView(mini)
        val index = if (host === initial) baseIndex.coerceIn(0, initial.childCount) else host.childCount
        host.addView(mini, index, LinearLayout.LayoutParams(full, wrap))
    }

    private fun displayMini(active: PlaybackService) = with(activity) {
        if (startingCard) return@with
        val entry = active.current
        if (entry == null || feedEntry !== entry.feedOwner) feed = null
        val currentCard = card
        if (currentCard != null) {
            when {
                !currentCard.owns(active) || isInPictureInPictureMode || isFinishing || isDestroyed ||
                    (window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0 -> clearCard()
                screen != null -> currentCard.park()
                activeLayer === currentCard.layer -> currentCard.update()
                activeLayer !is FrameLayout -> clearCard()
                else -> currentCard.suspendWork()
            }
        }
        if (card?.attached == true ||
            screen != null && (activeLayer === screen?.root || activeLayer is FrameLayout && !mini.isVisible)) {
            // The full page owns this surface. Avoid decoding a hidden second cover.
            mini.visibility = View.GONE
            placeMini()
            return@with
        }
        if (entry == null || (entry.clip != null && active.audioOnly) ||
            (!active.loading && active.failure == null && active.player.currentMediaItem == null)) {
            mini.visibility = View.GONE
            placeMini()
            if (mini.isNotEmpty()) {
                miniEntry = null
                miniCover = null
                miniTitle = null
                miniPlay = null
                miniNext = null
                mini.removeAllViews()
            }
            return@with
        }
        val snapshot = feed?.takeIf { it.item === entry.feedOwner }
        val cover = if (snapshot != null) null else active.media?.clip?.cover ?: entry.clip?.cover
        if (miniEntry !== entry || miniCover != cover) {
            mini.removeAllViews()
            miniEntry = entry
            miniCover = cover
            mini.setBackgroundColor(page)
            val picture = playerCover(entry, active.media?.clip, 48, snapshot = snapshot)
            mini.put(picture, 48, 48, left = 16, top = 8, right = 16, bottom = 8)
            miniTitle = label("", 14, ink).apply { marquee() }
            mini.put(miniTitle!!, 0, 56, 1f, right = 16)
            miniPlay = buttonIcon(R.drawable.ic_play, "Reproducir") { active.toggle() }
            mini.put(miniPlay!!, 40, 40)
            miniNext = buttonIcon(R.drawable.player_next, "Siguiente") { active.advance(1) }
            mini.put(miniNext!!, 40, 40)
            mini.put(buttonIcon(R.drawable.ic_close, "Detener") { stop() }, 40, 40, right = 8)
            mini.action { show(active) }
            mini.setOnLongClickListener { openQueue(); true }
        }
        mini.visibility = View.VISIBLE
        placeMini()
        val name = active.media?.clip?.title ?: entry.title
        val title = if (entry.live) uiText("EN DIRECTO") + " · " + name else name
        if (miniTitle?.text?.toString() != title) miniTitle?.text = title
        miniPlay?.playIcon(active)
        miniNext?.isEnabled = active.canSkip(1)
        miniNext?.alpha = if (active.canSkip(1)) 1f else .32f
    }

    fun local(task: Transfer) = playList(listOf(task))

    /** Binding is asynchronous on the first tap. A recycled row, a sheet or
     * a different tab wins over the obsolete request, before any extraction. */
    internal fun playInline(slot: FeedPlayerSlot, clip: Clip) {
        val token = slot.generation
        val layer = activeLayer
        if (!slot.accepts(clip, token) || isCollectionUrl(clip.url)) return
        connected(replace = true) { active ->
            if (activeLayer !== layer || !slot.accepts(clip, token)) return@connected
            if (screen != null) {
                open(clip, false)
                return@connected
            }
            clearCard()
            startingCard = true
            try {
                val existing = active.current?.feedOwner
                if (existing != null && existing === feedEntry && existing.clip?.identity == clip.identity) {
                    if (active.audioOnly) active.videoFromFeed(existing)
                    active.requestPlayback(true)
                } else active.start(listOf(PlayEntry(clip = clip)), recommendations = false)
            } finally { startingCard = false }
            val entry = active.current?.feedOwner ?: return@connected
            if (entry.clip?.identity == clip.identity && !active.audioOnly && slot.accepts(clip, token)) {
                feed = FeedSnapshot(entry, slot.snapshot(clip))
                miniEntry = null
                card = PlayerInline(activity, slot, layer, active, entry,
                    expand = { full, automatic -> expandCard(active, entry, full, automatic) },
                    minimize = {
                        if (card?.slot === slot && card?.entry === entry) {
                            clearCard()
                            // The adapter may still be inside removeAllViewsInLayout.
                            activity.window.decorView.post {
                                if (!activity.isDestroyed && active === service && active.current?.feedOwner === entry) refresh()
                            }
                        }
                    })
            } else if (active.audioOnly && entry.clip?.identity == clip.identity && slot.accepts(clip, token)) {
                // An audio-only publication still has a useful detail view.
                show(active)
            }
            refresh()
        }
    }

    /** The headphones keep the list in place. If this card is already
     * resolving or playing, switch its own session without another lookup. */
    internal fun listenFromFeed(slot: FeedPlayerSlot, clip: Clip) {
        val token = slot.generation
        val layer = activeLayer
        if (!slot.accepts(clip, token)) return
        if (isCollectionUrl(clip.url) || screen != null || layer is FrameLayout) {
            open(clip, true)
            return
        }
        connected(replace = true) { active ->
            if (screen != null || activeLayer !== layer || !slot.accepts(clip, token)) return@connected
            val existing = active.current?.feedOwner
            val reuse = existing != null && existing === feedEntry && existing.clip?.identity == clip.identity &&
                active.failure == null && active.player.playerError == null && !active.protectedContent
            if (!reuse && active.protectedContent && existing?.clip?.identity == clip.identity) {
                activity.message("Este contenido está protegido.")
                return@connected
            }
            clearCard()
            startingCard = true
            try {
                if (reuse) {
                    if (active.audioOnly) active.requestPlayback(true) else active.listenInBackground()
                } else {
                    val item = PlayEntry(clip = clip, music = true)
                    active.start(listOf(item))
                }
                val owner = active.current?.feedOwner
                if (owner?.clip?.identity == clip.identity) {
                    feed = FeedSnapshot(owner, slot.snapshot(clip) ?: feed?.takeIf { it.item === owner }?.image)
                }
            } finally { startingCard = false }
            refresh()
        }
    }

    internal fun inlineDetails(slot: FeedPlayerSlot, clip: Clip): Boolean {
        val active = service ?: return false
        val entry = active.current?.feedOwner ?: return false
        if (active !== PlaybackService.instance || entry !== feedEntry || active.audioOnly ||
            entry.clip?.identity != clip.identity || !slot.accepts(clip, slot.generation)) return false
        show(active)
        return true
    }

    private fun expandCard(active: PlaybackService, entry: PlayEntry, full: Boolean, automatic: Boolean) {
        val selected = active.current ?: return
        if (service !== active || selected.feedOwner !== entry || card?.attached != true || screen != null) return
        val state = if (full) PlayerPage(selected, false, false, true, automatic, activity.requestedOrientation, null) else null
        show(active, state)
        if (full) screen?.let { host ->
            host.returnToFeed = {
                if (screen === host && active.current?.feedOwner === entry && !active.audioOnly) host.close()
            }
        }
    }

    internal fun feedSnapshot(selected: PlayEntry): FeedSnapshot? {
        val owner = selected.feedOwner
        if (owner !== feedEntry) return null
        if (feed?.image == null) {
            val active = card?.takeIf { it.entry === owner }
            if (active != null) owner.clip?.let { active.slot.snapshot(it) }?.let { feed = FeedSnapshot(owner, it) }
        }
        return feed
    }

    private fun clearCard() {
        val old = card ?: return
        // Artwork may have finished while the card was playing.
        feedSnapshot(old.entry)
        card = null
        old.dispose()
    }

    fun playList(items: List<Transfer>, start: Int = 0, shuffle: Boolean = false) {
        if (items.isEmpty()) return
        connected(replace = true) {
            it.start(items.map { file -> PlayEntry(local = file) }, start, shuffle)
            show(it)
        }
    }

    fun enqueue(items: List<Transfer>, next: Boolean = false) {
        if (items.isEmpty()) return
        connected { it.enqueue(items.map { file -> PlayEntry(local = file) }, next) }
    }

    fun enqueueOnline(
        clips: List<Clip>, next: Boolean = false, music: Boolean = false, privateSession: Boolean = false
    ) {
        val items = clips.filterNot { it.playlist }.map {
            PlayEntry(clip = it, music = music, recordHistory = !privateSession)
        }
        if (items.isNotEmpty()) connected { it.enqueue(items, next) }
    }

    fun open(clip: Clip, music: Boolean, privateSession: Boolean = false) {
        when {
            clip.playlist -> activity.showCollection(clip)
            !music && clip.url.toUri().path?.startsWith("/shorts/") == true ->
                openShorts(listOf(clip), privateSession = privateSession)
            else -> openList(listOf(clip), music = music, privateSession = privateSession)
        }
    }

    /** A single, non-persistent preview. No visit or automatic recommendations. */
    internal fun preview(clip: Clip) = connected(replace = true) { active ->
        active.start(listOf(PlayEntry(clip = clip, recordHistory = false)))
        show(active)
    }

    fun openList(
        clips: List<Clip>, start: Int = 0, music: Boolean = false, privateSession: Boolean = false
    ) = startOnline(clips, start, music, false, privateSession = privateSession)

    fun openShorts(
        clips: List<Clip>, start: Int = 0, continuation: ShortsContinuation? = null,
        privateSession: Boolean = false
    ) {
        val selected = clips.getOrNull(start)?.shortKey()
        val items = clips.filterNot { it.playlist }.distinctBy { it.shortKey() }
        val at = items.indexOfFirst { it.shortKey() == selected }.coerceAtLeast(0)
        startOnline(items, at, false, true, continuation, privateSession)
    }

    private fun startOnline(
        clips: List<Clip>, start: Int, music: Boolean, shorts: Boolean,
        continuation: ShortsContinuation? = null, privateSession: Boolean = false
    ) {
        val items = clips.filterNot { it.playlist }
        val selected = items.indexOf(clips.getOrNull(start)).coerceAtLeast(0)
        if (items.isEmpty()) return
        connected(replace = true) { active ->
            active.start(items.map {
                PlayEntry(clip = it, music = music, short = shorts, recordHistory = !privateSession)
            }, selected, shorts = continuation.takeUnless { privateSession })
            show(active)
        }
    }

    internal fun openQueuePage(entry: PlayEntry) {
        val active = service ?: return
        val page = entry.publicPage() ?: return
        if (active !== PlaybackService.instance || activity.isInPictureInPictureMode) return
        val host = screen?.takeIf { activity.isTop(it.root) }
        if (host != null) host.visitPage(page) else {
            active.requestPlayback(false)
            activity.browser(page)
        }
    }

    fun openQueue() {
        val active = service
        val saved = savedQueue()
        when {
            active?.current != null -> activity.queueSheet(active, listen = {
                val host = screen?.takeIf { activity.isTop(it.root) && it.selected === active.current }
                if (host != null) host.listenInBackground() else active.listenInBackground()
            }) { show(active) }
            saved != null -> activity.savedMusicSheet(saved, { resumeSaved(it) }, ::forgetSaved)
            else -> activity.message("La cola está vacía.")
        }
    }

    fun stop() {
        pending.clear()
        clearCard()
        feed = null
        service?.stopPlayback()
        screen?.let { if (activity.isTop(it.root)) it.close() }
    }

    fun stopIfPlaying(uris: Set<String>) {
        if (uris.isEmpty()) return
        if (service != null || pending.isNotEmpty()) connected { it.removeFiles(uris) }
        refresh()
    }

    private fun show(active: PlaybackService, restored: PlayerPage? = null) {
        if (active.current == null || activity.isDestroyed) return
        card?.park()
        val existing = screen
        if (existing != null) {
            // SurfaceView must remain unique. A notification may be selected
            // while an options panel or a channel is above the same player.
            while (existing.root.parent != null && !activity.isTop(existing.root)) activity.pop()
            if (activity.isTop(existing.root)) {
                existing.update()
                return
            }
        }
        val view = PlayerScreen(activity, active, restored)
        screen = view
        activity.push(view.root, dispose = {
            if (screen === view) screen = null
            view.dispose()
        }, onBack = { view.back() })
        view.update()
    }

    private fun disconnect(retain: Boolean = false) {
        clearCard()
        feed = null
        updates?.cancel()
        service?.takeIf { it === PlaybackService.instance }?.player?.removeListener(listener)
        service = null
        connection?.let {
            if (retain && it.isDone && !it.isCancelled) retained.keep(it)
            else MediaController.releaseFuture(it)
        }
        connection = null
    }

    fun release() {
        pending.clear()
        documentResult = null
        activeLayer = null
        baseHost = null
        restoration?.cancel()
        activity.musicRestore.unregisterOnSharedPreferenceChangeListener(memoryChanges)
        remembered = null
        onlineMini?.dispose()
        onlineMini = null
        disconnect(retain = activity.isChangingConfigurations && service?.current != null)
    }
}

internal fun TextView.marquee() {
    setSingleLine(true)
    ellipsize = TextUtils.TruncateAt.MARQUEE
    marqueeRepeatLimit = -1
    isSelected = true
}

internal fun PlaybackService.canSkip(direction: Int) =
    if (current?.short == true) index + direction in queue.indices
    else queue.size > 1 || (direction > 0 && upcoming()?.let { it !== current } == true)

internal fun ImageView.playIcon(active: PlaybackService) {
    val p = active.player
    val pause = if (active.waitingForNetwork) true else if (active.loading) active.playPending else
        p.playWhenReady && p.playbackState != Player.STATE_ENDED &&
            p.playerError == null && active.failure == null
    val blocked = active.protectedContent
    val id = when {
        blocked -> R.drawable.player_lock
        pause -> R.drawable.ic_pause
        p.playerError != null || active.failure != null || p.playbackState == Player.STATE_ENDED -> R.drawable.ic_reload
        else -> R.drawable.ic_play
    }
    if (tag != id) {
        tag = id
        setImageResource(id)
        contentDescription = context.uiText(when (id) {
            R.drawable.player_lock -> "Este contenido está protegido."
            R.drawable.ic_pause -> "Pausar"
            R.drawable.ic_reload -> "Volver a reproducir"
            else -> "Reproducir"
        })
    }
    isEnabled = !blocked
}

private val playerImageDispatcher = Dispatchers.IO.limitedParallelism(3)

internal fun MainActivity.playerCover(
    entry: PlayEntry, info: Clip? = null, size: Int = 240, radius: Int = 6, snapshot: FeedSnapshot? = null
): ImageView {
    val online = info ?: entry.clip
    if (snapshot != null) {
        snapshot.image?.takeIf { snapshot.item === entry.feedOwner }?.let { image ->
            return ImageView(this).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                background = shape(surface, radius)
                clipToOutline = true
                setImageBitmap(image)
            }
        }
    } else if (online != null && online.cover.isNotBlank()) return art(online, radius)
    val image = icon(if (entry.music) R.drawable.ic_music else R.drawable.ic_video, Color.WHITE).apply {
        background = shape(0xff414555.toInt(), radius)
        clipToOutline = true
        pad(size / 4, size / 4)
    }
    val uri = entry.local?.uri?.toUri()?.takeIf { it.scheme == "content" } ?: return image
    lifecycleScope.launch {
        val pixels = dp(size).coerceAtMost(900)
        val bitmap = withContext(playerImageDispatcher) {
            val thumbnail = runCatching {
                contentResolver.loadThumbnail(uri, Size(pixels, pixels), null)
            }.getOrNull()
            if (thumbnail != null || size < 80 || !entry.music) return@withContext thumbnail
            // Some document providers expose audio tags but no SAF thumbnail.
            runCatching {
                val reader = MediaMetadataRetriever()
                val data = try {
                    reader.setDataSource(this@playerCover, uri)
                    reader.embeddedPicture
                } finally {
                    reader.release()
                } ?: return@runCatching null
                if (data.size > 8 * 1024 * 1024) return@runCatching null
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
                bounds.inJustDecodeBounds = false
                bounds.inSampleSize = 1
                while (maxOf(bounds.outWidth, bounds.outHeight) / bounds.inSampleSize > pixels * 2)
                    bounds.inSampleSize *= 2
                BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
            }.getOrNull()
        }
        if (bitmap != null) {
            image.pad(0)
            image.clearColorFilter()
            image.scaleType = ImageView.ScaleType.CENTER_CROP
            image.setImageBitmap(bitmap)
        }
    }
    return image
}
