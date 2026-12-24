package org.snapseal.nativeapp

import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.ListView

/** A saved queue is viewable offline. Only pressing Play or selecting a row
 * binds the session and resolves the requested public page again. */
internal fun MainActivity.savedMusicSheet(saved: SavedMusic, play: (Int) -> Unit, forget: () -> Unit) {
    val numberFormat = java.text.NumberFormat.getIntegerInstance(resources.configuration.locales[0])
    val panel = FrameLayout(this).apply {
        setBackgroundColor(0x66000000)
        setOnClickListener { pop() }
    }
    class Row {
        private val number = label("", 12, soft).apply { gravity = Gravity.CENTER }
        private val name = label("", 14, ink, lines = 2)
        private val duration = label("", 12, soft)
        val view = row().apply {
            tag = this@Row
            minimumHeight = dp(58)
            put(number, 42, 42)
            put(name, 0, wrap, 1f, top = 8, bottom = 8)
            put(duration, wrap, wrap, left = 12, right = 16)
        }
        fun bind(position: Int) {
            val active = position == saved.selected
            val clip = saved.clips[position]
            number.text = numberFormat.format(position + 1)
            name.text = clip.title
            name.setTypeface(null, if (active) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
            duration.text = if (active && saved.positionMs > 0) saved.positionMs.playerTime()
                else durationText(clip.seconds)
            view.setBackgroundColor(if (active) getColor(R.color.highlight) else 0)
        }
    }
    val list = ListView(this).apply {
        divider = null
        adapter = object : BaseAdapter() {
            override fun getCount() = saved.clips.size
            override fun getItem(position: Int) = saved.clips[position]
            override fun getItemId(position: Int) = position.toLong()
            override fun getView(position: Int, recycled: View?, parent: ViewGroup): View {
                val row = recycled?.tag as? Row ?: Row()
                row.bind(position)
                return row.view
            }
        }
        setSelection(saved.selected)
        setOnItemClickListener { _, _, position, _ -> pop(); play(position) }
    }
    val content = column().apply {
        isClickable = true
        gravity = Gravity.CENTER_HORIZONTAL
        background = shape(page, 0).apply {
            val radius = dp(14).toFloat()
            cornerRadii = floatArrayOf(radius, radius, radius, radius, 0f, 0f, 0f, 0f)
        }
        put(View(this@savedMusicSheet).apply { background = shape(line, 2) }, 48, 4, top = 10, bottom = 8)
        put(row().apply {
            val title = getString(R.string.player_queue_count, saved.selected + 1, saved.clips.size)
            put(label(title, 17, ink, true), 0, full, 1f, left = 16)
            put(buttonIcon(R.drawable.ic_trash, "Descartar cola") {
                pop()
                forget()
            }, 44, 44)
            put(buttonIcon(R.drawable.ic_close, "Cerrar") { pop() }, 44, 44, right = 4)
        }, full, 52)
        put(list, full, 0, 1f)
        put(pill("Reanudar cola") { pop(); play(saved.selected) },
            full, 44, left = 16, top = 8, right = 16, bottom = 14)
    }
    panel.place(content, full, (resources.configuration.screenHeightDp * .78f).toInt(), Gravity.BOTTOM)
    push(panel)
}
