package org.snapseal.nativeapp

import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.ListView
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal suspend fun VaultEntry.thumbnail(pixels: Int) = task.storedThumbnail(pixels, ::open, ::seekable)

/** Construct visible rows only, and drop decrypted images when a row leaves the window. */
internal class VaultRows(
    private val owner: MainActivity,
    private val position: RowPosition,
    private val selected: Set<String>,
    private val toggle: (VaultEntry) -> Unit,
    private val open: (VaultEntry) -> Unit,
    private val more: ((VaultEntry) -> Unit)? = null,
    private val current: (() -> VaultEntry)? = null
) : BaseAdapter() {
    private var items = emptyList<VaultEntry>()
    private var sections = LibrarySections()
    private var active = false

    fun syncPlayback(playing: Boolean) {
        if (current == null || active == playing) return
        active = playing
        for (i in 0 until view.childCount) (view.getChildAt(i).tag as? EntryRow)?.showSpectrum()
    }
    val view = ListView(owner).apply {
        divider = null
        adapter = this@VaultRows
        setRecyclerListener { (it.tag as? EntryRow)?.release() }
        setOnScrollListener(object : AbsListView.OnScrollListener {
            override fun onScroll(view: AbsListView, first: Int, visible: Int, total: Int) {
                if (visible > 0) {
                    position.first = first
                    position.top = view.getChildAt(0)?.top ?: 0
                }
            }

            override fun onScrollStateChanged(view: AbsListView, state: Int) = Unit
        })
    }

    fun update(rows: List<VaultEntry>, reset: Boolean = false, sections: LibrarySections = LibrarySections()) {
        this.sections = sections
        val end = rows.lastIndex + sections.headers.size
        val first = if (reset) 0 else position.first.coerceIn(0, end.coerceAtLeast(0))
        val offset = if (reset) 0 else position.top
        items = rows
        notifyDataSetChanged()
        view.isFastScrollEnabled = rows.size >= 100
        if (rows.isNotEmpty()) view.setSelectionFromTop(first, offset)
    }

    override fun getCount() = items.size + sections.headers.size
    override fun getViewTypeCount() = 2
    override fun areAllItemsEnabled() = false
    override fun isEnabled(position: Int) = sections.at(position) == null
    override fun getItemViewType(position: Int) = if (isEnabled(position)) 0 else 1
    override fun getItem(position: Int): Any = sections.at(position) ?: items[sections.itemAt(position)]
    override fun getItemId(position: Int) = position.toLong()
    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
        sections.at(position)?.let { heading ->
            val label = convertView as? android.widget.TextView ?: owner.label("", 14, 0xffb9b9b9.toInt()).apply {
                setPadding(owner.dp(16), owner.dp(20), owner.dp(16), owner.dp(8))
                isAccessibilityHeading = true
            }
            label.text = owner.uiText(heading.name)
            return label
        }
        val row = convertView?.tag as? EntryRow ?: EntryRow()
        row.bind(items[sections.itemAt(position)])
        return row.view
    }

    private inner class EntryRow : View.OnAttachStateChangeListener {
        private val muted = 0xffb9b9b9.toInt()
        private val coverSize = if (current != null) 48 else 80
        private val titleView = owner.label("", 14, Color.WHITE, current == null, 2)
        private val subtitle = owner.label("", 12, muted)
        private val icon = owner.icon(R.drawable.ic_video, muted)
        private val fallback = owner.icon(R.drawable.ic_video, muted)
        private val thumbnail = LibraryArtwork(owner).apply { privateView = true }
        private val playing = if (current == null) null else FrameLayout(owner).apply {
            setBackgroundColor(0x33000000)
            place(LyricSpectrum(owner).apply { isVisible = true }, 18, 18)
        }
        private var bound: VaultEntry? = null
        private var decode: Job? = null
        private val check = FrameLayout(owner)
        private val options = owner.buttonIcon(R.drawable.ic_more, "Más opciones", muted) {
            val entry = bound ?: return@buttonIcon
            more?.invoke(entry) ?: toggle(entry)
        }
        val view = with(owner) {
            row().apply {
                tag = this@EntryRow
                minimumHeight = dp(coverSize + 16)
                if (more == null && current == null) put(check, 20, 20, left = 16)
                put(FrameLayout(owner).apply {
                    background = shape(0xff2b2b2b.toInt(), if (current == null) 8 else 4)
                    clipToOutline = true
                    place(fallback, 32, 32)
                    place(thumbnail)
                    playing?.let { place(it) }
                }, coverSize, coverSize, left = 16, top = 8, bottom = 8)
                put(column().apply {
                    put(titleView)
                    if (current == null) put(row().apply {
                        put(icon, 16, 16)
                        put(subtitle, wrap, wrap, left = 4)
                    }, top = 4)
                }, 0, wrap, 1f, left = 16, right = 8)
                if (more != null) put(options, 44, 44, right = 8)
                action { bound?.let(open) }
                if (current == null) setOnLongClickListener { bound?.let(toggle); true }
                addOnAttachStateChangeListener(this@EntryRow)
            }
        }

        fun bind(entry: VaultEntry) {
            val item = entry.task
            if (bound !== entry) {
                release()
                bound = entry
                titleView.text = item.title
                options.contentDescription = owner.uiFormat("Opciones de {0}", item.title)
                icon.setImageResource(item.kindIcon)
                fallback.setImageResource(item.kindIcon)
                thumbnail.disc = item.format.audio
                if (current == null) subtitle.text = details(item, "")
            }
            view.isSelected = if (current != null) entry === current.invoke() else item.id in selected
            if (current != null) {
                titleView.setTextColor(if (view.isSelected) yellow else Color.WHITE)
                showSpectrum()
            } else if (more == null) {
                check.removeAllViews()
                check.place(owner.checkmark(view.isSelected), 18, 18, Gravity.CENTER)
            }
            if (view.isAttachedToWindow) load()
        }

        fun showSpectrum() {
            playing?.isVisible = active && bound === current?.invoke()
        }

        private fun details(item: Transfer, duration: String) =
            listOf(duration.ifBlank { item.extension.uppercase() }, bytesText(item.size))
                .filter { it.isNotBlank() }.joinToString("  ·  ")

        private fun load() {
            if (decode != null) return
            val entry = bound ?: return
            decode = owner.lifecycleScope.launch {
                try {
                    val info = entry.thumbnail(owner.dp(coverSize))
                    if (bound === entry && view.isAttachedToWindow) {
                        thumbnail.setImageBitmap(info.image)
                        if (current == null) subtitle.text = details(entry.task, info.duration)
                    }
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    // An unsupported codec still allows recovery of the encrypted file.
                }
            }
        }

        fun release() {
            decode?.cancel()
            decode = null
            thumbnail.setImageDrawable(null)
        }

        override fun onViewAttachedToWindow(v: View) = load()
        override fun onViewDetachedFromWindow(v: View) = release()
    }
}
