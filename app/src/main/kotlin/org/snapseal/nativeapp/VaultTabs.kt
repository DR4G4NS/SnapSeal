package org.snapseal.nativeapp

import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.FrameLayout
import androidx.core.view.isVisible
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import androidx.viewpager.widget.PagerAdapter
import androidx.viewpager.widget.ViewPager

/** The same 1/2/3 identifiers are used in the Downloads menu and private library. */
internal class VaultTabs(
    private val owner: MainActivity,
    start: Int,
    private val pageFor: (Int) -> View,
    private val changed: (Int) -> Unit
) {
    private val strip = owner.row()
    private val pager = ViewPager(owner)
    private val names = listOf("Vídeo", "Música", "Foto")
    private var counts = emptyList<Int>()
    val kind get() = pager.currentItem + 1
    val view = owner.column().apply {
        put(strip, full, 40)
        put(pager, full, 0, 1f)
    }

    init {
        pager.adapter = object : PagerAdapter() {
            override fun getCount() = names.size
            override fun isViewFromObject(view: View, other: Any) = view === other
            override fun instantiateItem(container: ViewGroup, position: Int): Any {
                val page = pageFor(position + 1)
                container.addView(page)
                return page
            }
            override fun destroyItem(container: ViewGroup, position: Int, item: Any) {
                container.removeView(item as View)
            }

            override fun setPrimaryItem(container: ViewGroup, position: Int, item: Any) {
                for (i in 0 until container.childCount) {
                    val child = container.getChildAt(i)
                    child.importantForAccessibility = if (child === item) View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
                        else View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                }
            }
        }
        pager.setCurrentItem(start.coerceIn(1, names.size) - 1, false)
        pager.addOnPageChangeListener(object : ViewPager.SimpleOnPageChangeListener() {
            override fun onPageSelected(position: Int) {
                render()
                changed(position + 1)
            }
        })
    }

    fun update(totals: List<Int>) {
        if (totals == counts) return
        counts = totals
        render()
    }

    private fun render() = with(owner) {
        strip.removeAllViews()
        names.forEachIndexed { index, name ->
            val current = index == pager.currentItem
            val tint = if (current) yellow else 0xffb9b9b9.toInt()
            val count = counts.getOrNull(index) ?: 0
            strip.put(column().apply {
                gravity = Gravity.CENTER_HORIZONTAL
                isSelected = current
                put(row().apply {
                    gravity = Gravity.CENTER
                    put(uiLabel(name, 14, tint, true), wrap, full)
                    if (count > 0) put(label(count.toString(), 12, tint), wrap, full, left = 5)
                }, full, 0, 1f)
                put(View(owner).apply { if (current) background = shape(yellow, 2) }, 32, 3)
                action { pager.setCurrentItem(index, true) }
            }, 0, full, 1f)
        }
    }
}

/** Keep the scroll position listener of each adapter intact. */
internal fun MainActivity.vaultList(list: AbsListView, reload: (() -> Unit)? = null): FrameLayout {
    val root = FrameLayout(this)
    if (reload == null) root.place(list)
    else root.place(SwipeRefreshLayout(this).apply {
        list.setPadding(list.paddingLeft, list.paddingTop, list.paddingRight, dp(94))
        list.clipToPadding = false
        addView(list, full, full)
        setColorSchemeColors(yellow)
        setOnRefreshListener { isRefreshing = false; reload() }
    })
    val up = buttonIcon(R.drawable.lib_top, "Volver al principio", Color.WHITE) { list.setSelection(0) }.apply {
        background = shape(0xff363636.toInt(), 24)
        elevation = dp(3).toFloat()
        isVisible = false
    }
    val listener = android.view.ViewTreeObserver.OnScrollChangedListener {
        up.isVisible = list.firstVisiblePosition > 7
    }
    list.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) {
            v.viewTreeObserver.addOnScrollChangedListener(listener)
            v.post { listener.onScrollChanged() }
        }

        override fun onViewDetachedFromWindow(v: View) {
            if (v.viewTreeObserver.isAlive) v.viewTreeObserver.removeOnScrollChangedListener(listener)
        }
    })
    root.place(up, 44, 44, Gravity.END or Gravity.BOTTOM, 16, if (reload == null) 28 else 94)
    return root
}
