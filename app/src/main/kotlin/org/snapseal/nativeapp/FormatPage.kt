package org.snapseal.nativeapp

import android.view.View
import android.widget.TextView

/** The same screen is kept attached if the complete list arrives while the user
 * is inspecting the public quality estimates. Confirmation always reads the
 * current model. The activity owns dismissal and restores the compact sheet. */
internal class FormatPage(
    private val host: MainActivity, simple: Boolean, title: String, confirm: (TextView) -> Unit
) {
    val list = host.column()
    val submit = host.pill("Descargar") {}.apply {
        if (simple) textSize = 14f
        action { confirm(this) }
    }
    var onDismiss: () -> Unit = {}
    private val screen = with(host) {
        column().apply {
            if (simple) put(allFormatsHeader(), full, 56) else {
                put(topBar("Todos los formatos"), full, 54)
                put(label(title, 14, ink, true, 2), left = 16, right = 16, top = 6, bottom = 12)
            }
            put(scroll(list), full, 0, 1f)
            put(View(host).apply { setBackgroundColor(line) }, full, 1)
            put(submit, full, 44, left = 16, top = 12, right = 16, bottom = 16)
        }
    }

    fun present(clear: () -> Unit) {
        host.push(screen, dispose = {
            clear()
            onDismiss()
        })
    }

    fun isCurrent() = host.isTop(screen)

    fun closeIfVisible() {
        if (host.isTop(screen)) host.pop()
    }

    fun waiting(canQueue: Boolean) {
        submit.isEnabled = canQueue
        submit.alpha = if (canQueue) 1f else .48f
        submit.text = host.uiText(if (canQueue) "Añadir a la cola" else "Buscando formatos…")
    }

    fun estimates(
        sizes: YouTubePreview, initial: QualityPreference, conversion: Boolean, pick: (QualityPreference) -> Unit
    ) = with(host) {
        var selected = initial
        val rows = mutableMapOf<QualityPreference, FormatRow>()
        for ((sound, choices) in sizes.preferences(conversion).groupBy { it.sound }) {
            list.formatSection(if (sound) "Música" else "Video")
            for (item in choices) {
                val details = FormatDetails(estimated = true)
                val row = FormatRow(host, item.title(uiLanguage), item.sound, formatSize(item.bytes(sizes), details),
                    details, item == selected, expanded = true, simple = true) {
                    rows[selected]?.highlight(false)
                    selected = item
                    rows[item]?.highlight(true)
                    pick(item)
                }
                rows[item] = row
                list.put(row)
            }
        }
        list.put(uiLabel("Verificaremos esta calidad antes de descargar.", 12, soft, lines = 3),
            full, 48, left = 16, right = 16, top = 6, bottom = 12)
    }
}
