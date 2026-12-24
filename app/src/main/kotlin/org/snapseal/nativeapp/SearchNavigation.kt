package org.snapseal.nativeapp

import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import androidx.core.view.doOnLayout
import kotlin.math.max

/** General search, collections and site-specific destinations share the submitted query. */
internal fun MainActivity.searchTabs(
    filters: QueryFilters, query: String, submit: (QueryFilters) -> Unit
): View {
    val categories = listOf("Todos", "Listas", "Google", "Instagram", "TikTok", "Facebook", "Canales",
        "Música", "SoundCloud")
    val active = filters.searchTab.position
    val strip = row()
    val scroller = HorizontalScrollView(this).apply {
        isHorizontalScrollBarEnabled = false
        addView(strip, wrap, full)
    }
    strip.gap(16)
    categories.forEachIndexed { index, title ->
        val selected = index == active
        val tab = uiLabel(title, 14, if (selected) page else ink).apply {
            gravity = Gravity.CENTER
            isSelected = selected
            background = shape(if (selected) ink else surface, 8)
            pad(8)
            action {
                val q = android.net.Uri.encode(query)
                when (index) {
                    0 -> submit(QueryFilters(Category.ALL))
                    1 -> submit(QueryFilters(Category.PLAYLIST))
                    2 -> browser("https://www.google.com/search?q=$q")
                    3 -> browser("https://www.instagram.com/explore/search/keyword/?q=$q")
                    4 -> browser("https://www.tiktok.com/search?q=$q")
                    5 -> browser("https://m.facebook.com/search/videos/?q=$q")
                    6 -> submit(QueryFilters(Category.CHANNEL))
                    7 -> submit(QueryFilters(Category.MUSIC))
                    else -> submit(QueryFilters(Category.MUSIC, provider = SearchProvider.SOUNDCLOUD))
                }
            }
        }
        strip.put(tab, wrap, 32, right = 8)
        if (selected) tab.doOnLayout { scroller.scrollTo(tab.left + (tab.width - scroller.width) / 2, 0) }
    }
    strip.gap(8)
    return scroller
}

/** The dropdown is a layer inside the activity, so its edges follow the current window insets. */
internal fun MainActivity.searchFilter(anchor: View, title: String, names: List<String>, index: Int,
                                       applyValue: (Int) -> Unit) {
    val overlay = FrameLayout(this).apply {
        setBackgroundColor(Color.TRANSPARENT)
        setOnClickListener { pop() }
    }
    val options = column().apply {
        background = shape(page, 8, line)
        elevation = dp(5).toFloat()
        accessibilityPaneTitle = uiText(title)
        names.forEachIndexed { position, name ->
            put(row().apply {
                isSelected = position == index
                put(uiLabel(name, 16, lines = 2).apply { minWidth = dp(128) }, 0, wrap, 1f, left = 16)
                if (isSelected) put(icon(R.drawable.ic_check, 0xfffa5a54.toInt()), 20, 20, left = 8, right = 16)
                else gap(16)
                action { pop(); applyValue(position) }
            }, full, 50)
        }
    }
    val menu = scroll(options).apply {
        background = shape(page, 8)
        elevation = dp(5).toFloat()
        clipToOutline = true
    }
    overlay.place(menu, 205, wrap, Gravity.TOP or Gravity.START)
    push(overlay)
    overlay.doOnLayout {
        val location = IntArray(2)
        val origin = IntArray(2)
        overlay.getLocationInWindow(origin)
        anchor.getLocationInWindow(location)
        val x = location[0] - origin[0]
        val y = location[1] - origin[1]
        val preferredWidth = (dp(205) * resources.configuration.fontScale.coerceAtLeast(1f)).toInt()
        val width = preferredWidth.coerceAtMost(overlay.width - dp(12)).coerceAtLeast(1)
        val left = if (x + width > overlay.width) x + anchor.width - width else x
        val below = y + anchor.height + 1
        val above = y - 1
        val height = dp(50 * names.size)
        val upward = below + height > overlay.height && above > overlay.height - below
        val available = if (upward) above else overlay.height - below
        val shownHeight = height.coerceAtMost(max(dp(48), available - dp(6)))
        val top = if (upward) above - shownHeight else below
        menu.layoutParams = FrameLayout.LayoutParams(width, shownHeight, Gravity.TOP or Gravity.START).apply {
            leftMargin = left.coerceIn(0, max(0, overlay.width - width))
            topMargin = top.coerceIn(0, max(0, overlay.height - shownHeight))
        }
    }
}
