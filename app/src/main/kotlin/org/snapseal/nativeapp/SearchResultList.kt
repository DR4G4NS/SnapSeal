package org.snapseal.nativeapp

import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.ListView
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner

/**
 * A row holds data and its renderer, never a permanently attached cover. Keep the existing
 * controls and gestures, including horizontal scroll position on the two optional shelves.
 */
internal class SearchResultList(
    private val activity: MainActivity, private val batch: () -> List<Clip>
) : BaseAdapter() {
    private enum class Video { FEED, COMPACT }

    private class Entry(
        val index: Int, val item: Any, val shelf: Boolean, val video: Video?, val create: () -> View
    ) {
        var savedShelf: View? = null
    }

    private val entries = ArrayList<Entry>()
    // Detached neighbours allow short reverse scrolls without rebuilding the same cards.
    // Their artwork and playback observers are released by onDetachedFromWindow.
    private val neighbours = LinkedHashMap<Entry, View>()
    private var scrollingByTouch = false
    private var pendingAdvance: Runnable? = null
    private var removeWatch: (() -> Unit)? = null
    private val visibleArea = Rect()
    val footer = activity.column()
    val list = ListView(activity).apply {
        divider = null
        isVerticalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        setItemsCanFocus(true)
        addFooterView(footer, null, false)
        adapter = this@SearchResultList
        setRecyclerListener { if (it is FrameLayout) release(it) }
        addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = Unit
            override fun onViewDetachedFromWindow(v: View) {
                stopAdvance()
                visibilityLost?.invoke()
            }
        })
    }

    fun add(item: Any, shelf: Boolean = false, create: () -> View) {
        entries.add(Entry(entries.size, item, shelf, null, create))
    }

    fun addVideo(clip: Clip, large: Boolean) {
        val type = if (large) Video.FEED else Video.COMPACT
        entries.add(Entry(entries.size, clip, false, type) {
            val card = if (large) FeedVideoCard(activity, batch) else CompactVideoCard(activity, batch)
            card.bind(clip)
            card.view.apply { tag = card }
        })
    }

    fun reset() {
        stopAdvance()
        val replacing = entries.isNotEmpty()
        entries.clear()
        neighbours.clear()
        footer.removeAllViews()
        // A detached ListView remembers its old first row and can restore it after an
        // immediate fetch. Drop that anchor on a new query, never on a page append.
        if (replacing) list.adapter = this
        list.setSelectionFromTop(0, 0)
    }

    override fun getCount() = entries.size
    override fun getItem(position: Int) = entries[position].item
    override fun getItemId(position: Int) = position.toLong()

    private fun release(holder: FrameLayout) {
        val old = holder.tag as? Entry ?: return
        holder.tag = null
        val child = holder.getChildAt(0) ?: return
        holder.removeAllViewsInLayout()
        // An old row may enter the recycle bin after its whole query has been replaced.
        if (entries.getOrNull(old.index) !== old) return
        if (old.shelf) old.savedShelf = child else {
            neighbours[old] = child
            if (neighbours.size > 8) neighbours.remove(neighbours.keys.first())
        }
    }

    private fun obtain(entry: Entry): View {
        entry.savedShelf?.let { entry.savedShelf = null; return it }
        neighbours.remove(entry)?.let { return it }
        if (entry.video != null) {
            // The child has been detached, so its position observer and artwork job have
            // already stopped. Rebind only compatible controls, preserving other row types.
            val old = neighbours.keys.firstOrNull { it.video == entry.video }
            if (old != null) {
                val recycled = neighbours.remove(old)!!
                (recycled.tag as SearchVideoCard).bind(entry.item as Clip)
                return recycled
            }
        }
        return entry.create()
    }

    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
        val holder = convertView as? FrameLayout ?: FrameLayout(activity)
        val entry = entries[position]
        if (holder.tag !== entry) {
            release(holder)
            val child = obtain(entry)
            holder.tag = entry
            holder.addView(child, full, wrap)
        }
        return holder
    }

    fun scrollToTop() {
        stopAdvance()
        // Avoid traversing hundreds of pages when the list is far from its start.
        if (list.firstVisiblePosition > list.childCount * 4) list.setSelectionFromTop(0, 0)
        else list.smoothScrollToPositionFromTop(0, 0, 260)
    }

    fun stopAdvance() {
        scrollingByTouch = false
        pendingAdvance?.let { list.removeCallbacks(it) }
        pendingAdvance = null
    }

    private fun nearEnd() = entries.isNotEmpty() && list.lastVisiblePosition >= entries.lastIndex - 2

    fun userVisible() = activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
        list.hasWindowFocus() && activity.canFinishAction(list) &&
        list.getLocalVisibleRect(visibleArea) && visibleArea.width() >= list.width * 9 / 10

    private var visibilityLost: (() -> Unit)? = null

    // Home keeps adjacent tabs attached. Observe drawing only during an automatic fetch
    // to notice a pager swipe or an overlay even when the activity remains resumed.
    fun watchVisibility(onLost: () -> Unit) {
        stopWatching()
        val tree = list.viewTreeObserver
        visibilityLost = onLost
        val observer = object : DefaultLifecycleObserver, ViewTreeObserver.OnPreDrawListener {
            override fun onPause(owner: LifecycleOwner) = onLost()
            override fun onPreDraw(): Boolean {
                if (visibilityLost === onLost && !userVisible()) onLost()
                return true
            }
        }
        removeWatch = {
            if (tree.isAlive) tree.removeOnPreDrawListener(observer)
            activity.lifecycle.removeObserver(observer)
        }
        activity.lifecycle.addObserver(observer)
        tree.addOnPreDrawListener(observer)
    }

    fun stopWatching() {
        visibilityLost = null
        removeWatch?.invoke()
        removeWatch = null
    }

    fun observeScroll(onNearEnd: () -> Unit, update: (showTop: Boolean, collapse: Boolean) -> Unit) {
        val threshold = activity.dp(36)
        list.setOnScrollListener(object : AbsListView.OnScrollListener {
            private var previous = 0
            private var top = 0
            override fun onScrollStateChanged(view: AbsListView, state: Int) {
                when (state) {
                    AbsListView.OnScrollListener.SCROLL_STATE_TOUCH_SCROLL -> scrollingByTouch = true
                    AbsListView.OnScrollListener.SCROLL_STATE_IDLE -> scrollingByTouch = false
                }
            }

            override fun onScroll(view: AbsListView, first: Int, visible: Int, total: Int) {
                if (visible == 0 || view.height == 0) return
                val start = view.getChildAt(0)?.top ?: return
                val end = view.getChildAt(visible - 1)?.bottom ?: return
                val movingDown = first > previous || first == previous && start < top
                // ListView scrollY stays zero. Estimate distance from visible rows only, including
                // partially visible rows, without measuring unbound cards.
                val distance = first.toLong() * (end - start) / visible - start
                val advancing = movingDown && distance > threshold
                update(distance > view.height * 2L, advancing)
                if (scrollingByTouch && advancing && nearEnd() && pendingAdvance == null) {
                    // Consume the gesture, including its fling, before posting. Never edit the
                    // adapter from a layout pass or auto-fill a short page on first render.
                    scrollingByTouch = false
                    val advance = Runnable {
                        pendingAdvance = null
                        if (nearEnd()) onNearEnd()
                    }
                    pendingAdvance = advance
                    list.post(advance)
                }
                previous = first
                top = start
            }
        })
    }
}
