package org.snapseal.nativeapp

import android.graphics.Color
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.media3.common.Player
import kotlinx.coroutines.launch

internal class PlayerAudio(private val screen: PlayerScreen, turning: TurningCover? = null) : PlayerBody {
    private val activity = screen.activity
    private val svc = screen.svc
    private val entry = screen.selected
    private val local = screen.local
    private val online = screen.clip
    private val live = screen.live
    private val seek = PlayerSeek(screen)
    private val lyrics = PlayerLyrics(screen) { showLyrics(true) }
    private val showingLyrics get() = screen.showLyrics
    private var lyricsStarted = false
    private val artwork = activity.playerCover(entry, online, 240, 10,
        activity.playback.feedSnapshot(entry)?.takeIf { it.image != null })
    private var previousCover: Drawable? = null
    private val blur = ImageView(activity).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        if (Build.VERSION.SDK_INT >= 31) {
            val radius = activity.dp(30).toFloat()
            setRenderEffect(RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP))
            alpha = .35f
        } else alpha = .1f
    }
    private val cover = AudioCover(screen, artwork, turning) {
        if (live) svc.toggle() else showLyrics(true)
    }
    private val controls = activity.transport(svc, skip = cover::skip)
    fun transition() = cover.transition()

    override fun suspendWork() {
        cover.suspendWork()
        lyrics.resetPreview()
        spectrum.visibility = View.GONE
    }
    private val title = activity.label(online?.title ?: entry.title, 16, activity.ink).apply {
        gravity = Gravity.CENTER
        minimumHeight = activity.dp(24)
        marquee()
    }
    private val author = activity.label(online?.author.orEmpty(), 13, activity.soft).apply {
        gravity = Gravity.CENTER
        if (!online?.channelUrl.isNullOrBlank()) action { online?.let { activity.showChannel(it) } }
    }
    private val status = activity.label("", 13, activity.ink, lines = 3).apply {
        gravity = Gravity.CENTER
        action { if (svc.dataWarning) svc.advance(1) else if (!screen.protectedContent) svc.toggle() }
    }
    private val browser = entry.publicPage()?.let {
        activity.pill("Abrir en el navegador", false) {
            if (screen.errorText() != null) screen.openPage()
        }
    }
    private val savedPost = online?.let(entry::listItem)
    private val favorite = activity.buttonIcon(R.drawable.player_heart, "Favoritos") {
        if (local != null) {
            val now = activity.toggleFavorite(local)
            updateFavorite(now)
            activity.message(if (now) "Se añadió a Favoritos." else "Se quitó de Favoritos.")
        } else if (savedPost != null) activity.saveOnline(savedPost)
    }
    private val lyricButton = activity.buttonIcon(R.drawable.player_lyrics, "Ver letra") {
        showLyrics(!showingLyrics)
    }
    private val repeat = activity.buttonIcon(R.drawable.player_repeat, "Repetición") {
        activity.changeRepeat(svc)
    }
    private val shuffle = activity.buttonIcon(R.drawable.player_shuffle, "Aleatorio") { svc.toggleShuffle() }
    private val loading = activity.spinner()
    private val download = if (online != null && !live)
        activity.buttonIcon(R.drawable.ic_download, "Descargar") { screen.download() } else null
    private val showVideo = if (online != null && svc.media?.formats?.any { !it.audio } == true)
        activity.pill("Ver vídeo", false) { svc.changeSource(audioOnly = false) } else null
    private val titleBar = with(activity) {
        row().apply {
            put(buttonIcon(R.drawable.player_down, "Minimizar") { back() }, 48, 48)
            put(uiLabel("Reproduciendo", 15, ink, true), 0, full, 1f, left = 4)
            download?.let { put(it, 44, 44) }
            put(buttonIcon(R.drawable.ic_more, "Más opciones") { screen.options() }, 48, 48)
        }
    }
    private val actions = with(activity) {
        row().apply {
            put(shuffle, 0, 48, 1f)
            if (!live) put(repeat, 0, 48, 1f)
            if (local != null || savedPost != null) put(favorite, 0, 48, 1f)
            if (!live) put(lyricButton, 0, 48, 1f)
            put(buttonIcon(R.drawable.player_queue, "Cola de reproducción") {
                playback.openQueue()
            }, 0, 48, 1f)
        }
    }
    private val content = with(activity) {
        column().apply {
            gravity = Gravity.CENTER_HORIZONTAL
            clipChildren = false
            put(cover, 240, 240, top = 24)
            put(this@PlayerAudio.title, left = 32, top = 32, right = 32)
            put(author, left = 24, top = 4, right = 24)
            put(status, left = 20, top = 6, right = 20)
            browser?.let { put(it, wrap, 42, top = 8) }
            put(loading, 24, 24, top = 6)
            if (live) put(liveBadge(), wrap, 24, top = 10) else put(seek.panel(), top = if (online?.author.isNullOrBlank()) 20 else 10)
            put(controls, full, 66, top = 24)
            put(actions, full, 52, left = 20, top = 18, right = 20, bottom = 12)
            if (!live) put(lyrics.compact, full, wrap, left = 16, top = 8, right = 16, bottom = 24)
            showVideo?.let { put(it, wrap, 40, bottom = 12) }
        }
    }
    private val lyricPlay = activity.buttonIcon(R.drawable.ic_play, "Reproducir") { svc.toggle() }
    private val lyricTitle = activity.label(title.text.toString(), 15, activity.ink, true).apply { marquee() }
    private val lyricCover = ImageView(activity).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        background = activity.shape(activity.surface, 6)
        clipToOutline = true
    }
    private val spectrum = LyricSpectrum(activity)
    private val lyricPage = with(activity) {
        column().apply {
            put(row().apply {
                put(buttonIcon(R.drawable.player_down, "Cerrar letra") { showLyrics(false) }, 48, 48)
                put(FrameLayout(activity).apply {
                    background = shape(Color.BLACK, 6)
                    clipToOutline = true
                    place(lyricCover)
                    place(spectrum, 18, 18)
                }, 48, 48, right = 12)
                put(lyricTitle, 0, full, 1f)
                put(lyricPlay, 48, 48, right = 6)
            }, full, 64)
            put(lyrics.view, full, 0, 1f, top = 12)
        }
    }
    private val grip = AudioQueueGrip(activity) {
        if (svc.current === entry && activity.isTop(screen.root) && !screen.pip) activity.playback.openQueue()
    }
    private val normalPage = activity.column().apply {
        put(titleBar, full, 48)
        put(activity.scroll(content), full, 0, 1f)
        put(grip, full, 54)
    }
    private val picture = ImageView(activity).apply {
        scaleType = ImageView.ScaleType.FIT_CENTER
        setBackgroundColor(Color.BLACK)
    }
    override val view = FrameLayout(activity).apply {
        setBackgroundColor(activity.page)
        place(blur, full, 295, Gravity.TOP)
        place(View(activity).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.TRANSPARENT, activity.page))
        }, full, 295, Gravity.TOP)
        place(normalPage)
        place(lyricPage)
        place(picture)
    }

    init {
        if (local != null) {
            updateFavorite(activity.isFavorite(local))
            screen.scope.launch {
                val meta = runCatching { activity.localMetadata(local) }.getOrNull() ?: return@launch
                if (meta.title.isNotBlank()) {
                    title.text = meta.title
                    lyricTitle.text = meta.title
                }
                author.text = listOf(meta.artist, meta.album).filter { it.isNotBlank() }.distinct().joinToString(" · ")
                author.visibility = if (author.text.isEmpty()) View.GONE else View.VISIBLE
            }
        }
        author.visibility = if (author.text.isEmpty()) View.GONE else View.VISIBLE
        if (online != null) {
            favorite.setImageResource(R.drawable.player_add)
            favorite.contentDescription = activity.uiText("Guardar en una lista")
        }
    }

    private fun showLyrics(show: Boolean) {
        lyrics.resetPreview()
        screen.showLyrics = show
        resize()
        update()
    }

    override fun resize() {
        val config = activity.resources.configuration
        val square = minOf(240, config.screenWidthDp - 56, config.screenHeightDp - 390).coerceAtLeast(140)
        val params = cover.layoutParams as LinearLayout.LayoutParams
        normalPage.visibility = if (!showingLyrics && !screen.pip) View.VISIBLE else View.GONE
        lyricPage.visibility = if (showingLyrics && !screen.pip) View.VISIBLE else View.GONE
        picture.visibility = if (screen.pip) View.VISIBLE else View.GONE
        params.width = activity.dp(square)
        params.height = activity.dp(square)
        cover.layoutParams = params
    }

    fun updateFavorite(checked: Boolean) {
        favorite.setImageResource(if (checked) R.drawable.player_heart_on else R.drawable.player_heart)
        favorite.setColorFilter(if (checked) 0xfffa5252.toInt() else activity.ink)
        favorite.contentDescription = activity.uiText(if (checked) "Quitar de Favoritos" else "Añadir a Favoritos")
    }

    override fun update() {
        cover.update()
        controls.updateTransport(svc)
        lyricPlay.playIcon(svc)
        grip.bind(svc.index, svc.queue.size)
        val state = svc.player.playbackState
        if (!live && !lyricsStarted && !svc.loading && (state == Player.STATE_READY ||
                showingLyrics && state != Player.STATE_BUFFERING)) {
            lyricsStarted = true
            lyrics.load()
        }
        val error = screen.errorText()
        val access = if (screen.protectedContent) View.GONE else View.VISIBLE
        download?.visibility = access
        showVideo?.visibility = access
        status.visibility = if (error == null && !svc.dataWarning) View.GONE else View.VISIBLE
        status.text = when {
            svc.dataWarning -> activity.getString(R.string.player_data_warning_audio)
            svc.waitingForNetwork -> error + " " + activity.uiText("Cancelar reanudación")
            screen.protectedContent -> error
            else -> error?.let { activity.uiFormat("{0} Toca para reintentar.", it) }
        }
        browser?.visibility = if (error != null && !svc.dataWarning) View.VISIBLE else View.GONE
        loading.visibility = if (svc.loading || svc.player.playbackState == Player.STATE_BUFFERING)
            View.VISIBLE else View.GONE
        repeat.displayRepeat(svc)
        shuffle.setColorFilter(if (svc.shuffled) yellow else activity.ink)
        shuffle.isEnabled = svc.queue.size > 1
        shuffle.alpha = if (shuffle.isEnabled) 1f else .35f
    }

    override fun tick() {
        val running = showingLyrics && !screen.pip && svc.player.isPlaying && activity.isTop(screen.root)
        spectrum.visibility = if (running) View.VISIBLE else View.GONE
        lyricCover.alpha = if (running) .62f else 1f
        val image = artwork.drawable
        if (previousCover !== image) {
            previousCover = image
            blur.setImageDrawable(image?.constantState?.newDrawable(activity.resources)?.mutate())
            lyricCover.setImageDrawable(image?.constantState?.newDrawable(activity.resources)?.mutate())
            picture.setImageDrawable(image?.constantState?.newDrawable(activity.resources)?.mutate())
        }
        if (lyricsStarted && !screen.pip) lyrics.tick()
        if (!live && !showingLyrics) seek.tick()
    }

    override fun back(): Boolean {
        if (!showingLyrics) return false
        showLyrics(false)
        return true
    }
}
