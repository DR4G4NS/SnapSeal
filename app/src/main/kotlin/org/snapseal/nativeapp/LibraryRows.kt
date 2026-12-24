package org.snapseal.nativeapp

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import androidx.core.view.doOnPreDraw
import androidx.core.view.isVisible
import kotlinx.coroutines.Job

internal fun MainActivity.libraryBar(
    name: String, close: (() -> Unit)? = { back() }, buttons: LinearLayout.() -> Unit = {}
) = row().apply {
    if (close != null) put(buttonIcon(R.drawable.ic_back, "Atrás", run = close), 48, 48)
    put(label(name, if (close == null) 16 else 18, ink, true),
        0, full, 1f, left = if (close == null) 16 else 6)
    buttons()
    gap(6)
}

internal fun MainActivity.emptyLibrary(
    id: Int, title: String, detail: String = "", action: String = "", click: () -> Unit = {}
): View = scroll(column().apply {
    gravity = Gravity.CENTER
    pad(24, 16)
    put(FrameLayout(this@emptyLibrary).apply {
        background = shape(surface, 60)
        place(icon(id, yellow), 54, 54)
    }, 110, 110)
    put(uiLabel(title, 17, ink, true, 3).apply { gravity = Gravity.CENTER }, top = 20)
    if (detail.isNotEmpty()) put(uiLabel(detail, 13, soft, lines = 5).apply {
        gravity = Gravity.CENTER
    }, top = 8)
    if (action.isNotEmpty()) put(pill(action, run = click), wrap, 44, top = 22)
})

internal fun MainActivity.libraryCover(task: Transfer, side: Int = 80): View = FrameLayout(this).apply {
    background = shape(surface, 8)
    clipToOutline = true
    place(icon(task.kindIcon, soft), side / 2, side / 2)
    val image = LibraryArtwork(this@libraryCover).apply { disc = task.format.audio }
    place(image)
    if (task.uri.isNotEmpty()) addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
        private var loading: Job? = null
        override fun onViewAttachedToWindow(v: View) { loading = loadArt(task, image, side) }
        override fun onViewDetachedFromWindow(v: View) { loading?.cancel() }
    })
}

/** The four bars indicate ongoing playback, with no microphone or audio capture. */
private class LibrarySpectrum @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) :
    View(context, attrs) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    var playing = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val animated = playing && isShown && ValueAnimator.areAnimatorsEnabled()
        val phase = if (animated) (drawingTime % 1500L) * kotlin.math.PI * 2 / 1500L else 0.0
        val bar = width / 7.9f
        for (i in 0 until 4) {
            val level = (.64 + .34 * kotlin.math.sin(phase * (1 + i % 2) + i * 2.15)).toFloat()
            val start = i * bar * 2.3f
            val top = height * (1f - level)
            canvas.drawRoundRect(start, top, start + bar, height.toFloat(), bar / 2, bar / 2, paint)
        }
        if (animated) postInvalidateDelayed(40L)
    }
}

internal class MediaRows(
    private val activity: MainActivity,
    private val click: (Transfer) -> Unit,
    private val more: (Transfer) -> Unit,
    private val hold: (Transfer) -> Unit,
    private val compact: Boolean = false
) : BaseAdapter() {
    var items: List<Transfer> = emptyList()
        private set
    private var selection: Set<String>? = null
    private var folders = emptyList<LocalFolder>()
    private var sections = LibrarySections()
    private var openFolder: ((LocalFolder) -> Unit)? = null
    private var favorites = emptySet<String>()
    val list = ListView(activity).apply {
        divider = null
        overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        isVerticalScrollBarEnabled = true
        adapter = this@MediaRows
        setRecyclerListener { (it.tag as? MediaRow)?.cancel() }
    }

    fun update(
        items: List<Transfer>, selected: Set<String>? = null, folders: List<LocalFolder> = emptyList(),
        openFolder: ((LocalFolder) -> Unit)? = null, sections: LibrarySections = LibrarySections()
    ) {
        if (selected != null && selection != null && this.items === items &&
            this.folders === folders && this.sections.headers == sections.headers && this.openFolder === openFolder) {
            selection = selected
            // Selection does not change order. Keep the visible covers and
            // metadata jobs attached, including those still being decoded.
            for (i in 0 until list.childCount) (list.getChildAt(i).tag as? MediaRow)?.refreshSelection()
            return
        }
        this.folders = folders
        this.sections = sections
        this.openFolder = openFolder
        list.isFastScrollEnabled = items.size + folders.size >= 100
        if (this.items !== items || selected == null) {
            favorites = activity.playlists.get(FAVORITES)?.uris.orEmpty().toHashSet()
        }
        this.items = items
        selection = selected
        notifyDataSetChanged()
    }

    fun reveal(uri: String): Boolean {
        val index = items.indexOfFirst { it.uri == uri }
        if (index < 0) return false
        val target = sections.rowOf(index) + list.headerViewsCount + folders.size
        list.setSelectionFromTop(target, 0)
        list.doOnPreDraw {
            val row = list.getChildAt(target - list.firstVisiblePosition)?.tag as? MediaRow
            row?.flash(uri)
        }
        return true
    }

    fun clear() {
        list.adapter = null
        folders = emptyList()
        openFolder = null
        sections = LibrarySections()
        items = emptyList()
    }

    override fun getCount() = folders.size + items.size + sections.headers.size
    override fun getViewTypeCount() = 3
    override fun areAllItemsEnabled() = false
    override fun isEnabled(position: Int) = getItemViewType(position) != 2
    override fun getItemViewType(position: Int) = when {
        position < folders.size -> 1
        sections.at(position - folders.size) != null -> 2
        else -> 0
    }
    override fun getItem(position: Int): Any {
        if (position < folders.size) return folders[position]
        val row = position - folders.size
        return sections.at(row) ?: items[sections.itemAt(row)]
    }
    override fun getItemId(position: Int) = position.toLong()
    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
        if (position < folders.size) {
            val child = folders[position]
            return activity.dataOption(R.drawable.ic_folder, child.title) { openFolder?.invoke(child) }
        }
        val local = position - folders.size
        sections.at(local)?.let { heading ->
            val label = convertView as? android.widget.TextView ?: activity.label("", 14, activity.soft).apply {
                setPadding(activity.dp(16), activity.dp(20), activity.dp(16), activity.dp(8))
                isAccessibilityHeading = true
            }
            label.text = activity.uiText(heading.name)
            return label
        }
        val row = convertView?.tag as? MediaRow ?: MediaRow()
        row.bind(items[sections.itemAt(local)])
        return row.view
    }

    private inner class MediaRow {
        private var job: Job? = null
        private var task: Transfer? = null
        private var highlight: ValueAnimator? = null
        private val titleView = activity.label("", 14, activity.ink, lines = 2).apply {
            if (compact) setLineSpacing(activity.dp(6).toFloat(), 1f)
        }
        private val details = activity.label("", 12, activity.soft)
        private val image = LibraryArtwork(activity)
        private val fallback = activity.icon(R.drawable.ic_video, activity.soft)
        private val kind = activity.icon(R.drawable.ic_video, activity.soft)
        private val choose = FrameLayout(activity)
        private val star = activity.icon(R.drawable.lib_heart, yellow)
        private val captions = activity.icon(R.drawable.player_captions, activity.soft).apply {
            contentDescription = activity.uiText("Subtítulos")
        }
        private val spectrum = LibrarySpectrum(activity)
        private val playing = FrameLayout(activity).apply {
            background = if (compact) activity.shape(0x33000000, 4)
                else activity.shape(0x66000000, 24)
            place(spectrum, 18, 18)
        }
        private val button = activity.buttonIcon(R.drawable.ic_more, "Más opciones") {
            task?.let { if (selection == null) more(it) else click(it) }
        }
        val view = with(activity) {
            row().apply {
                tag = this@MediaRow
                val side = if (compact) 48 else 80
                minimumHeight = dp(side + 16)
                put(FrameLayout(activity).apply {
                    background = shape(surface, if (compact) 4 else 8)
                    clipToOutline = true
                    place(fallback, 32, 32)
                    place(image)
                    place(playing, 48, 48)
                    place(star, 16, 16, Gravity.END or Gravity.BOTTOM, 4, 4)
                }, side, side, left = 16, top = 8, right = 16, bottom = 8)
                put(column().apply {
                    put(titleView)
                    if (!compact) put(row().apply {
                        put(kind, 16, 16)
                        put(details, wrap, wrap, left = 4)
                        put(captions, 16, 16, left = 6)
                    }, top = 4)
                }, 0, wrap, 1f)
                put(button.apply { pad(12, 12) }, 48, 48, left = if (compact) 0 else 6, right = 2)
                put(choose, 22, 22, left = 18, right = 16)
                action { task?.let(click) }
                setOnLongClickListener { task?.let(hold); true }
                addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                    override fun onViewDetachedFromWindow(v: View) { cancel() }
                    override fun onViewAttachedToWindow(v: View) {
                        if (job == null) task?.let { load(it) }
                    }
                })
            }
        }

        fun flash(uri: String) {
            if (task?.uri != uri || !ValueAnimator.areAnimatorsEnabled()) return
            highlight?.cancel()
            highlight = ValueAnimator.ofInt(1, 0, 1, 0).apply {
                duration = 1000L
                addUpdateListener { view.isPressed = it.animatedValue != 0 }
                start()
            }
        }

        fun cancel() {
            highlight?.cancel()
            highlight = null
            view.isPressed = false
            job?.cancel()
            job = null
        }

        private fun info(item: Transfer, duration: String = "") = listOf(
            duration.ifBlank { item.extension.uppercase() }, bytesText(item.size)
        ).filter { it.isNotBlank() }.joinToString("  ·  ")

        private fun load(item: Transfer) {
            job = if (compact) activity.loadArt(item, image, 48) else activity.loadArt(item, image) { meta ->
                if (item.uri == task?.uri) details.text = info(item, durationText((meta.durationMs / 1000).toInt()))
            }
        }

        fun refreshSelection(): Unit = with(activity) {
            val selected = selection
            val checked = selected != null && task?.uri?.let(selected::contains) == true
            button.isVisible = selected == null
            choose.isVisible = selected != null
            if (selected != null && choose.tag != checked) {
                choose.tag = checked
                choose.removeAllViews()
                choose.background = if (checked) shape(yellow, 11) else shape(Color.TRANSPARENT, 11, soft)
                if (checked) choose.place(icon(R.drawable.ic_check, blackInk), 16, 16)
                choose.contentDescription = uiText(if (checked) "Quitar selección" else "Seleccionar")
            }
            view.isSelected = checked
            view.isActivated = checked
        }

        fun bind(item: Transfer) = with(activity) {
            val changed = task != item
            task = item
            titleView.text = item.title
            button.contentDescription = activity.uiFormat("Opciones de {0}", item.title)
            refreshSelection()
            star.isVisible = !compact && item.uri in favorites
            captions.isVisible = !item.format.audio && !item.image && item.format.subtitle.isNotBlank()
            val service = PlaybackService.instance
            playing.isVisible = service?.current?.local?.uri == item.uri
            if (compact) titleView.setTextColor(if (playing.isVisible) {
                if (activity.dark) 0xffe38f02.toInt() else 0xfffc9f03.toInt()
            } else activity.ink)
            if (playing.isVisible) {
                val running = service?.player?.isPlaying == true
                spectrum.playing = running
                playing.contentDescription = activity.uiText(if (running) "Reproduciendo" else "En pausa")
            }
            if (changed) {
                cancel()
                fallback.setImageResource(item.kindIcon)
                image.disc = item.format.audio && !compact
                kind.setImageResource(item.kindIcon)
                details.text = info(item)
                image.setImageDrawable(null)
                if (view.isAttachedToWindow) load(item)
            }
        }
    }
}

internal val Transfer.downloading get() = stage == Stage.WAITING || stage == Stage.RUNNING
internal fun Transfer.publicTitle(context: Context) = if (privateDownload) context.uiText("Descarga privada") else title

internal class ProgressCard(
    private val activity: MainActivity,
    private val open: (Transfer) -> Unit,
    private val toggle: ((Transfer) -> Unit)? = null,
    private val hold: ((Transfer) -> Unit)? = null
) {
    private var task: Transfer? = null
    private var marked: Boolean? = null
    private val check = FrameLayout(activity).apply { isVisible = false }
    private val covers = TransferCovers(activity)
    private val titleView = activity.label("", if (toggle == null) 12 else 14, activity.ink,
        lines = if (toggle == null) 1 else 2)
    private val statusView = activity.label("", 12, activity.soft)
    private val amountView = activity.label("", 12, activity.soft).apply { maxEms = 13 }
    private val bar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
        progressTintList = ColorStateList.valueOf(yellow)
        indeterminateTintList = ColorStateList.valueOf(yellow)
        progressBackgroundTintList = ColorStateList.valueOf(activity.line)
    }
    private val action = activity.buttonIcon(R.drawable.ic_forward, "Ver descargas") {
        task?.let(if (marked != null) open else toggle ?: open)
    }.apply { pad(12, 12) }
    val view = with(activity) {
        // ListView installs its own row delegate. Expose checked state on the view itself.
        object : LinearLayout(activity) {
            override fun onInitializeAccessibilityNodeInfo(info: android.view.accessibility.AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(info)
                info.isCheckable = marked != null
                androidx.core.view.accessibility.AccessibilityNodeInfoCompat.wrap(info).isChecked = marked == true
            }
        }.apply {
            gravity = Gravity.CENTER_VERTICAL
            tag = this@ProgressCard
            minimumHeight = dp(96)
            put(check, 20, 20, left = 18)
            put(covers.view, 80, 80, left = 15, top = 8, right = 17, bottom = 8)
            put(column().apply {
                put(titleView)
                put(bar, full, 2, top = 8)
                put(row().apply {
                    put(statusView, 0, wrap, 1f)
                    put(amountView, wrap, wrap, left = 5)
                }, top = 7)
            }, 0, wrap, 1f)
            put(this@ProgressCard.action, 48, 48, right = 8)
            action { task?.let(open) }
            setOnLongClickListener { task?.let(hold ?: open); true }
        }
    }

    fun bind(item: Transfer, selected: Boolean? = null, behind: Transfer? = null) {
        covers.show(item, behind)
        if (marked != selected) {
            marked = selected
            // ListView manages isSelected for its focus row, independently of batch selection.
            view.isActivated = selected == true
            check.removeAllViews()
            check.isVisible = selected != null
            if (selected != null) check.place(activity.checkmark(selected))
            action.isVisible = selected == null
            val content = titleView.parent as LinearLayout
            content.setPadding(0, 0, if (selected != null) activity.dp(16) else 0, 0)
        }
        val last = task
        if (last === item) return
        task = item
        if (last == null || last.title != item.title || last.privateDownload != item.privateDownload)
            titleView.text = item.publicTitle(activity)
        val note = if (!item.privateDownload || item.error == "Esperando la red" ||
            item.error == "Esperando una red sin coste" || item.error.privatePauseNotice) item.error else ""
        val status = activity.uiText(when (item.stage) {
            Stage.RUNNING -> when {
                item.format.queuedPreference && item.sample == null -> "Verificando el formato…"
                item.progress < 0 -> "Descargando…"
                else -> "${item.progress}%"
            }
            Stage.WAITING -> note.ifBlank { "En espera" }
            Stage.PAUSED -> note.ifBlank { "En pausa" }
            Stage.ERROR -> if (item.privateDownload && !note.privatePauseNotice) "Error de descarga"
                else note.ifBlank { "Error" }
            Stage.DONE -> "Completo"
        })
        val sample = item.sample
        val speed = sample?.bytesPerSecond ?: 0
        val rate = if (item.stage == Stage.RUNNING && speed > 0) "${bytesText(speed)}/s" else status
        val downloaded = bytesText(sample?.downloadedBytes ?: 0)
        val total = sample?.totalBytes?.takeIf { it > 0 }?.let {
            (if (sample.estimated) "≈" else "") + bytesText(it)
        } ?: bytesText(item.format.bytes)
        val amount = if (item.stage == Stage.ERROR || note.isNotBlank()) "" else when {
            downloaded.isBlank() && item.stage == Stage.PAUSED && item.progress in 0..100 &&
                !item.privateDownload -> listOf("${item.progress}%", total).filter(String::isNotBlank).joinToString(" · ")
            downloaded.isBlank() -> total
            total.isBlank() -> downloaded
            else -> "$downloaded / $total"
        }
        if (last?.stage != item.stage)
            statusView.setTextColor(if (item.downloading) 0xff4d90ff.toInt() else activity.soft)
        statusView.maxLines = if (note.privatePauseNotice) 3 else 1
        statusView.text = rate
        amountView.isVisible = amount.isNotBlank()
        amountView.text = amount
        bar.isIndeterminate = item.progress < 0 && item.stage == Stage.RUNNING
        if (!bar.isIndeterminate) bar.progress = item.progress.coerceIn(0, 100)
        if (toggle != null && last?.stage != item.stage) {
            action.setImageResource(when {
                item.downloading -> R.drawable.ic_pause
                item.stage == Stage.ERROR -> R.drawable.ic_reload
                else -> R.drawable.ic_play
            })
            action.contentDescription = activity.uiText(when {
                item.downloading -> "Pausar"
                item.stage == Stage.ERROR -> "Reintentar"
                else -> "Continuar"
            })
        }
    }
}
