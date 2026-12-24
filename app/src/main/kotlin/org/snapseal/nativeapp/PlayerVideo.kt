package org.snapseal.nativeapp

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import androidx.annotation.OptIn
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView

/** The visible pane can be shorter than the display after insets or split
 * screen. Keep a scrollable part of the local controls below the preview. */
internal fun android.content.Context.videoPreviewHeight(width: Int, height: Int, local: Boolean, queue: Boolean): Int {
    val normal = minOf(width * 9 / 16, height * 54 / 100).coerceAtLeast(dp(150))
    if (!local) return normal.coerceAtMost(height)
    val spare = height - dp(48 + (if (queue) 54 else 0))
    return minOf(normal, (spare - dp(80)).coerceAtLeast(minOf(spare / 2, dp(72)))).coerceAtLeast(0)
}

@OptIn(UnstableApi::class)
internal class PlayerVideo(private val screen: PlayerScreen, restored: VideoPage? = null) : PlayerBody {
    private val activity = screen.activity
    private val svc = screen.svc
    private val player get() = svc.player
    private val online = screen.clip
    private val local = screen.local
    private val short = screen.selected.short
    private val live = screen.live
    private val pip get() = screen.pip
    private var dragging = false
    private var locked = restored?.locked == true
    private var visible = restored?.controls ?: !short
    private var disposed = false
    private val expanded get() = screen.expanded
    private val showChrome get() = visible && !locked && !pip && svc.remaining == 0

    val surface = PlayerView(activity).apply {
        useController = false
        setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
        setBackgroundColor(Color.BLACK)
        setShutterBackgroundColor(Color.BLACK)
        resizeMode = restored?.resizeMode ?: if (short) AspectRatioFrameLayout.RESIZE_MODE_ZOOM
            else AspectRatioFrameLayout.RESIZE_MODE_FIT
        this.player = svc.player
        val boundsChanged = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            screen.syncPictureInPicture()
        }
        addOnLayoutChangeListener(boundsChanged)
        videoSurfaceView?.addOnLayoutChangeListener(boundsChanged)
    }
    private val poster = online?.takeIf { it.cover.isNotBlank() && screen.selected.recordHistory }?.let {
        val snapshot = activity.playback.feedSnapshot(screen.selected)
        if (snapshot != null && snapshot.image == null) null
        else activity.playerCover(screen.selected, it, radius = 0, snapshot = snapshot)
    }
    private val firstFrame = object : Player.Listener {
        override fun onRenderedFirstFrame() { poster?.visibility = View.GONE }
    }
    private val chromeLayer = FrameLayout(activity)
    private val hide = Runnable {
        if (!dragging && !disposed && (player.isPlaying || locked) && chromeLayer.playerControlTimeout(3200) != null)
            reveal(false)
    }
    private val frame = screen.selected.localFrameUri()?.let { source ->
        val owner = screen.selected
        PlayerFramePreview(screen, source) {
            !disposed && !locked && !pip && !svc.audioOnly && !svc.live && owner === svc.current &&
                activity.isTop(screen.root) && activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
                !screen.protectedContent && screen.errorText() == null &&
                player.videoFormat?.let { it.drmInitData == null } == true
        }
    }
    private val mask = PlayerGestureMask(activity, frame)
    private val gestures = PlayerGestures(screen, { locked }, {
        if (short && !locked) svc.toggle() else reveal(!visible)
    }, mask) { zoom ->
        surface.resizeMode = if (zoom) AspectRatioFrameLayout.RESIZE_MODE_ZOOM
            else AspectRatioFrameLayout.RESIZE_MODE_FIT
        feedback(if (zoom) "Rellenar" else "Ajustar")
    }
    private val spinner = activity.spinner()
    private val controls = activity.transport(svc, compact = true)
    // Shorts and online detail pages share the player but have no local
    // transport panel. Avoid constructing or updating its hidden controls.
    private fun previewSeek(position: Long, duration: Long, delta: Long) {
        mask.seek(position, duration, delta, screen.chapterAt(position))
    }

    private val compactSeek by lazy(LazyThreadSafetyMode.NONE) {
        PlayerSeek(screen, true, ::previewSeek) { active ->
            dragging = active
            if (!active) mask.finishSeek()
            if (!disposed) reveal(true)
        }
    }
    private val seek by lazy(LazyThreadSafetyMode.NONE) {
        PlayerSeek(screen, preview = ::previewSeek) { active ->
            dragging = active
            if (active) dismissPrompt() else mask.finishSeek()
        }
    }
    private val outsideControls by lazy(LazyThreadSafetyMode.NONE) { activity.transport(svc) }
    private val progress = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
        max = 10000
        progressTintList = android.content.res.ColorStateList.valueOf(yellow)
        progressBackgroundTintList = android.content.res.ColorStateList.valueOf(0x44ffffff)
    }
    private val subtitle by lazy(LazyThreadSafetyMode.NONE) {
        activity.label("", 13, activity.soft).apply { gravity = Gravity.CENTER }
    }
    private val quality = activity.uiLabel("Auto", 16, Color.WHITE).apply {
        gravity = Gravity.CENTER
        setAutoSizeTextTypeUniformWithConfiguration(12, 16, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
    }
    private val qualityButton = with(activity) {
        row().apply {
            put(quality, wrap, full)
            put(icon(R.drawable.player_down, Color.WHITE).apply { pad(4, 4) }, 24, 24)
            action { screen.qualityOptions() }
        }
    }
    private val cc = if (!short) PlayerCaptionButton(screen) else null
    private val floating = activity.buttonIcon(R.drawable.player_pip, "Ventana flotante", Color.WHITE) {
        screen.pictureInPicture()
    }
    private val exit = activity.buttonIcon(R.drawable.player_shrink, "Salir de pantalla completa", Color.WHITE) {
        screen.setFullscreen(false)
    }
    private val enter = activity.buttonIcon(R.drawable.player_fullscreen, "Pantalla completa", Color.WHITE) {
        screen.setFullscreen(true)
    }
    private val lock = activity.buttonIcon(R.drawable.player_unlock, "Bloquear controles", Color.WHITE) {
        locked = !locked
        reveal(true)
        feedback(if (locked) "Controles bloqueados" else "Controles desbloqueados")
    }.apply { background = activity.shape(0x66000000, 24) }
    private val chapterHeading = activity.label("", 14, Color.WHITE, true).apply {
        action { if (svc.chapters.isNotEmpty()) screen.chapters() }
    }
    private val header = with(activity) {
        row().apply {
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0x99000000.toInt(), Color.TRANSPARENT))
            put(buttonIcon(if (short) R.drawable.ic_back else R.drawable.player_down,
                if (short) "Volver" else "Minimizar", Color.WHITE) { back() }, 48, 48)
            put(chapterHeading, 0, full, 1f)
            if (!short && online != null) {
                put(qualityButton, wrap, full)
                addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
                    if (right - left != oldRight - oldLeft) updateQuality(right - left)
                }
                if (!live) put(buttonIcon(R.drawable.player_speed, "Velocidad", Color.WHITE) {
                    screen.speedOptions()
                }, 44, 44)
                put(floating, 44, 44)
            }
            if (short && online != null) {
                val owner = screen.selected
                owner.listItem(online)?.let { post ->
                    if (owner.commentsAvailable(online)) {
                        put(buttonIcon(R.drawable.player_comments, "Comentarios", Color.WHITE) {
                            if (svc.current === owner) comments(online)
                        }, 44, 44)
                    }
                    put(buttonIcon(R.drawable.player_add, "Guardar en una lista", Color.WHITE) {
                        if (svc.current === owner) saveOnline(post)
                    }, 44, 44)
                    put(buttonIcon(R.drawable.ic_share, "Compartir", Color.WHITE) {
                        if (svc.current === owner) screen.share()
                    }, 44, 44)
                }
            }
            if (local != null && !live) put(buttonIcon(R.drawable.player_speed, "Velocidad", Color.WHITE) {
                screen.speedOptions()
            }, 44, 44)
            cc?.let { put(it.view, 44, 44) }
            put(buttonIcon(R.drawable.ic_more, "Más opciones", Color.WHITE) { screen.options() }, 48, 48)
        }
    }
    private val footer = if (short) null else with(activity) {
        row().apply {
            setBackgroundColor(0x66000000)
            when {
                live -> put(View(activity), 0, full, 1f)
                online != null -> compactSeek.attachTimeline(this)
                else -> {
                    put(compactSeek.current, wrap, full, left = 16)
                    put(compactSeek.bar, 0, full, 1f)
                    put(compactSeek.end, wrap, full, right = 8)
                }
            }
            val size = if (online != null) 32 else 44
            val inset = (size - 24) / 2
            put(buttonIcon(R.drawable.player_aspect, "Ajustar imagen", Color.WHITE) { aspect() }
                .apply { pad(inset, inset) }, size, size)
            put(enter.apply { pad(inset, inset) }, size, size)
            put(exit.apply { pad(inset, inset) }, size, size)
        }
    }
    private val shortFooter = if (short && online != null)
        activity.shortFooter(online, { screen.description() }, screen::download) else null
    private var failure: PlayerFailure? = null
    private val error = FrameLayout(activity).apply { isVisible = false }
    private var bufferedSince = 0L
    private var lowerQuality: VideoVariant? = null
    private val slow = activity.label("", 13, Color.WHITE, true, 2).apply {
        background = activity.shape(0xdb222222.toInt(), 10)
        pad(14, 8)
        gravity = Gravity.CENTER
        visibility = View.GONE
        translationY = activity.dp(44).toFloat()
        action { lowerQuality?.let { svc.changeSource(quality = it) } }
    }
    private val dataPrompt = activity.videoDataConsent(
        cancel = { svc.cancelCountdown(); reveal(true) }, proceed = { svc.advance(1) }
    )
    private val nextTitle = activity.label("", 14, Color.WHITE, true, 2)
    private val nextPreview = FrameLayout(activity)
    private var previewKey: String? = null
    private val timer = activity.label("", 13, Color.WHITE)
    private val countdown = with(activity) {
        column().apply {
            gravity = Gravity.CENTER
            isClickable = true
            setBackgroundColor(0xe4000000.toInt())
            addOnLayoutChangeListener { view, l, _, r, _, oldL, _, oldR, _ ->
                if (r - l != oldR - oldL) {
                    val side = maxOf(dp(14), (r - l - dp(420)) / 2)
                    view.setPadding(side, 0, side, 0)
                }
            }
            put(row().apply {
                put(timer, 0, full, 1f)
                put(buttonIcon(R.drawable.ic_close, "Cancelar reproducción automática", Color.WHITE) {
                    svc.cancelCountdown()
                    reveal(true)
                }, 40, 40)
            }, full, 40)
            put(row().apply {
                put(nextPreview, 84, 48, right = 12)
                put(nextTitle, 0, full, 1f)
                action { svc.advance(1) }
            }, full, 48)
            put(row().apply {
                put(uiLabel("Repetir", 14, Color.WHITE, true).apply {
                    gravity = Gravity.CENTER
                    background = shape(0x33ffffff, 20)
                    action { svc.toggle() }
                }, 0, 38, 1f)
                put(uiLabel("Ver ahora", 14, blackInk, true).apply {
                    gravity = Gravity.CENTER
                    background = shape(yellow, 20)
                    action { svc.advance(1) }
                }, 0, 38, 1f, left = 12)
            }, full, 38, top = 12, bottom = 8)
        }
    }

    private val box = FrameLayout(activity).apply {
        background = activity.shape(Color.BLACK, 0)
        place(surface)
        poster?.let { place(it) }
        this@PlayerVideo.player.addListener(firstFrame)
        place(gestures)
        place(chromeLayer)
        chromeLayer.place(controls, wrap, if (online != null) 60 else 40)
        if (local != null) chromeLayer.place(floating, 48, 48, Gravity.END or Gravity.CENTER_VERTICAL, 6)
        chromeLayer.place(header, full, 48, Gravity.TOP)
        footer?.let { chromeLayer.place(it, full, if (online != null) 32 else 60, Gravity.BOTTOM) }
        if (live) chromeLayer.place(activity.liveBadge(), wrap, 24, Gravity.START or Gravity.BOTTOM, 12, if (short) 78 else 10)
        shortFooter?.let { chromeLayer.place(it, full, 72, Gravity.BOTTOM) }
        place(progress, full, if (short) 1 else 3, Gravity.BOTTOM)
        place(lock, 42, 42, Gravity.CENTER_VERTICAL or Gravity.START, 14)
        place(spinner, 36, 36)
        place(error)
        place(slow, wrap, wrap, Gravity.CENTER, 16)
        place(mask.view)
        place(countdown)
        place(dataPrompt)
    }
    private var resumePrompt: View? = null
    private val clearPrompt = Runnable { dismissPrompt() }

    private fun dismissPrompt() {
        val prompt = resumePrompt ?: return
        box.removeCallbacks(clearPrompt)
        box.removeView(prompt)
        resumePrompt = null
    }

    private fun resumeNotice() = with(activity) {
        if (short || live || pip || dragging || locked || svc.dataWarning || svc.remaining > 0 ||
            screen.errorText() != null) {
            dismissPrompt()
            return@with
        }
        if (resumePrompt != null || !isTop(screen.root) || !player.isPlaying) return@with
        val point = svc.videoPositions.takeOffer()
        if (point <= 0L) return@with
        val entry = screen.selected
        val notice = row().apply {
            background = shape(0xe51b1b1b.toInt(), 20)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            put(label(uiFormat("Reanudado desde {0}", point.playerTime()), 12, Color.WHITE, lines = 2),
                0, full, 1f, left = 12)
            put(uiLabel("Desde el principio", 12, yellow, true, 2).apply {
                gravity = Gravity.CENTER
                action {
                    dismissPrompt()
                    if (svc.current === entry && !svc.live && player.isCurrentMediaItemSeekable)
                        player.seekTo(0L)
                }
            }, 110, full)
            put(buttonIcon(R.drawable.ic_close, "Cerrar", Color.WHITE) { dismissPrompt() }, 36, 40, right = 4)
        }
        resumePrompt = notice
        val width = (resources.configuration.screenWidthDp - if (local == null || expanded) 24 else 56)
            .coerceIn(170, 440)
        box.place(notice, width, 42, Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM, 0, 5)
        notice.playerControlTimeout(5500)?.let { box.postDelayed(clearPrompt, it) }
    }

    private fun updateQuality(width: Int) {
        if (short || online == null) return
        val spare = width - activity.dp(96 + (if (live) 44 else 88) + (if (cc?.view?.isVisible == true) 44 else 0))
        qualityButton.isVisible = svc.resolutions.available && !screen.protectedContent && spare >= activity.dp(80)
        if (qualityButton.isVisible) {
            quality.maxWidth = spare - activity.dp(24)
            quality.text = svc.resolutions.display(activity, short = true)
            qualityButton.contentDescription = activity.uiText("Calidad") + " " + quality.text
        }
    }

    private fun updateChapterHeading() {
        if (short || !header.isVisible) return
        val title = if (!live && svc.chapters.isNotEmpty()) screen.chapterAt(player.currentPosition) else ""
        val value = title.ifBlank { if (screen.fullscreen) screen.selected.title else "" }
        if (chapterHeading.text != value) chapterHeading.text = value
        chapterHeading.isClickable = title.isNotEmpty()
        chapterHeading.isFocusable = title.isNotEmpty()
    }

    private val localHeader = if (local == null || short) null else with(activity) {
        row().apply {
            put(buttonIcon(R.drawable.player_down, "Minimizar") { back() }, 48, 48)
            put(uiLabel("Reproduciendo", 15, ink, true), 0, full, 1f)
            put(buttonIcon(R.drawable.player_pip, "Ventana flotante") { screen.pictureInPicture() }, 44, 44)
            put(buttonIcon(R.drawable.ic_more, "Más opciones") { screen.options() }, 48, 48)
        }
    }
    private fun localPanel() = with(activity) {
        column().apply {
            put(label(local?.title.orEmpty(), 16, ink).apply {
                gravity = Gravity.CENTER
                minimumHeight = dp(24)
                marquee()
            }, left = 32, top = 32, right = 32)
            put(subtitle, top = 4)
            if (!live) put(seek.panel(), top = 20)
            put(row().apply {
                if (live) gap(44) else
                    put(buttonIcon(R.drawable.player_speed, "Velocidad") { screen.speedOptions() }, 44, 44)
                put(outsideControls, 0, 66, 1f)
                put(buttonIcon(R.drawable.player_fullscreen, "Pantalla completa") {
                    screen.setFullscreen(true)
                }, 44, 44)
            }, full, 66, left = 8, top = 24, right = 8)
            put(row().apply {
                put(buttonIcon(R.drawable.player_captions, "Subtítulos") { screen.captionOptions() }, 0, 48, 1f)
                put(buttonIcon(R.drawable.player_queue, "Cola de reproducción") { playback.openQueue() }, 0, 48, 1f)
                put(buttonIcon(R.drawable.player_aspect, "Ajustar imagen") { aspect() }, 0, 48, 1f)
            }, full, 52, left = 52, top = 18, right = 52, bottom = 8)
        }
    }
    private val details = if (online != null && !short) PlayerDetails(screen, restored?.details) else null
    private val lower = if (localHeader != null) activity.scroll(localPanel()) else details?.view
    private val queueGrip = if (localHeader == null) null else
        AudioQueueGrip(activity, screen::listenInBackground) {
            if (svc.current === screen.selected && activity.isTop(screen.root) && !expanded)
                activity.playback.openQueue()
        }
    private val page = object : LinearLayout(activity) {
        init {
            orientation = VERTICAL
            localHeader?.let { put(it, full, 48) }
            put(box)
            lower?.let { put(it, full, 0, 1f) }
            queueGrip?.let { put(it, full, 54) }
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            if (!expanded && MeasureSpec.getMode(heightMeasureSpec) != MeasureSpec.UNSPECIFIED) {
                val params = box.layoutParams as LinearLayout.LayoutParams
                val width = MeasureSpec.getSize(widthMeasureSpec) - params.leftMargin - params.rightMargin
                val height = MeasureSpec.getSize(heightMeasureSpec)
                params.height = context.videoPreviewHeight(width, height, localHeader != null, queueGrip?.isVisible == true)
            }
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }

    private val pager = if (short) PlayerShortPager(screen, page) {
        !locked && !pip && gestures.canPage
    } else null
    override val view = pager ?: page

    fun presentation() = VideoPage(surface.resizeMode, locked, visible, details?.presentation())

    fun cancelGesture() {
        gestures.cancelHold()
        if (!short && !live) compactSeek.cancelDrag()
        if (localHeader != null && !live) seek.cancelDrag()
        mask.clear()
    }

    override fun suspendWork() {
        dismissPrompt()
        cancelGesture()
        box.removeCallbacks(hide)
        pager?.suspendWork()
        details?.suspendWork()
    }

    override fun resize() {
        if (!screen.fullscreen && locked) {
            locked = false
            visible = true
        }
        controls.reserveEdges = local != null || screen.fullscreen
        val side = if (!expanded && local != null) 16 else 0
        val params = box.layoutParams as LinearLayout.LayoutParams
        params.height = if (expanded) full else wrap
        params.setMargins(activity.dp(side), 0, activity.dp(side), 0)
        box.layoutParams = params
        box.background = activity.shape(Color.BLACK, if (side > 0) 8 else 0)
        box.clipToOutline = side > 0
        localHeader?.isVisible = !expanded
        lower?.isVisible = !expanded
        if (expanded) details?.suspendWork()
        view.setBackgroundColor(if (expanded) Color.BLACK else activity.page)
        if (pip) {
            suspendWork()
            visible = false
            locked = false
            mask.clear()
        }
        if (screen.fullscreen && !pip) visible = true
        update()
    }
    private fun reveal(show: Boolean) {
        dismissPrompt()
        visible = show
        update()
    }

    private fun feedback(text: String) = mask.message(activity.uiText(text))

    private fun aspect() {
        val modes = listOf(
            AspectRatioFrameLayout.RESIZE_MODE_FIT, AspectRatioFrameLayout.RESIZE_MODE_ZOOM,
            AspectRatioFrameLayout.RESIZE_MODE_FILL, AspectRatioFrameLayout.RESIZE_MODE_FIXED_WIDTH,
            AspectRatioFrameLayout.RESIZE_MODE_FIXED_HEIGHT
        )
        val names = listOf("Ajustar", "Rellenar", "Estirar", "Ajustar al ancho", "Ajustar al alto")
        activity.choices("Tamaño del vídeo", names, modes.indexOf(surface.resizeMode)) { index ->
            surface.resizeMode = modes[index]
            feedback(names[index])
        }
    }

    override fun update() {
        val problem = screen.errorText()
        if (problem != null || locked || pip || svc.remaining > 0) mask.finishSeek()
        val busy = svc.loading || player.playbackState == Player.STATE_BUFFERING
        val timeout = svc.remaining > 0 && !pip && !svc.dataWarning
        if (!player.playWhenReady || player.playbackState == Player.STATE_ENDED) visible = !short
        if (problem != null) {
            visible = true
            locked = false
        }
        val chrome = showChrome && (!short || !player.isPlaying)
        val fullControls = (expanded || online != null) && chrome
        val backdrop = fullControls && !busy && !short
        chromeLayer.setBackgroundColor(if (backdrop) 0x33000000 else Color.TRANSPARENT)
        gestures.isVisible = !pip && !timeout && !svc.dataWarning && problem == null
        chromeLayer.isVisible = gestures.isVisible
        header.visibility = if ((short || fullControls) && !locked) View.VISIBLE else View.GONE
        updateChapterHeading()
        footer?.isVisible = fullControls
        shortFooter?.isVisible = !locked
        enter.visibility = if (!expanded) View.VISIBLE else View.GONE
        exit.visibility = if (expanded) View.VISIBLE else View.GONE
        floating.visibility = if (fullControls && !short) View.VISIBLE else View.GONE
        cc?.update()
        updateQuality(header.width.takeIf { it > 0 } ?: box.width)
        lock.isVisible = screen.fullscreen && visible && gestures.isVisible
        lock.setImageResource(if (locked) R.drawable.player_lock else R.drawable.player_unlock)
        lock.contentDescription = activity.uiText(if (locked) "Desbloquear controles" else "Bloquear controles")
        spinner.visibility = if (busy && problem == null) View.VISIBLE else View.GONE
        controls.visibility = if ((fullControls || (short && !player.playWhenReady)) && !busy && problem == null)
            View.VISIBLE else View.GONE
        controls.updateTransport(svc)
        progress.visibility = if (!live && !pip && !timeout && (short || (!fullControls && online != null)))
            View.VISIBLE else View.GONE
        countdown.visibility = if (timeout) View.VISIBLE else View.GONE
        if (timeout) {
            timer.text = activity.getString(R.string.player_countdown, svc.remaining)
            val next = svc.upcoming()
            nextTitle.text = next?.title
            if (next != null && next.key != previewKey) {
                previewKey = next.key
                nextPreview.removeAllViews()
                nextPreview.place(activity.playerCover(next, size = 84))
            }
        }
        error.isVisible = problem != null && !pip
        if (problem != null && !pip) {
            val overlay = failure ?: PlayerFailure(screen).also {
                failure = it
                error.place(it.view)
            }
            overlay.update(problem)
            mask.clear()
        }
        dataPrompt.visibility = if (svc.dataWarning && !pip) View.VISIBLE else View.GONE
        queueGrip?.bind(svc.index, svc.queue.size, !expanded && !screen.protectedContent)
        if (!expanded && localHeader != null) {
            outsideControls.updateTransport(svc)
            val video = player.videoSize
            subtitle.text = if (video.width > 0) "${video.width} × ${video.height}" else local?.format?.label
        }
        if (!expanded) details?.update()
        resumeNotice()
        box.removeCallbacks(hide)
        if (visible && !dragging && (player.isPlaying || locked))
            chromeLayer.playerControlTimeout(3200)?.let { box.postDelayed(hide, it) }
    }

    private fun checkBuffering() {
        if (pip || local != null || svc.loading || screen.errorText() != null ||
            player.playbackState != Player.STATE_BUFFERING ||
            svc.media?.variants.isNullOrEmpty()) {
            slow.visibility = View.GONE
            bufferedSince = 0L
            lowerQuality = null
            return
        }
        val now = SystemClock.elapsedRealtime()
        if (bufferedSince == 0L) bufferedSince = now
        if (now - bufferedSince < 8000 || lowerQuality != null) return
        val height = svc.quality?.label?.removeSuffix("p")?.toIntOrNull()
            ?: player.videoSize.height.takeIf { it > 0 } ?: 1080
        val current = svc.quality?.streams ?: svc.media?.streams
        val option = svc.media?.variants?.firstOrNull {
            val h = it.label.removeSuffix("p").toIntOrNull() ?: return@firstOrNull false
            h in 1..minOf(height - 1, 480) && current != it.streams
        } ?: return
        lowerQuality = option
        slow.text = activity.getString(R.string.player_buffer_quality, option.label)
        slow.visibility = View.VISIBLE
    }

    override fun tick() {
        pager?.tick()
        checkBuffering()
        if (pip) return
        if (!expanded) details?.tick()
        if (!live && footer?.isVisible == true) {
            compactSeek.tick()
            updateChapterHeading()
        }
        if (!live && localHeader != null && !expanded) seek.tick()
        if (progress.isVisible && player.duration > 0)
            progress.progress = (player.currentPosition * progress.max / player.duration).toInt()
    }

    override fun back(): Boolean {
        if (!locked) return false
        locked = false
        reveal(true)
        return true
    }

    override fun dispose() {
        disposed = true
        suspendWork()
        mask.clear()
        player.removeListener(firstFrame)
        surface.player = null
    }
}
