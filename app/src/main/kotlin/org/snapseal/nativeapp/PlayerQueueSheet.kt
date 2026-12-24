package org.snapseal.nativeapp

import android.annotation.SuppressLint
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.ListView
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.Player
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs

/** Use a recycling list here: a local folder can contain thousands of tracks. */
internal fun MainActivity.queueSheet(
    svc: PlaybackService, listen: () -> Unit = svc::listenInBackground, open: () -> Unit
) {
    var observer: Job? = null
    var entries = svc.queue.toList()
    var active = svc.current
    var media = svc.media
    val numberFormat = java.text.NumberFormat.getIntegerInstance(resources.configuration.locales[0])
    val panel = FrameLayout(this).apply {
        setBackgroundColor(0x66000000)
        setOnClickListener { pop() }
    }

    fun actions(entry: PlayEntry) {
        val index = svc.queue.indexOf(entry)
        if (index < 0) return
        val content = column()
        content.put(label(entry.title, 16, ink, true, 2).apply { pad(18, 10) })
        fun item(id: Int, label: String, run: (Int) -> Unit) {
            content.put(option(id, label) {
                pop()
                val position = svc.queue.indexOf(entry)
                if (position >= 0) run(position)
            })
        }
        if (index != svc.index && index != svc.index + 1)
            item(R.drawable.player_next, "Reproducir a continuación") {
                svc.move(it, svc.index + if (it < svc.index) 0 else 1)
            }
        if (index > 0) item(R.drawable.player_previous, "Subir una posición") { svc.move(it, it - 1) }
        if (index < svc.queue.lastIndex)
            item(R.drawable.player_next, "Bajar una posición") { svc.move(it, it + 1) }
        if (entry.local != null)
            item(R.drawable.player_add, "Añadir a una lista") { addToPlaylist(listOf(entry.local)) }
        if (entry.clip != null) {
            entry.listItem(entry.clip)?.let { post ->
                item(R.drawable.player_add, "Guardar en una lista") { saveOnline(post) }
            }
            if (entry.publicPage() != null)
                item(R.drawable.ic_world, "Abrir en el navegador") {
                    if (isTop(panel)) {
                        pop()
                        playback.openQueuePage(entry)
                    }
                }
        }
        item(R.drawable.ic_close, "Quitar de la cola") { svc.remove(it) }
        sheet(content)
    }

    class QueueRow {
        private lateinit var entry: PlayEntry
        private var cover: String? = null
        private val number = label("", 12, soft).apply { gravity = Gravity.CENTER }
        private val art = FrameLayout(this@queueSheet)
        private val spectrum = LyricSpectrum(this@queueSheet)
        private val paused = icon(R.drawable.ic_play, android.graphics.Color.WHITE)
        private val name = label("", 14, ink)
        private val detail = label("", 12, soft)
        private val download = buttonIcon(R.drawable.ic_download, "") {
            if (entry.live || svc.current === entry && svc.protectedContent) return@buttonIcon
            val item = entry.clip ?: return@buttonIcon
            val ready = if (svc.current === entry) svc.media else null
            val clip = ready?.clip ?: item
            choose(clip.url, if (ready != null) svc.audioOnly else entry.music, ready, clip.itemIndex)
        }
        private val video = buttonIcon(R.drawable.ic_video, "Ver vídeo") {
            if (svc.current === entry && svc.audioOnly && svc.media?.formats?.any { !it.audio } == true) {
                pop()
                svc.changeSource(audioOnly = false)
                open()
            }
        }
        private val loading = spinner()
        private val more = buttonIcon(R.drawable.ic_more, "") { actions(entry) }
        private val remove = buttonIcon(R.drawable.ic_close, "", soft) {
            svc.remove(svc.queue.indexOf(entry))
        }
        val root = row().apply {
            tag = this@QueueRow
            pad(8, 6)
            put(number, 32, 44)
            put(FrameLayout(this@queueSheet).apply {
                place(art)
                place(spectrum, 18, 18)
                place(paused, 22, 22)
                place(loading, 24, 24)
            }, 44, 44, right = 10)
            put(column().apply {
                put(name)
                put(detail, top = 3)
            }, 0, wrap, 1f)
            put(download, 40, 40)
            put(video, 40, 40)
            put(more, 40, 40)
            put(remove, 40, 40)
            action {
                val selected = svc.queue.indexOf(entry)
                if (selected < 0) return@action
                if (selected == svc.index && !svc.protectedContent &&
                    (entry.local != null || svc.failure != null || svc.player.playerError != null)) {
                    svc.toggle()
                    return@action
                }
                pop()
                if (selected != svc.index) svc.jump(selected)
                open()
            }
            setOnLongClickListener { actions(entry); true }
        }

        fun bind(item: PlayEntry, position: Int) {
            val playing = item === active
            val clip = if (playing) svc.media?.clip ?: item.clip else item.clip
            if (!::entry.isInitialized || entry !== item || clip?.cover != cover) {
                entry = item
                cover = clip?.cover
                art.removeAllViews()
                art.place(playerCover(item, clip, 46))
            }
            val buffering = playing && (svc.loading || svc.player.playbackState == Player.STATE_BUFFERING)
            val blocked = playing && svc.protectedContent
            val note = when {
                blocked -> uiText("Este contenido está protegido.")
                item.live && (!playing || svc.failure == null && svc.player.playerError == null) -> uiText("EN DIRECTO")
                !playing -> clip?.author.orEmpty().ifBlank { item.local?.format?.label.orEmpty() }
                svc.failure != null || svc.player.playerError != null -> uiText("Reintentar")
                svc.player.isPlaying || buffering -> uiText("Reproduciendo")
                else -> uiText("En pausa")
            }
            loading.visibility = if (buffering) View.VISIBLE else View.GONE
            val localActive = playing && item.local != null && !buffering && !blocked &&
                svc.failure == null && svc.player.playerError == null
            art.alpha = if (buffering || localActive) .55f else 1f
            spectrum.isVisible = localActive && svc.player.isPlaying
            paused.isVisible = localActive && !svc.player.isPlaying
            val showVideo = playing && !blocked && svc.audioOnly && item.clip != null &&
                svc.media?.formats?.any { !it.audio } == true
            video.visibility = if (showVideo) View.VISIBLE else View.GONE
            number.visibility = if (item.clip != null && svc.audioOnly) View.GONE else View.VISIBLE
            root.setBackgroundColor(if (!playing) 0 else if (dark) 0x33ffcd22 else 0x26ffcd22)
            number.text = numberFormat.format(position + 1)
            name.text = clip?.title ?: item.title
            name.setTypeface(null, if (playing) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
            detail.text = note
            detail.visibility = if (note.isNotBlank()) View.VISIBLE else View.GONE
            download.visibility = if (item.clip == null || item.live || blocked) View.GONE else View.VISIBLE
            download.contentDescription = uiFormat("Descargar {0}", item.title)
            more.contentDescription = uiFormat("Opciones de {0}", item.title)
            remove.contentDescription = uiFormat("Quitar {0} de la cola", item.title)
        }
    }
    val adapter = object : BaseAdapter() {
        override fun getCount() = entries.size
        override fun getItem(position: Int) = entries[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, recycled: View?, parent: ViewGroup): View {
            val row = recycled?.tag as? QueueRow ?: QueueRow()
            row.bind(getItem(position), position)
            return row.root
        }
    }
    val list = ListView(this).apply {
        divider = null
        this.adapter = adapter
        setSelection(svc.index.coerceAtLeast(0))
    }
    val title = label("", 17, ink, true)
    val listTitle = label("", 16, ink, true)
    fun playFirst() {
        if (svc.current == null || !isTop(panel)) return
        pop()
        svc.jump(0)
        open()
    }
    val playAll = queueBadge(false, ::playFirst)
    val listenNow = queueBadge(true) {
        if (svc.current?.local == null || !isTop(panel)) return@queueBadge
        pop()
        listen()
    }
    val localHeader = row().apply {
        put(listTitle, 0, full, 1f, left = 16, right = 8)
        put(playAll, wrap, 32, right = 16)
        put(listenNow, wrap, 32, right = 16)
    }
    val all = pill("Reproducir todo", false, ::playFirst)
    val shuffle = buttonIcon(R.drawable.player_shuffle, "Aleatorio") { svc.toggleShuffle() }
    val repeat = buttonIcon(R.drawable.player_repeat, "Repetición") { changeRepeat(svc) }
    val panelContent = column().apply {
        isClickable = true
        background = shape(page, 0).apply {
            val radius = dp(14).toFloat()
            cornerRadii = floatArrayOf(radius, radius, radius, radius, 0f, 0f, 0f, 0f)
        }
        gravity = Gravity.CENTER_HORIZONTAL
        put(QueueDropHandle(this@queueSheet, this) { if (isTop(panel)) pop() }, full, 28)
        put(localHeader, full, 48)
        put(row().apply {
            put(title, 0, full, 1f, left = 16)
            put(shuffle, 44, 44)
            put(repeat, 44, 44)
            put(buttonIcon(R.drawable.ic_close, "Cerrar") { pop() }, 44, 44, right = 4)
        }, full, 52)
        put(list, full, 0, 1f)
        put(all, full, 44, left = 16, top = 8, right = 16, bottom = 14)
    }
    val height = (resources.configuration.screenHeightDp * .78f).toInt()
    panel.place(panelContent, full, height, Gravity.BOTTOM)
    val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            if (events.containsAny(Player.EVENT_PLAYBACK_STATE_CHANGED, Player.EVENT_IS_PLAYING_CHANGED,
                    Player.EVENT_PLAYER_ERROR)) adapter.notifyDataSetChanged()
        }
    }
    svc.player.addListener(listener)
    push(panel, dispose = {
        observer?.cancel()
        if (svc === PlaybackService.instance) svc.player.removeListener(listener)
    })
    observer = lifecycleScope.launch {
        svc.changes.collect {
            if (svc.current == null) {
                if (svc.queue.isEmpty() && isTop(panel)) pop()
                return@collect
            }
            title.text = getString(R.string.player_queue_count, svc.index + 1, svc.queue.size)
            val local = svc.current?.local != null && svc.queue.all { entry -> entry.local != null }
            val video = local && !svc.audioOnly && svc.current?.local?.format?.audio == false
            localHeader.isVisible = local
            listTitle.text = uiText(if (video) "Todos los vídeos" else "Todas las canciones")
            playAll.isVisible = local && !video
            listenNow.isVisible = video && !svc.protectedContent
            all.isVisible = !local || video
            repeat.isVisible = !svc.live && svc.current?.short != true
            shuffle.isVisible = svc.current?.short != true
            repeat.displayRepeat(svc)
            shuffle.setColorFilter(if (svc.shuffled) yellow else ink)
            shuffle.isEnabled = svc.queue.size > 1
            shuffle.alpha = if (shuffle.isEnabled) 1f else .35f
            val changed = active !== svc.current
            if (changed || entries != svc.queue || media !== svc.media) {
                entries = svc.queue.toList()
                media = svc.media
                active = svc.current
                adapter.notifyDataSetChanged()
                if (changed) list.setSelection(svc.index)
            }
        }
    }
}
/** Only the grip owns downward drags. The list retains its own scrolling and
 * an interrupted gesture returns the sheet to exactly the same position. */
@SuppressLint("ViewConstructor")
internal class QueueDropHandle(
    activity: MainActivity, private val sheet: View, private val dismiss: () -> Unit
) : FrameLayout(activity) {
    private var downX = 0f
    private var downY = 0f
    private val slop = ViewConfiguration.get(context).scaledTouchSlop

    init {
        place(View(context).apply { background = context.shape(context.line, 2) }, 48, 4)
        contentDescription = context.uiText("Cerrar panel")
        isFocusable = true
        isClickable = true
    }

    override fun performClick(): Boolean {
        super.performClick()
        dismiss()
        return true
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val dx = event.rawX - downX
        val dy = event.rawY - downY
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                sheet.animate().cancel()
                downX = event.rawX
                downY = event.rawY
            }
            MotionEvent.ACTION_MOVE -> if (dy > slop && dy > abs(dx)) sheet.translationY = dy * .8f
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val tap = abs(dx) <= slop && abs(dy) <= slop
                val pull = opensAudioQueue(dx, -dy, resources.displayMetrics.density, event.eventTime - event.downTime)
                if (event.actionMasked == MotionEvent.ACTION_UP && (tap || pull)) performClick()
                else sheet.animate().translationY(0f).setDuration(140).start()
            }
        }
        return true
    }
}
