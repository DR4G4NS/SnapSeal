package org.snapseal.nativeapp

import android.content.res.ColorStateList
import android.view.Gravity
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.Switch

/** Per-item settings use only the tracks actually advertised by this source. */
internal fun MainActivity.videoLanguages(
    media: Media, initialAudio: AudioTrack?, initialText: Subtitle?, change: (AudioTrack?, Subtitle?) -> Unit
) {
    val subtitles = media.subtitles
    val tracks = media.tracks
    if (subtitles.isEmpty() && tracks.isEmpty()) return
    var audio = initialAudio?.takeIf { it in tracks }
    var caption = initialText?.takeIf { it in subtitles }
        ?: subtitles.preferredCaption(prefs.getString("subtitleLanguage", null))
        ?: subtitles.preferredCaption(uiLanguage)
        ?: subtitles.firstOrNull()
    var enabled = initialText != null && caption != null
    val selectors = column()
    val subtitleRow = column()
    val audioRow = column()

    fun <T> cards(host: LinearLayout, title: String, rows: List<T>, selected: T,
                  display: (T) -> String, type: (T) -> String, set: (T) -> Unit) {
        host.removeAllViews()
        val items = row().apply { pad(16) }
        val sorted = listOf(selected) + rows.filterNot { it == selected }
        // Keep a short row for sources with hundreds of auto-translated captions.
        val first = sorted.take(5)
        first.forEach { choice ->
            val on = choice == selected
            items.put(column().apply {
                isSelected = on
                background = shape(if (on) getColor(R.color.highlight) else page, 8, if (on) yellow else line)
                setPadding(dp(8), dp(14), dp(8), dp(8))
                put(checkmark(on), 20, 20)
                put(label(display(choice), 14, ink, on, 4).apply { gravity = Gravity.TOP }, full, 0, 1f, top = 8)
                put(label(type(choice), 12, soft))
                action { set(choice) }
            }, 128, 162, right = 8)
        }
        if (rows.size > first.size) {
            fun showAll() {
                val names = rows.map { listOf(display(it), type(it)).filter(String::isNotBlank).joinToString(" · ") }
                choices(title, names, rows.indexOf(selected)) { set(rows[it]) }
            }
            items.put(column().apply {
                background = shape(page, 8, line)
                setPadding(dp(8), dp(14), dp(8), dp(8))
                put(icon(R.drawable.ic_more, soft), 20, 20)
                put(uiLabel("Todos los idiomas", 14, lines = 4).apply { gravity = Gravity.TOP }, full, 0, 1f, top = 8)
                put(uiLabel("Seleccionar", 12).apply {
                    gravity = Gravity.CENTER
                    background = shape(surface, 16)
                    pad(12)
                }, wrap, 28)
                action(::showAll)
            }, 128, 162)
            host.put(row().apply {
                gravity = Gravity.END or Gravity.CENTER_VERTICAL
                put(uiLabel("Todos los idiomas", 13, soft, true), wrap, wrap)
                put(icon(R.drawable.ic_more, soft), 20, 20, left = 6, right = 16)
                action(::showAll)
            }, full, 42)
        }
        host.put(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(items, wrap, wrap)
        }, full, 162, bottom = 8)
    }

    fun renderText() {
        subtitleRow.visibility = if (enabled) View.VISIBLE else View.GONE
        if (!enabled) return
        cards(subtitleRow, "Subtítulos", subtitles, caption ?: return,
            { trackTitle(it.language, it.label) },
            { if (it.auto) uiText("Automáticos") else it.language }) {
                caption = it
                renderText()
            }
    }
    fun renderAudio() {
        if (tracks.isEmpty()) return
        cards(audioRow, "Idioma del audio", listOf(null) + tracks, audio,
            { it?.let { t -> trackTitle(t.language, t.label) } ?: uiText("Predeterminada") },
            { it?.language.orEmpty() }) {
                audio = it
                renderAudio()
            }
    }
    if (subtitles.isNotEmpty()) {
        val toggle = Switch(this).apply {
            val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
            thumbTintList = ColorStateList(states, intArrayOf(yellow, soft))
            trackTintList = ColorStateList(states, intArrayOf(0x77ffcd22, line))
            contentDescription = uiText("Subtítulos")
            isChecked = enabled
            setOnCheckedChangeListener { _, checked -> enabled = checked; renderText() }
        }
        selectors.put(row().apply {
            pad(16)
            put(icon(R.drawable.ic_caption, soft), 24, 24)
            put(uiLabel("Subtítulos", 14), 0, wrap, 1f, left = 12)
            put(toggle, wrap, 48)
            action { toggle.toggle() }
        }, full, 56)
        selectors.put(subtitleRow)
        renderText()
    }
    if (tracks.isNotEmpty()) {
        selectors.put(row().apply {
            pad(16)
            put(icon(R.drawable.ic_music, soft), 24, 24)
            put(uiLabel("Idioma del audio", 14), 0, wrap, 1f, left = 12)
        }, full, 56)
        selectors.put(audioRow)
        renderAudio()
    }
    push(column().apply {
        put(topBar("Idioma del video"), full, 56)
        put(scroll(selectors), full, 0, 1f)
        put(pill("Aplicar") {
            pop()
            change(audio, caption.takeIf { enabled })
        }, full, 48, left = 16, right = 16, top = 8, bottom = 12)
    })
}
