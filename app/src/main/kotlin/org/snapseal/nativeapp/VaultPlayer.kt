package org.snapseal.nativeapp

import android.content.pm.ActivityInfo
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** The list exists only during this unlocked session. Do not pass names, keys
 * or entry IDs to a MediaSession, preferences, public queue or artwork cache.
 */
internal class VaultPlayer(
    private val owner: MainActivity, initial: VaultEntry, scope: List<VaultEntry>,
    private val leave: () -> Unit, private val minimize: () -> Unit, expand: () -> Unit
) {
    private val video = !initial.task.format.audio
    private val items = scope.filter {
        val item = it.task
        item.privateDownload && !item.image && item.format.audio == initial.task.format.audio
    }
    private var index = items.indexOf(initial).also { require(it >= 0) }
    private val active get() = items[index]
    private var closed = false
    var minimized = false
        private set
    private var expanded = false
    private var audioOnly = false
    private var hideWhenPlaying = false
    private var coverJob: Job? = null
    private var queue: VaultRows? = null
    private val bars = WindowCompat.getInsetsController(owner.window, owner.window.decorView)
    private val behavior = bars.systemBarsBehavior
    private val orientation = owner.requestedOrientation
    private val mask = PlayerGestureMask(owner)
    private val media = LibraryStreamPlayer(owner, video, secure = true, changed = ::update, completed = ::advance,
        rateRejected = { mask.message(owner.uiText("Esta velocidad no está disponible para este vídeo.")) })
    private val controls = VaultTransport(owner, media, video, false, ::step, ::toggleFull, ::showSpeed, ::showTools)
    private val overlay = if (!video) null else
        VaultTransport(owner, media, true, true, ::step, ::toggleFull, ::showSpeed, ::showTools)
    private val speed = VaultSpeed(owner, select = {
        closeSpeed()
        if (!closed) media.chooseRate(it)
    }, dismiss = ::closeSpeed)
    private val input = VaultGestures(owner, media, mask, { expanded }, { video && !audioOnly }) {
        if (!expanded) media.toggle() else if (fullControls.isVisible && media.playing) {
            fullControls.isVisible = false
        } else showTools()
    }
    private val track = owner.label("", 16, Color.WHITE, true, 2).apply { gravity = Gravity.CENTER }
    private val fullTitle = owner.label("", 16, Color.WHITE, true)
    private val tray = VaultTray(owner, video, ::showQueue, ::closeQueue)
    private val canvas = FrameLayout(owner)
    private val image = ImageView(owner).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
    private val artwork = FrameLayout(owner).apply {
        background = owner.shape(0xff303030.toInt(), 12)
        clipToOutline = true
        place(owner.icon(R.drawable.ic_music, yellow), 84, 84)
        place(image)
    }
    private val loading = owner.spinner()
    private val failure = owner.column().apply {
        gravity = Gravity.CENTER
        put(owner.uiLabel("No se pudo abrir el archivo.", 14, Color.WHITE, lines = 2).apply {
            gravity = Gravity.CENTER
        })
        put(owner.pill("Reintentar") { play(index) }, wrap, 42, top = 12)
    }
    private val fullControls = FrameLayout(owner)
    private val audio = owner.buttonIcon(R.drawable.ic_music, "Reproducir como audio", Color.WHITE) {
        setAudioOnly(!audioOnly)
    }
    val mini = if (video) null else VaultMini(owner, expand = {
        if (!closed && minimized) {
            minimized = false
            expand()
        }
    }, toggle = media::toggle, advance = ::advance, close = leave)
    private val header = with(owner) {
        row().apply {
            put(buttonIcon(if (video) R.drawable.ic_back else R.drawable.player_down,
                if (video) "Atrás" else "Minimizar", Color.WHITE, ::back), 48, 48)
            put(uiLabel("Bóveda", 17, Color.WHITE, true), 0, full, 1f, left = 6)
            if (video) {
                put(audio, 48, 48)
                put(buttonIcon(R.drawable.player_aspect, "Tamaño del vídeo", Color.WHITE, ::aspect), 48, 48, right = 4)
            } else put(buttonIcon(R.drawable.ic_close, "Cerrar reproductor", Color.WHITE, leave), 48, 48, right = 4)
        }
    }
    private val footer = with(owner) {
        column().apply {
            put(track, full, wrap, left = 28, right = 28, top = 16, bottom = 8)
            put(controls.view, full, wrap)
            put(tray.trigger, full, 60)
        }
    }
    private val body = owner.column()
    val view = FrameLayout(owner)
    private val hide = Runnable {
        if (expanded && media.playing && overlay?.dragging != true) fullControls.isVisible = false
    }

    init {
        view.setBackgroundColor(0xff171717.toInt())
        view.place(body)
        view.place(tray.view)
        view.place(speed.view)
        body.put(header, full, 48)
        body.put(canvas, full, 0, 1f, left = 16, right = 16)
        body.put(footer)
        canvas.place(media.panel)
        canvas.place(artwork, 240, 240)
        canvas.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            val size = minOf(canvas.width, canvas.height, owner.dp(240))
            if (size > 0 && artwork.layoutParams.width != size)
                artwork.layoutParams = FrameLayout.LayoutParams(size, size, Gravity.CENTER)
        }
        input.contentDescription = owner.uiText("Reproducir o pausar")
        canvas.place(input)
        canvas.place(loading, 38, 38)
        canvas.place(failure)
        if (overlay != null) {
            fullControls.place(overlay.view)
            with(owner) {
                fullControls.place(row().apply {
                    put(buttonIcon(R.drawable.ic_back, "Atrás", Color.WHITE, ::back), 48, 48)
                    put(fullTitle, 0, full, 1f, left = 6)
                    put(this@VaultPlayer.overlay.speed, 52, 48)
                    put(buttonIcon(R.drawable.ic_music, "Reproducir como audio", Color.WHITE) {
                        setAudioOnly(true)
                    }, 48, 48)
                    put(buttonIcon(R.drawable.player_aspect, "Tamaño del vídeo", Color.WHITE, ::aspect), 48, 48, right = 8)
                }, full, 48, Gravity.TOP)
            }
            canvas.place(fullControls)
            fullControls.isVisible = false
        }
        canvas.place(mask.view)
    }

    fun start() {
        // Pause an existing public player without changing its playlist.
        PlaybackService.instance?.player?.takeIf { it.playWhenReady }?.pause()
        play(index)
    }

    private fun play(target: Int) {
        if (closed || target !in items.indices) return
        index = target
        val entry = active
        input.reset()
        coverJob?.cancel()
        image.setImageDrawable(null)
        mini?.image?.setImageDrawable(null)
        mini?.title?.text = entry.task.title
        if (!video) coverJob = owner.lifecycleScope.launch {
            try {
                val cover = entry.thumbnail(owner.dp(240))
                if (!closed && entry === active) {
                    image.setImageBitmap(cover.image)
                    mini?.image?.setImageBitmap(cover.image)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // The fallback remains available for audio without an embedded cover.
            }
        }
        track.text = entry.task.title
        fullTitle.text = entry.task.title
        tray.position(index, items.size)
        queue?.notifyDataSetChanged()
        media.open(entry::seekable)
        showTools()
    }

    private fun advance() {
        if (index < items.lastIndex) play(index + 1)
    }

    private fun step(delta: Int) {
        if (delta < 0 && index == 0) {
            media.seek(0)
            showTools()
        } else play(index + delta)
    }

    private fun update() {
        if (closed) return
        if (!media.playing) input.finishHold()
        val before = index > 0 || media.ready && media.position > 0
        val after = index < items.lastIndex
        mini?.update(media.ready, media.playing, after)
        queue?.syncPlayback(media.playing)
        controls.update(before, after)
        overlay?.update(before, after)
        loading.isVisible = !media.ready && !media.failed
        failure.isVisible = media.failed
        artwork.isVisible = (!video || audioOnly) && !media.failed
        media.panel.isVisible = !audioOnly && !media.failed
        if (media.failed && speed.view.isVisible) closeSpeed()
        if (media.failed && expanded) toggleFull()
        if (hideWhenPlaying != media.playing) {
            hideWhenPlaying = media.playing
            showTools()
        }
    }

    private fun setAudioOnly(value: Boolean) {
        if (expanded) toggleFull()
        input.reset()
        audioOnly = value
        audio.setImageResource(if (value) R.drawable.ic_video else R.drawable.ic_music)
        audio.contentDescription = owner.uiText(if (value) "Volver al vídeo" else "Reproducir como audio")
        update()
    }

    private fun aspect() {
        if (!video) return
        if (audioOnly) setAudioOnly(false)
        media.aspect = media.aspect.next()
        showTools()
        mask.message(owner.uiText(media.aspect.label))
    }

    private fun showSpeed() {
        if (closed || !video || !media.ready || speed.view.isVisible || tray.view.isVisible) return
        view.removeCallbacks(hide)
        input.reset()
        body.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        speed.show(media.rate)
    }

    private fun closeSpeed() {
        speed.clear()
        body.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        if (!closed) showTools()
    }

    private fun showTools() {
        view.removeCallbacks(hide)
        fullControls.isVisible = expanded
        if (!expanded || !media.playing || overlay?.dragging == true || speed.view.isVisible) return
        if (owner.getSystemService(AccessibilityManager::class.java)?.isTouchExplorationEnabled != true)
            view.postDelayed(hide, 3_000)
    }

    private fun toggleFull() {
        if (!video || closed) return
        if (audioOnly) setAudioOnly(false)
        expanded = !expanded
        header.isVisible = !expanded
        footer.isVisible = !expanded
        input.contentDescription = owner.uiText(if (expanded) "Mostrar u ocultar controles" else "Reproducir o pausar")
        val margin = if (expanded) 0 else owner.dp(16)
        canvas.layoutParams = (canvas.layoutParams as LinearLayout.LayoutParams).apply {
            setMargins(margin, 0, margin, 0)
        }
        view.setBackgroundColor(if (expanded) Color.BLACK else 0xff171717.toInt())
        input.reset()
        if (expanded) {
            bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            bars.hide(WindowInsetsCompat.Type.systemBars())
            if (media.videoWidth > media.videoHeight)
                owner.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_USER_LANDSCAPE
        } else restoreWindow()
        showTools()
    }

    private fun restoreWindow() {
        bars.systemBarsBehavior = behavior
        bars.show(WindowInsetsCompat.Type.systemBars())
        input.restoreBrightness()
        if (!owner.isChangingConfigurations && owner.requestedOrientation != orientation)
            owner.requestedOrientation = orientation
    }

    private fun showQueue() {
        if (closed || expanded || tray.view.isVisible || speed.view.isVisible) return
        input.reset()
        val adapter = VaultRows(owner, RowPosition(), emptySet(), toggle = {}, open = { entry ->
            val chosen = items.indexOf(entry)
            closeQueue()
            if (chosen == index && media.ready) media.toggle() else play(chosen)
        }, current = { active })
        queue = adapter
        tray.show(adapter.view, locate = { adapter.view.setSelectionFromTop(index, 0) }) {
            closeQueue()
            if (!video) play(0) else {
                setAudioOnly(true)
                if (media.ready && !media.playing) media.toggle()
            }
        }
        adapter.update(items)
        adapter.syncPlayback(media.playing)
        adapter.view.setSelectionFromTop(index, 0)
        body.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }

    private fun closeQueue() {
        queue = null
        tray.clear()
        body.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
    }

    fun back() {
        when {
            speed.view.isVisible -> closeSpeed()
            tray.view.isVisible -> closeQueue()
            expanded -> toggleFull()
            !closed && mini != null && !media.failed -> {
                input.reset()
                minimized = true
                minimize()
            }
            !closed -> leave()
        }
    }

    fun dispose() {
        if (closed) return
        closed = true
        view.removeCallbacks(hide)
        input.reset()
        if (expanded) restoreWindow()
        media.dispose()
        speed.clear()
        coverJob?.cancel()
        closeQueue()
        mini?.clear()
        image.setImageDrawable(null)
        fullTitle.text = ""
        track.text = ""
    }
}
