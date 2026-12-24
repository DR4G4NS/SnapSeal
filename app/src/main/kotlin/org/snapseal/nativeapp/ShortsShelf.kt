package org.snapseal.nativeapp

import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView

/** The All tab receives this list in the ordinary search response. It never
 * requests the dedicated Shorts page until the user asks for another page. */
internal fun MainActivity.shortsShelfRow(query: String, items: List<Clip>): View {
    val clips = items.filterNot { it.playlist || it.live }.distinctBy { it.shortKey() }.take(24)
    return shelfContent(clips, { position ->
        val continuation = if (query.isBlank()) null else ShortsContinuation(query = query, from = 0)
        playback.openShorts(clips, position, continuation)
    }, { choose(it.url, itemIndex = it.itemIndex) }, { onlineMenu(it, clips) })
}

internal fun MainActivity.shelfContent(
    items: List<Clip>, play: (Int) -> Unit, download: (Clip) -> Unit, menu: (Clip) -> Unit
): View {
    val strip = row()
    val scroller = HorizontalScrollView(this).apply {
        isHorizontalScrollBarEnabled = false
        clipToPadding = false
        pad(16, 8)
        addView(strip, wrap, wrap)
    }
    // Reserve each position so the row has a stable scroll range. Only keep
    // controls for the viewport and one extra card on each side.
    val targets = items.indices.map { position ->
        FrameLayout(this).also { strip.put(it, 120, wrap, left = if (position == 0) 0 else 8) }
    }
    fun card(index: Int): View {
        val clip = items[index]
        return column().apply {
            put(art(clip, 4).apply { scaleType = ImageView.ScaleType.CENTER_CROP }, 120, 180)
            put(label(clip.title, 14, ink, lines = 2).apply { setLines(2) }, top = 4)
            put(row().apply {
                put(label(displayViews(clip.views).ifBlank { clip.author }, 12, soft), 0, full, 1f)
                put(buttonIcon(R.drawable.ic_download, uiFormat("Descargar {0}", clip.title)) {
                    download(clip)
                }.apply { pad(8, 8) }, 40, 40)
            }, full, 40)
            action { play(index) }
            setOnLongClickListener { menu(clip); true }
        }
    }
    var window = IntRange.EMPTY
    fun render(x: Int, width: Int) {
        val step = dp(120) + dp(8)
        val first = (x / step - 1).coerceAtLeast(0)
        val last = ((x + width + step - 1) / step + 1).coerceAtMost(targets.lastIndex)
        val range = first..last
        if (window == range) return
        for (position in window) if (position !in range) targets[position].removeAllViews()
        for (position in range) if (position !in window) targets[position].place(card(position), full, wrap)
        window = range
    }
    render(0, dp(resources.configuration.screenWidthDp))
    scroller.setOnScrollChangeListener { _, x, _, _, _ -> render(x, scroller.width) }
    scroller.addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
        if (right - left != oldRight - oldLeft) render(scroller.scrollX, right - left)
    }
    return column().apply {
        put(uiLabel("Shorts", 16, ink, true), left = 16, top = 16, right = 16, bottom = 8)
        put(scroller)
    }
}
