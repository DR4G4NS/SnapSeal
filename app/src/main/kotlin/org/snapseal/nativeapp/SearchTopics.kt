package org.snapseal.nativeapp

import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import kotlin.math.ceil

internal val videoTopics = listOf("Todo", "Shorts", "Tendencias", "Videojuegos", "Deportes", "Tecnología", "Ciencia", "Noticias")
internal val musicTopics = listOf("Éxitos", "Pop", "Rock", "Urbano", "Electrónica", "Jazz", "Clásica")

/** Local discovery prompts, independent of remote suggestions and search history. */
internal fun MainActivity.exploreTopics(music: Boolean, choose: (String) -> Unit): View {
    val suggestions = if (music) musicTopics + listOf("Acústico", "Bandas sonoras", "Conciertos", "Salsa",
        "Reguetón", "Hip hop", "Blues", "Piano", "Indie", "Música para estudiar")
    else videoTopics.drop(1) + listOf("Música", "Recetas", "Viajes", "Documentales", "Fotografía",
        "Animación", "Naturaleza", "Arte", "Historia", "Aprender idiomas")
    val rows = column()
    var offset = 0
    var shown = 0
    fun draw(pixels: Int) {
        if (pixels <= 0) return
        rows.removeAllViews()
        var line: LinearLayout? = null
        var used = 0
        shown = 0
        for (i in suggestions.indices) {
            val title = suggestions[(i + offset) % suggestions.size]
            val topic = uiLabel(title, 14).apply {
                background = shape(surface, 12)
                pad(16)
                gravity = Gravity.CENTER
                maxWidth = pixels
                minimumHeight = dp(28)
                action { choose(title) }
            }
            val width = (ceil(topic.paint.measureText(topic.text.toString())).toInt() + topic.paddingLeft +
                topic.paddingRight).coerceAtMost(pixels)
            if (line == null || used + dp(8) + width > pixels) {
                if (rows.childCount == 3) break
                line = row()
                rows.put(line, top = if (used == 0) 0 else 16)
                used = 0
            }
            val gap = if (used == 0) 0 else 8
            line.put(topic, wrap, wrap, left = gap)
            used += width + dp(gap)
            shown++
        }
    }
    rows.addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
        val width = right - left
        if (width > 0 && width != oldRight - oldLeft) rows.post { if (rows.width == width) draw(width) }
    }
    return column().apply {
        put(row().apply {
            if (music) put(icon(R.drawable.ic_music), 20, 20, left = 20)
            put(uiLabel(if (music) "Explorar música" else "Explorar", if (music) 16 else 14, soft),
                0, full, 1f, left = if (music) 10 else 16)
            put(buttonIcon(R.drawable.lib_shuffle, "Cambiar sugerencias", soft) {
                offset = (offset + shown.coerceIn(1, suggestions.lastIndex)) % suggestions.size
                draw(rows.width)
            }.apply { pad(8, 8) }, 36, 36, right = 10)
        }, full, 48, top = 8)
        put(rows, left = 16, right = 16, top = 8, bottom = 24)
    }
}
