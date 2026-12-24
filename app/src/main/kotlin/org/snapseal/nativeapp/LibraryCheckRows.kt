package org.snapseal.nativeapp

import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.ListView
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal class RowPosition(var first: Int = 0, var top: Int = 0)

/** Recycle a single screen of text rows. Private names and artwork never enter public caches. */
internal class LibraryCheckRows<T>(
    private val activity: MainActivity,
    private val privateView: Boolean,
    private val compact: Boolean = false,
    private val saved: RowPosition = RowPosition(),
    private val task: (T) -> Transfer,
    private val checked: (T) -> Boolean,
    private val toggle: (T) -> Unit,
    private val open: (T) -> Unit = toggle,
    private val thumbnail: (suspend (T, Int) -> StoredThumbnail)? = null,
    private val preview: ((T) -> Unit)? = null
) : BaseAdapter() {
    private var items: List<T> = emptyList()

    val list = ListView(activity).apply {
        divider = null
        adapter = this@LibraryCheckRows
        setRecyclerListener { (it.tag as? CheckRow)?.release() }
        setOnScrollListener(object : AbsListView.OnScrollListener {
            override fun onScroll(view: AbsListView, first: Int, visible: Int, total: Int) {
                if (visible > 0) {
                    saved.first = first
                    saved.top = view.getChildAt(0)?.top ?: 0
                }
            }
            override fun onScrollStateChanged(view: AbsListView, state: Int) = Unit
        })
    }

    fun update(rows: List<T>, reset: Boolean = false) {
        val first = if (reset) 0 else saved.first.coerceIn(0, rows.lastIndex.coerceAtLeast(0))
        val offset = if (reset) 0 else saved.top
        items = rows
        notifyDataSetChanged()
        list.isFastScrollEnabled = rows.size >= 100
        if (rows.isNotEmpty()) list.setSelectionFromTop(first, offset)
    }

    fun refreshChecks() {
        for (i in 0 until list.childCount) {
            val row = list.getChildAt(i).tag as? CheckRow ?: continue
            val item = items.getOrNull(list.firstVisiblePosition + i) ?: continue
            row.check(checked(item))
        }
    }

    override fun getCount() = items.size
    override fun getItem(position: Int) = items[position]
    override fun getItemId(position: Int) = position.toLong()
    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
        val row = convertView?.tag as? CheckRow ?: CheckRow(activity, privateView, compact)
        val entry = items[position]
        val read = thumbnail
        val artwork: (suspend (Int) -> StoredThumbnail)? = if (read == null) null else { pixels -> read(entry, pixels) }
        row.bind(task(entry), checked(entry), { toggle(entry) }, { open(entry) }, artwork,
            preview?.let { action -> { action(entry) } })
        return row.view
    }
}

private class CheckRow(
    private val activity: MainActivity, private val privateView: Boolean, private val compact: Boolean
) : View.OnAttachStateChangeListener {
    private val muted = if (privateView) 0xffb9b9b9.toInt() else activity.soft
    private val name = activity.label("", 14, if (privateView) Color.WHITE else activity.ink, lines = 2)
    private val info = activity.label("", 12, muted)
    private val icon = activity.icon(R.drawable.ic_video, if (privateView && !compact) yellow else muted)
    private var bound: Transfer? = null
    private var read: (suspend (Int) -> StoredThumbnail)? = null
    private var preview: (() -> Unit)? = null
    private var loading: Job? = null
    private val image = LibraryArtwork(activity).also { it.privateView = privateView }
    private val kind = activity.icon(R.drawable.ic_video, muted)
    private val cover = FrameLayout(activity)
    private var switch: (() -> Unit)? = null
    private var show: (() -> Unit)? = null
    private val mark = activity.buttonIcon(R.drawable.lib_select, "Seleccionar", muted) { switch?.invoke() }
    val view = with(activity) {
        row().apply {
            tag = this@CheckRow
            minimumHeight = dp(if (compact) 64 else 96)
            val leading = !privateView && !compact
            if (leading) put(mark.apply { pad(14, 14) }, 48, 48, left = 2, right = 2)
            if (compact) put(icon, 32, 32, left = 16) else put(cover.apply {
                background = shape(if (privateView) 0xff2b2b2b.toInt() else surface, 8)
                clipToOutline = true
                place(icon, 32, 32)
                place(image)
                if (leading) {
                    contentDescription = uiText("Vista previa")
                    action { (preview ?: show)?.invoke() }
                }
            }, 80, 80, left = if (leading) 0 else 16, top = 8, bottom = 8)
            put(column().apply {
                put(name)
                if (!compact) put(row().apply {
                    put(kind, 16, 16)
                    put(info, 0, wrap, 1f, left = 4)
                }, top = 4)
            }, 0, wrap, 1f, left = 16, right = 8)
            if (!leading) put(mark, 48, 48, right = 6)
            addOnAttachStateChangeListener(this@CheckRow)
            action { show?.invoke() }
            setOnLongClickListener { switch?.invoke(); true }
        }
    }

    private fun describe(item: Transfer, duration: String = "") {
        info.text = listOf(duration.ifBlank { item.extension.uppercase() }, bytesText(item.size))
            .filter { it.isNotBlank() }.joinToString("  ·  ")
    }

    private fun load() {
        if (loading != null || compact) return
        val item = bound ?: return
        val decode = read ?: return
        loading = activity.lifecycleScope.launch {
            try {
                val result = decode(activity.dp(80))
                if (view.isAttachedToWindow && bound == item) {
                    image.setImageBitmap(result.image)
                    describe(item, result.duration)
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                // An unavailable codec must not hide the file or block Restore.
            }
        }
    }

    override fun onViewAttachedToWindow(v: View) = load()
    override fun onViewDetachedFromWindow(v: View) {
        loading?.cancel()
        loading = null
        image.setImageDrawable(null)
    }

    fun release() {
        onViewDetachedFromWindow(view)
        bound = null
        read = null
        switch = null
        show = null
        preview = null
    }

    fun bind(
        item: Transfer, selected: Boolean, toggle: () -> Unit, open: () -> Unit,
        artwork: (suspend (Int) -> StoredThumbnail)?, inspect: (() -> Unit)?
    ) {
        if (bound != item) {
            release()
            bound = item
            name.text = item.title
            icon.setImageResource(item.kindIcon)
            kind.setImageResource(item.kindIcon)
            if (!compact) describe(item)
        }
        switch = toggle
        show = open
        preview = inspect
        read = artwork
        if (view.isAttachedToWindow) load()
        check(selected)
    }

    fun check(selected: Boolean) {
        mark.setImageResource(if (selected) R.drawable.ic_check else R.drawable.lib_select)
        mark.setColorFilter(if (selected) yellow else muted)
        mark.contentDescription = activity.uiText(if (selected) "Quitar selección" else "Seleccionar")
        view.isSelected = selected
        view.isActivated = selected
    }
}
