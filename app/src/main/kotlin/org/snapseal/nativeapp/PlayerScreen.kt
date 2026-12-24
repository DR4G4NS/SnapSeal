package org.snapseal.nativeapp

import android.app.PictureInPictureParams
import android.content.ClipData
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Rect
import android.os.Build
import android.util.Rational
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelChildren

internal interface PlayerBody {
    val view: View
    fun update()
    fun tick()
    fun resize() {}
    fun suspendWork() {}
    fun back(): Boolean = false
    fun dispose() {}
}

@OptIn(UnstableApi::class)
internal class PlayerScreen(
    val activity: MainActivity, val svc: PlaybackService, restored: PlayerPage? = null,
    val navigate: (String, Boolean) -> Unit = { page, help ->
        if (help) activity.browserMediaHelp(page) else activity.browser(page)
    }
) {
    val root = FrameLayout(activity)
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var body: PlayerBody? = null
    private var entry: PlayEntry? = null
    private var info: Media? = null
    private var music = false
    var live = false
        private set
    private var disposed = false
    private var posted = false
    private var enteringPip = false
    private var external = false
    private val supportsPip = activity.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
    private var automaticTarget: PictureTarget? = null
    private val originalOrientation = restored?.previousOrientation ?: activity.requestedOrientation
    private var restoredVideo = restored?.video
    private val brightness = activity.window.attributes.screenBrightness
    private val bars get() = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
    private val originalBehavior = bars.systemBarsBehavior
    private var immersive = false
    private var covered = false
    private var autoFullscreen = restored?.automatic == true
    internal var returnToFeed: (() -> Unit)? = null
    private var orientation = activity.resources.configuration.orientation
    var showLyrics = restored?.lyrics == true
    var pip = activity.isInPictureInPictureMode
        private set
    var fullscreen = restored?.fullscreen == true
        private set
    val expanded get() = pip || fullscreen || (entry?.short == true && !music)
    val player get() = svc.player
    val selected get() = checkNotNull(entry)
    val clip get() = entry?.displayClip(info?.clip)
    val local get() = entry?.local

    private val progress = object : Runnable {
        override fun run() {
            if (!presented()) return
            body?.tick()
            root.postDelayed(this, if (player.isPlaying) 250L else 800L)
        }
    }

    private fun presented() = !disposed && !pip && activity.isTop(root) &&
        activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)

    fun presentation(): PlayerPage? {
        val active = entry ?: return null
        if (disposed || !activity.isTop(root) || svc.current !== active || svc.audioOnly != music) return null
        return PlayerPage(active, music, showLyrics, fullscreen, autoFullscreen,
            originalOrientation, (body as? PlayerVideo)?.presentation())
    }

    fun resumeWork() {
        root.removeCallbacks(progress)
        if (!disposed && !pip) root.post(progress)
    }

    // Source replacement dispatches several callbacks synchronously. Coalesce
    // them and only replace the surface when the entry or its presentation changes.
    fun update() {
        if (disposed || posted) return
        if (body == null && svc.current != null) {
            render()
        } else {
            posted = true
            root.post {
                posted = false
                if (!disposed) render()
            }
        }
    }

    private fun render() {
        val next = svc.current
        if (next == null) {
            if (activity.isTop(root)) close()
            return
        }
        if (entry !== next || music != svc.audioOnly || live != svc.live || info !== svc.media) {
            val presentation = if (entry === next) (body as? PlayerVideo)?.presentation() else restoredVideo
            restoredVideo = null
            val turning = if (svc.audioOnly && entry !== next) (body as? PlayerAudio)?.transition() else null
            scope.coroutineContext.cancelChildren()
            body?.dispose()
            root.removeAllViews()
            if (svc.audioOnly && fullscreen) setFullscreen(false)
            entry = next
            info = svc.media
            music = svc.audioOnly
            live = svc.live
            if (!music || live) showLyrics = false
            body = if (music) PlayerAudio(this, turning) else PlayerVideo(this, presentation)
            root.place(body!!.view)
            updateBars()
            body?.resize()
        }
        root.keepScreenOn = !music && player.playWhenReady && player.playbackState != Player.STATE_ENDED &&
            player.playerError == null
        body?.update()
        syncVideoOrientation()
        if (presented() || pip && music) body?.tick()
        syncPictureInPicture()
    }

    fun suspendWork() {
        root.removeCallbacks(progress)
        body?.suspendWork()
    }

    fun hidden() {
        if (!pip && !enteringPip && !activity.isChangingConfigurations &&
            !activity.isInPictureInPictureMode && svc === PlaybackService.instance &&
            entry === svc.current) svc.pauseShort()
    }

    fun updateFavorite(saved: Boolean) { (body as? PlayerAudio)?.updateFavorite(saved) }

    fun configurationChanged() {
        root.post {
            if (disposed) return@post
            val next = activity.resources.configuration.orientation
            if (orientation != next) (body as? PlayerVideo)?.cancelGesture()
            if (orientation != next && activity.isTop(root) && !music && entry?.short != true &&
                !pip && !enteringPip && !activity.isInPictureInPictureMode && !activity.isInMultiWindowMode) {
                val video = player.videoSize
                if (next == Configuration.ORIENTATION_LANDSCAPE && !fullscreen &&
                    landscapeVideo(video.width, video.height, video.pixelWidthHeightRatio)) {
                    // Follow a normal device rotation without locking the orientation.
                    autoFullscreen = true
                    fullscreen = true
                } else if (next == Configuration.ORIENTATION_PORTRAIT && autoFullscreen) {
                    autoFullscreen = false
                    fullscreen = false
                    exitFeedFullscreen()
                }
                updateBars()
            }
            orientation = next
            body?.resize()
            syncVideoOrientation()
            syncPictureInPicture()
        }
    }

    fun setFullscreen(enable: Boolean) {
        if (fullscreen == enable || pip) return
        autoFullscreen = false
        fullscreen = enable
        updateBars()
        body?.resize()
        if (enable) syncVideoOrientation()
        else if (activity.requestedOrientation != originalOrientation)
            activity.requestedOrientation = originalOrientation
        if (!enable) exitFeedFullscreen()
    }

    /** A language picker or an external page can take the foreground during
     * this action. Only the still-visible full screen should go back. */
    private fun exitFeedFullscreen() {
        val close = returnToFeed ?: return
        returnToFeed = null
        root.post { if (!disposed && !fullscreen && !pip && activity.isTop(root)) close() }
    }

    private fun syncVideoOrientation() {
        if (!fullscreen || autoFullscreen || music || pip || enteringPip || entry?.short == true ||
            !activity.isTop(root) || activity.isInPictureInPictureMode || activity.isInMultiWindowMode) return
        val video = player.videoSize
        if (video.width <= 0 || video.height <= 0) return
        val requested = if (landscapeVideo(video.width, video.height, video.pixelWidthHeightRatio))
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else originalOrientation
        if (requested != activity.requestedOrientation) activity.requestedOrientation = requested
    }

    fun visibleLayer(layer: View?) {
        if (layer === root) covered = false else if (layer is LinearLayout) covered = true
        updateBars()
    }

    private fun updateBars() {
        val hide = expanded && !pip && !covered
        if (immersive == hide) return
        immersive = hide
        if (hide) {
            bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            bars.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            bars.systemBarsBehavior = originalBehavior
            bars.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    private data class PictureTarget(val aspect: Rational, val source: Rect) {
        fun params(automatic: Boolean): PictureInPictureParams {
            val params = PictureInPictureParams.Builder().setAspectRatio(aspect)
            if (!source.isEmpty) params.setSourceRectHint(source)
            if (Build.VERSION.SDK_INT >= 31) params.setAutoEnterEnabled(automatic)
            return params.build()
        }
    }

    private fun pictureTarget(panel: PlayerVideo): PictureTarget {
        val video = player.videoSize
        val ratio = if (video.width > 0 && video.height > 0)
            video.width * video.pixelWidthHeightRatio / video.height else 16f / 9f
        val source = Rect()
        val visual = panel.surface.videoSurfaceView ?: panel.surface
        if (!visual.getGlobalVisibleRect(source)) source.setEmpty()
        return PictureTarget(Rational((ratio.coerceIn(.42f, 2.38f) * 1000).toInt(), 1000), source)
    }

    private fun canShowPicture() = !disposed && !enteringPip && !external && !pip &&
        !activity.isFinishing && !activity.isDestroyed && activity.isTop(root) &&
        svc.current === entry && !svc.audioOnly && !svc.loading && svc.failure == null &&
        player.playerError == null

    private fun wantsAutoPicture() = canShowPicture() && player.isPlaying &&
        player.videoSize.width > 0 && activity.prefs.getBoolean(PLAY_PIP, false)

    fun externalActivity(open: Boolean) {
        external = open
        syncPictureInPicture()
    }

    /** Android 12+ consults the parameters before the Home gesture. Reset the
     * flag when this page is covered, minimized, paused, or switched to audio. */
    fun syncPictureInPicture() {
        if (Build.VERSION.SDK_INT < 31 || !supportsPip || activity.isDestroyed) return
        if (!disposed && (pip || activity.isInPictureInPictureMode)) return
        val panel = body as? PlayerVideo
        val target = if (panel != null && wantsAutoPicture())
            pictureTarget(panel).takeUnless { it.source.isEmpty } else null
        if (target == automaticTarget) return
        val params = target?.params(true)
            ?: PictureInPictureParams.Builder().setAutoEnterEnabled(false).build()
        runCatching { activity.setPictureInPictureParams(params) }
            .onSuccess { automaticTarget = target }
    }

    fun pictureInPicture(automatic: Boolean = false) {
        val panel = body as? PlayerVideo ?: return
        if (!canShowPicture() || automatic && !wantsAutoPicture()) return
        if (!supportsPip) {
            if (!automatic) activity.message("El dispositivo no admite ventana flotante.")
            return
        }
        val params = pictureTarget(panel).params(wantsAutoPicture())
        enteringPip = true
        val success = runCatching { activity.enterPictureInPictureMode(params) }.getOrDefault(false)
        enteringPip = false
        if (success) pipChanged(true)
        else if (!automatic) activity.message("Permite la ventana flotante de SnapSeal en Android.")
    }

    fun pipChanged(enabled: Boolean) {
        if (disposed || pip == enabled) return
        pip = enabled
        if (enabled) suspendWork() else resumeWork()
        if (!enabled) {
            if (music && fullscreen) setFullscreen(false)
            val originalEntry = entry
            root.post {
                // Android also leaves PiP when the user dismisses it. Pause
                // only when the activity stays hidden after that transition.
                if (!disposed && !pip && !music && entry === originalEntry &&
                    !activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                    svc.requestPlayback(false)
                }
            }
        }
        updateBars()
        body?.resize()
        body?.update()
        syncPictureInPicture()
    }

    fun back(): Boolean {
        if (body?.back() == true) return true
        if (!fullscreen || pip) return false
        setFullscreen(false)
        return true
    }

    fun close() {
        // Do not leave the library or its private navigation stack visible in
        // the system PiP window once the final item has been removed.
        if (pip && !activity.isFinishing) activity.finish()
        else if (!activity.isFinishing && activity.isTop(root)) activity.pop()
    }

    fun dispose() {
        hidden()
        disposed = true
        syncPictureInPicture()
        scope.cancel()
        body?.dispose()
        root.removeCallbacks(progress)
        if (immersive) {
            bars.systemBarsBehavior = originalBehavior
            bars.show(WindowInsetsCompat.Type.systemBars())
        }
        if (fullscreen && !autoFullscreen && !activity.isChangingConfigurations)
            activity.requestedOrientation = originalOrientation
        if (activity.window.attributes.screenBrightness != brightness) {
            activity.window.attributes = activity.window.attributes.apply { screenBrightness = brightness }
        }
    }

    fun errorText(): String? {
        if (svc.waitingForNetwork) return activity.uiText("Sin conexión. Se reanudará si vuelve una red sin límite de datos.")
        svc.failure?.let { return activity.uiText(it) }
        return player.playerError?.let { activity.uiText(playbackMessage(it.errorCode)) }
    }

    fun share() = with(activity) {
        val task = local
        val send = Intent(Intent.ACTION_SEND)
        if (task != null) {
            val uri = task.uri.toUri()
            if (uri.scheme != "content") {
                message("No se puede compartir este archivo.")
                return@with
            }
            send.type = runCatching { contentResolver.getType(uri) }.getOrNull()
                ?: if (task.format.audio) "audio/*" else "video/*"
            send.putExtra(Intent.EXTRA_STREAM, uri)
            send.clipData = ClipData.newUri(contentResolver, task.title, uri)
            send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } else {
            val url = selected.publicPage() ?: selected.clip?.url?.let(::screenAsset)
            if (url == null || !selected.recordHistory) {
                message("No se puede compartir este enlace.")
                return@with
            }
            val clip = selected.clip ?: return@with
            onlineShare(clip.copy(url = url, live = svc.live), music) { externalActivity(true) }
            return@with
        }
        externalActivity(true)
        runCatching { startActivity(Intent.createChooser(send, uiText("Compartir"))) }.onFailure {
            externalActivity(false)
            message("No hay aplicaciones para compartir este contenido.")
        }
    }

    fun listenInBackground() {
        if (pip || svc.current !== selected || !activity.isTop(root)) return
        if (svc.loading) return activity.message("Preparando el audio…")
        errorText()?.let { return activity.message(it) }
        if (fullscreen) setFullscreen(false)
        svc.listenInBackground()
        if (svc.audioOnly && svc.failure == null) close()
    }

    fun download() {
        val item = clip ?: return
        if (!svc.live && !protectedContent && svc.current === selected)
            activity.choose(item.url, svc.audioOnly, svc.media, item.itemIndex)
    }
}

internal fun MainActivity.videoDataConsent(cancel: () -> Unit, proceed: () -> Unit) = scroll(column().apply {
    gravity = Gravity.CENTER
    put(label(getString(R.string.player_data_warning_video), 14, Color.WHITE, lines = Int.MAX_VALUE).apply {
        gravity = Gravity.CENTER
        maxWidth = dp(250)
    }, wrap)
    put(row().apply {
        gravity = Gravity.CENTER
        put(uiLabel("Cancelar", 14, Color.WHITE, true, 2).apply {
            gravity = Gravity.CENTER
            minimumHeight = dp(38)
            minimumWidth = dp(108)
            action(cancel)
        }, 0, wrap, 1f)
        put(pill("Continuar", run = proceed).apply {
            minimumHeight = dp(38)
            minimumWidth = dp(114)
            maxLines = 2
            pad(8)
        }, 0, wrap, 1f, left = 8)
    }, wrap, top = 12)
}).apply {
    setBackgroundColor(0xb5000000.toInt())
    isClickable = true
}

internal fun MainActivity.liveBadge() = uiLabel("EN DIRECTO", 11, Color.WHITE, true).apply {
    gravity = Gravity.CENTER
    pad(8)
    background = shape(0xffcf2b35.toInt(), 5)
}

internal fun Long.playerTime() = durationText((coerceAtLeast(0) / 1000).toInt()).ifEmpty { "0:00" }

/** Respect Android's time-to-take-action preference. Keep controls present
 * during touch exploration or keyboard navigation of the control strip. */
internal fun View.playerControlTimeout(defaultMs: Int): Long? {
    val access = context.getSystemService(AccessibilityManager::class.java)
    if (access?.isTouchExplorationEnabled == true || !isInTouchMode && hasFocus()) return null
    return (access?.getRecommendedTimeoutMillis(defaultMs,
        AccessibilityManager.FLAG_CONTENT_CONTROLS or AccessibilityManager.FLAG_CONTENT_TEXT) ?: defaultMs).toLong()
}

/** Measure against the available row, including split screen and rotation.
 * On local video the lock and PiP buttons occupy the edges of the same row. */
@android.annotation.SuppressLint("ViewConstructor") // Programmatic only. Initial state comes from the owning controller.
internal class PlayerTransportRow(
    activity: MainActivity, private val compact: Boolean, private val local: Boolean
) : LinearLayout(activity) {
    val skipSize = if (compact && !local) 60 else 40
    val playSize = if (compact) skipSize else 66
    var reserveEdges = compact && local
        set(value) {
            if (field != value) {
                field = value
                requestLayout()
            }
        }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val preferred = context.dp(if (!compact) 40 else if (local) 62 else 12)
        val reserved = if (reserveEdges) context.dp(112) else 0
        val available = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) Int.MAX_VALUE
            else (MeasureSpec.getSize(widthMeasureSpec) - reserved).coerceAtLeast(0)
        val limit = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) Int.MAX_VALUE
            else MeasureSpec.getSize(heightMeasureSpec)
        val skip = minOf(context.dp(skipSize), available / 3, limit)
        val size = minOf(context.dp(playSize), available - 2 * skip, limit)
        val gap = minOf((available - size - 2 * skip) / 2, preferred)
        for (i in 0..2) {
            val params = getChildAt(i).layoutParams as LayoutParams
            params.width = if (i == 1) size else skip
            params.height = params.width
            if (i == 1) {
                params.leftMargin = gap
                params.rightMargin = gap
            }
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}

internal fun MainActivity.transport(
    active: PlaybackService, compact: Boolean = false, skip: (Int) -> Unit = active::advance
): PlayerTransportRow = PlayerTransportRow(this, compact, active.current?.local != null).apply {
    gravity = Gravity.CENTER
    val shade = if (compact) Color.WHITE else ink
    val sidePadding = if (skipSize == 60) 11 else 5
    put(buttonIcon(R.drawable.player_previous, "Anterior", shade) { skip(-1) }
        .apply { pad(sidePadding, sidePadding) }, skipSize, skipSize)
    put(buttonIcon(R.drawable.ic_play, "Reproducir", shade) { active.toggle() }.apply {
        val inset = if (!compact) 17 else if (playSize == 40) 4 else 11
        pad(inset, inset)
        background = shape(if (compact) 0x66000000 else if (dark) 0xff323235.toInt() else 0xffeeeeee.toInt(), 36)
    }, playSize, playSize)
    put(buttonIcon(R.drawable.player_next, "Siguiente", shade) { skip(1) }
        .apply { pad(sidePadding, sidePadding) }, skipSize, skipSize)
}

internal fun LinearLayout.updateTransport(active: PlaybackService) {
    (getChildAt(1) as android.widget.ImageView).playIcon(active)
    for (index in listOf(0, 2)) {
        val enabled = active.canSkip(index - 1)
        val button = getChildAt(index)
        button.isEnabled = enabled
        button.alpha = if (enabled) 1f else .35f
    }
}

internal class PlayerSeek(
    private val activity: MainActivity, private val svc: PlaybackService, private val owner: PlayEntry,
    private val screen: PlayerScreen? = null, overlay: Boolean = true,
    private val preview: ((Long, Long, Long) -> Unit)? = null,
    private val dragChanged: (Boolean) -> Unit = {}
) {
    constructor(screen: PlayerScreen, overlay: Boolean = false,
        preview: ((Long, Long, Long) -> Unit)? = null, dragChanged: (Boolean) -> Unit = {}) :
        this(screen.activity, screen.svc, screen.selected, screen, overlay, preview, dragChanged)

    private val player get() = svc.player
    private val color = if (overlay) Color.WHITE else activity.ink
    val current = activity.label("0:00", if (overlay) 12 else 10, color)
    val end = activity.label("0:00", if (overlay) 12 else 10, color)
    private var dragging = false
    private var initial = 0L
    private var draggedEntry: PlayEntry? = null
    private val ownsPosition get() = if (screen == null) svc.current?.feedOwner === owner else svc.current === owner
    private var strip: ChapterStrip? = null
    val bar = ChapterSlider(activity).apply {
        max = 10000
        pad(8)
        splitTrack = false
        thumb = activity.shape(yellow, 6).apply { setSize(activity.dp(12), activity.dp(12)) }
        thumbOffset = activity.dp(6)
        progressTintList = ColorStateList.valueOf(yellow)
        progressBackgroundTintList = ColorStateList.valueOf(if (overlay) 0x66ffffff else activity.line)
        secondaryProgressTintList = ColorStateList.valueOf(if (overlay) 0x99ffffff.toInt() else activity.soft)
        contentDescription = activity.uiText("Posición de reproducción")
        addOnLayoutChangeListener { _, l, t, r, b, oldL, oldT, oldR, oldB ->
            if (dragging && (r - l != oldR - oldL || b - t != oldB - oldT))
                this@PlayerSeek.cancelDrag()
        }
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onStartTrackingTouch(seekBar: SeekBar) {
                if (!ownsPosition) return
                draggedEntry = svc.current
                initial = player.currentPosition
                dragging = true
                dragChanged(true)
            }
            override fun onStopTrackingTouch(seekBar: SeekBar) {
                if (dragging && !(seekBar as ChapterSlider).cancelling && draggedEntry === svc.current &&
                    ownsPosition &&
                    !svc.live && player.isCurrentMediaItemSeekable && player.duration > 0)
                    player.seekTo(player.duration * seekBar.progress / max)
                draggedEntry = null
                dragging = false
                dragChanged(false)
            }
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                if (!fromUser || !ownsPosition || dragging && draggedEntry !== svc.current ||
                    svc.live || player.duration <= 0) return
                val position = player.duration * progress / max
                current.text = position.playerTime()
                if (dragging) {
                    preview?.invoke(position, player.duration, position - initial)
                    strip?.tick(position)
                } else if (player.isCurrentMediaItemSeekable) player.seekTo(position)
            }
        })
    }

    fun cancelDrag() {
        if (!dragging) return
        bar.cancelDrag()
        if (dragging) {
            draggedEntry = null
            dragging = false
            dragChanged(false)
        }
        tick()
    }

    fun tick() {
        val duration = player.duration
        val position = player.currentPosition
        bar.isEnabled = !svc.live && duration > 0 && player.isCurrentMediaItemSeekable
        bar.bind(svc.chapters, duration)
        if (!dragging) {
            strip?.tick(position)
            val stamp = position.playerTime()
            if (current.text != stamp) current.text = stamp
            bar.progress = if (duration > 0) (position * bar.max / duration).toInt() else 0
        }
        bar.secondaryProgress = if (duration > 0) (player.bufferedPosition * bar.max / duration).toInt() else 0
        val total = duration.playerTime()
        if (end.text != total) end.text = total
    }

    fun attachTimeline(row: LinearLayout) {
        for (clock in listOf(current, end)) {
            clock.gravity = Gravity.CENTER
            clock.textSize = 13f
            clock.setAutoSizeTextTypeUniformWithConfiguration(10, 13, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
        }
        bar.pad(6)
        row.put(current, 60, full)
        row.put(bar, 0, full, 1f, left = 4, right = 4)
        row.put(end, 60, full)
    }

    fun panel(): LinearLayout = with(activity) {
        column().apply {
            put(bar, full, 26, left = 24, right = 24)
            put(row().apply {
                put(current, wrap)
                put(View(activity), 0, 1, 1f)
                put(end, wrap)
            }, left = 32, right = 32)
            val controls = ChapterStrip(checkNotNull(screen))
            strip = controls
            put(controls.view, full, 42, left = 28, right = 28, top = 8)
        }
    }
}
