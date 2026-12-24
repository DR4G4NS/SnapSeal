package org.snapseal.nativeapp

import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.annotation.OptIn
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import java.lang.ref.WeakReference

/** Never retain the row or force a second request just to draw the minimized bar. */
internal class FeedSnapshot(entry: PlayEntry, bitmap: Bitmap?) {
    private val owner = WeakReference(entry)
    private val thumbnail = WeakReference(bitmap)
    val item get() = owner.get()
    val image get() = thumbnail.get()?.takeUnless { it.isRecycled }
}

/** A recycled cover owns just an image button. The generation invalidates
 * pending controller callbacks even if the same URL comes back in the row. */
@android.annotation.SuppressLint("ViewConstructor") // Programmatic only. Initial state comes from the owning controller.
internal class FeedPlayerSlot(
    private val activity: MainActivity, val longPress: () -> Unit
) : FrameLayout(activity) {
    private var item: Clip? = null
    private var occupied = false
    private var image: (() -> Bitmap?)? = null
    private val visible = Rect()
    private val hint = activity.icon(R.drawable.ic_play, Color.WHITE).apply {
        pad(11, 11)
        background = activity.shape(0x73000000, 26)
    }
    private val play = FrameLayout(activity).apply {
        place(hint, 50, 50)
        action { item?.let { activity.playback.playInline(this@FeedPlayerSlot, it) } }
        setOnLongClickListener { longPress(); true }
    }
    var displaced: (() -> Unit)? = null
    var generation = 0L
        private set

    fun snapshot(clip: Clip) = image?.takeIf { item?.identity == clip.identity }?.invoke()

    fun setup(thumbnail: View, currentImage: (() -> Bitmap?)? = null) {
        image = currentImage
        place(thumbnail)
        // The whole cover is the play target. Avoid masking artwork with a
        // persistent icon. Keep a clear affordance for cards without artwork.
        place(play)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(width * 9 / 16, MeasureSpec.EXACTLY))
    }

    fun bind(clip: Clip, enabled: Boolean) {
        val next = clip.takeIf {
            enabled && !it.playlist && it.url.startsWith("https://", true) && "/shorts/" !in it.url
        }
        if (next == null || item?.url != next.url || item?.itemIndex != next.itemIndex) invalidateOwner()
        item = next
        hint.isVisible = clip.cover.isBlank()
        play.isVisible = next != null && !occupied
        play.contentDescription = if (next != null) activity.uiFormat("Reproducir {0}", next.title) else null
    }

    fun occupied(playing: Boolean) {
        occupied = playing
        play.isVisible = item != null && !playing
    }

    fun targets(clip: Clip) = item?.identity == clip.identity

    fun accepts(clip: Clip, token: Long): Boolean =
        token == generation && targets(clip) && activity.canFinishAction(this) &&
            !isTemporarilyDetached && (!isLaidOut || getLocalVisibleRect(visible)) &&
            !activity.isInPictureInPictureMode && activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
            (activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) == 0

    private fun invalidateOwner() {
        generation++
        displaced?.invoke()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        // Binding to the service may still be pending, with no surface to dispose yet.
        if (!isVisible && item != null) invalidateOwner()
    }

    override fun onDetachedFromWindow() {
        invalidateOwner()
        super.onDetachedFromWindow()
    }
}

/** A transient surface for the service's existing player. The entire object
 * is owned by Playback, never by the adapter or a detached list neighbour. */
@OptIn(UnstableApi::class)
internal class PlayerInline(
    private val activity: MainActivity, val slot: FeedPlayerSlot, val layer: View?,
    private val service: PlaybackService, val entry: PlayEntry,
    private val expand: (fullscreen: Boolean, automatic: Boolean) -> Unit,
    private val minimize: () -> Unit
) {
    private val player get() = service.player
    private val token = slot.generation
    private val visible = Rect()
    private var disposed = false
    private var dragging = false
    private var suspended = false
    private var orientation = activity.resources.configuration.orientation
    private val panel = FrameLayout(activity).apply {
        background = activity.shape(Color.BLACK, 6)
        clipToOutline = true
    }
    private val surface = LayoutInflater.from(activity).inflate(R.layout.player_inline, panel, false) as PlayerView
    private val buttons = PlayerTransportRow(activity, compact = true, local = false).apply {
        gravity = Gravity.CENTER
    }
    private val titleBar = activity.row()
    private val chrome = object : FrameLayout(activity) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val height = MeasureSpec.getSize(heightMeasureSpec)
            val header = (height - context.dp(80)).coerceIn(context.dp(36), context.dp(48))
            titleBar.layoutParams.height = header
            val lines = if (heading.lineHeight * 2 <= header) 2 else 1
            if (heading.maxLines != lines) heading.maxLines = lines
            val middle = buttons.layoutParams as FrameLayout.LayoutParams
            middle.height = (height - header - context.dp(32)).coerceIn(context.dp(36), context.dp(60))
            middle.topMargin = (header - (height - middle.height) / 2).coerceAtLeast(0)
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }
    private val play = activity.buttonIcon(R.drawable.ic_play, "Reproducir", Color.WHITE) {
        if (interactive()) service.toggle()
    }.apply { background = activity.shape(0x66000000, 30) }
    private val heading = activity.label("", 16, Color.WHITE, lines = 2).apply {
        gravity = Gravity.START or Gravity.CENTER_VERTICAL
        includeFontPadding = false
    }
    private val previous = activity.buttonIcon(R.drawable.player_previous, "Anterior", Color.WHITE) {
        if (interactive() && service.canSkip(-1)) service.advance(-1)
    }
    private val next = activity.buttonIcon(R.drawable.player_next, "Siguiente", Color.WHITE) {
        if (interactive() && service.canSkip(1)) service.advance(1)
    }
    private val busy = activity.spinner()
    private var activePart: PlayEntry? = null
    private var dataPrompt: View? = null
    private val timer = activity.label("", 13, Color.WHITE, true)
    private val countdown = with(activity) {
        row().apply {
            setBackgroundColor(0x9a000000.toInt())
            put(timer, 0, full, 1f, left = 12)
            put(uiLabel("Ver ahora", 13, yellow, true).apply {
                gravity = Gravity.CENTER
                pad(8)
                action { if (interactive() && service.remaining > 0) service.advance(1) }
            }, wrap, full)
            put(buttonIcon(R.drawable.ic_close, "Cancelar reproducción automática", Color.WHITE) {
                if (interactive()) service.cancelCountdown()
            }, 44, 44)
        }
    }
    private val status = activity.label("", 12, Color.WHITE, lines = 2).apply { gravity = Gravity.CENTER }
    private val live = activity.liveBadge()
    private val seek = PlayerSeek(activity, service, entry) { active ->
        dragging = active
        if (attached) reveal(true)
    }
    private val hide = Runnable {
        if (attached && !dragging && player.isPlaying && chrome.playerControlTimeout(2800) != null) reveal(false)
    }
    private val tick = object : Runnable {
        override fun run() {
            if (suspended || !attached || !chrome.isVisible || service.live || !owns(service)) return
            seek.tick()
            if (player.isPlaying) panel.postDelayed(this, 500L)
        }
    }
    private val scroll = ViewTreeObserver.OnScrollChangedListener {
        if (attached && (slot.isTemporarilyDetached || slot.isLaidOut && !slot.getLocalVisibleRect(visible)))
            minimize()
    }
    val attached get() = !disposed && panel.parent === slot

    init {
        slot.displaced = minimize
        panel.place(surface)
        panel.place(chrome)
        panel.contentDescription = activity.uiText("Mostrar u ocultar controles")
        panel.action { if (interactive()) reveal(!chrome.isVisible) }
        panel.setOnLongClickListener {
            if (interactive()) slot.longPress()
            true
        }
        with(activity) {
            chrome.setBackgroundColor(0x33000000)
            chrome.place(buttons.apply {
                put(previous, 60, 60)
                put(play, 60, 60)
                put(next, 60, 60)
            }, wrap, 60)
            chrome.place(titleBar.apply {
                background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf(0x99000000.toInt(), Color.TRANSPARENT))
                put(buttonIcon(R.drawable.player_down, "Minimizar", Color.WHITE) {
                    if (interactive()) minimize()
                }, 48, full)
                put(heading, 0, full, 1f)
                put(busy, 22, 22, left = 4)
                put(buttonIcon(R.drawable.ic_info, "Detalles", Color.WHITE) {
                    if (interactive()) expand(false, false)
                }, 48, full)
            }, full, 48, Gravity.TOP)
            chrome.place(row().apply {
                setBackgroundColor(0x66000000)
                put(live, wrap, 22, left = 10)
                seek.attachTimeline(this)
                put(buttonIcon(R.drawable.player_fullscreen, "Pantalla completa", Color.WHITE) {
                    if (interactive()) expand(true, false)
                }.apply { pad(4, 4) }, 32, 32)
            }, full, 32, Gravity.BOTTOM)
            chrome.place(status, full, wrap, Gravity.BOTTOM, x = 40, y = 4)
            chrome.place(countdown, full, 44, Gravity.BOTTOM)
        }
    }

    fun owns(active: PlaybackService) = !disposed && active === service && active.current?.feedOwner === entry &&
        !active.audioOnly && slot.generation == token && slot.isAttachedToWindow

    private fun interactive() = attached && !suspended && owns(service) &&
        service === PlaybackService.instance && entry.clip?.let { slot.accepts(it, token) } == true

    fun suspendWork() {
        suspended = true
        seek.cancelDrag()
        panel.removeCallbacks(hide)
        panel.removeCallbacks(tick)
        panel.keepScreenOn = false
    }

    fun configurationChanged(next: Int) {
        if (orientation == next) return
        orientation = next
        seek.cancelDrag()
        if (next != Configuration.ORIENTATION_LANDSCAPE || !interactive() || activity.isInMultiWindowMode ||
            player.playbackState != Player.STATE_READY || service.protectedContent) return
        val video = player.videoSize
        if (landscapeVideo(video.width, video.height, video.pixelWidthHeightRatio)) expand(true, true)
    }

    private fun reveal(show: Boolean) {
        panel.removeCallbacks(hide)
        panel.removeCallbacks(tick)
        chrome.isVisible = !service.dataWarning && (show || !player.isPlaying)
        if (suspended || !chrome.isVisible) return
        if (!dragging && player.isPlaying)
            chrome.playerControlTimeout(2800)?.let { panel.postDelayed(hide, it) }
        tick.run()
    }

    fun update() {
        if (!owns(service)) return
        suspended = !activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        if (!attached) {
            slot.place(panel)
            slot.occupied(true)
            slot.viewTreeObserver.addOnScrollChangedListener(scroll)
            surface.player = player
            chrome.isVisible = true
        }
        if (activePart !== service.current) {
            seek.cancelDrag()
            activePart = service.current
        }
        val title = service.media?.clip?.title ?: activePart?.title.orEmpty()
        if (heading.text != title) heading.text = title
        // Keep the central play button fixed at the first and last items.
        previous.visibility = if (service.canSkip(-1)) View.VISIBLE else View.INVISIBLE
        next.visibility = if (service.canSkip(1)) View.VISIBLE else View.INVISIBLE
        val counting = service.remaining > 0
        countdown.isVisible = counting
        if (counting) timer.text = activity.getString(R.string.player_countdown, service.remaining)
        if (service.dataWarning && dataPrompt == null) {
            dataPrompt = activity.videoDataConsent(
                cancel = { if (interactive()) service.cancelCountdown() },
                proceed = { if (interactive() && service.dataWarning) service.advance(1) }
            ).also { panel.place(it) }
        }
        dataPrompt?.isVisible = service.dataWarning
        panel.isFocusable = !service.dataWarning
        panel.importantForAccessibility = if (service.dataWarning) View.IMPORTANT_FOR_ACCESSIBILITY_NO
            else View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        panel.keepScreenOn = !suspended && (player.isPlaying || counting)
        play.playIcon(service)
        busy.isVisible = service.loading || player.playbackState == Player.STATE_BUFFERING
        val warning = when {
            service.waitingForNetwork -> "Sin conexión. Se reanudará si vuelve una red sin límite de datos."
            service.failure != null -> service.failure
            else -> player.playerError?.let { playbackMessage(it.errorCode) }
        }
        status.text = warning?.let(activity::uiText)
        status.isVisible = warning != null
        live.isVisible = service.live && warning == null
        val seeking = !service.live && warning == null && !counting
        seek.current.isVisible = seeking
        seek.end.isVisible = seeking
        seek.bar.visibility = if (seeking) View.VISIBLE else View.INVISIBLE
        reveal(counting || chrome.isVisible)
    }

    /** Release the surface before the detail page builds its own PlayerView.
     * Keep only the current binding as a possible return destination. */
    fun park() {
        if (panel.parent !== slot) return
        suspendWork()
        slot.viewTreeObserver.takeIf { it.isAlive }?.removeOnScrollChangedListener(scroll)
        surface.player = null
        slot.removeView(panel)
        slot.occupied(false)
    }

    fun dispose() {
        disposed = true
        slot.displaced = null
        park()
    }
}
