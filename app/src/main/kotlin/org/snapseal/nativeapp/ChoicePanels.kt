package org.snapseal.nativeapp

import android.content.Context
import android.view.View
import android.widget.LinearLayout
import java.util.Locale

internal fun LinearLayout.formatHeader(language: View?) {
    put(context.row().apply {
        put(context.uiLabel("Descargar vídeo como", 16, context.ink, true, 2), 0, wrap, 1f, left = 16)
        if (language != null) put(language, 40, 40, right = 8)
    }, full, 40, bottom = 15)
}

internal fun LinearLayout.formatSection(name: String) {
    val tone = if (context.dark) 0xff898989.toInt() else 0xff666666.toInt()
    put(context.uiLabel(name, 14, tone), full, 48, left = 16, right = 16)
}

internal fun Context.formatSize(bytes: Long, details: FormatDetails): String {
    if (bytes <= 0) return ""
    val locale = Locale.forLanguageTag(uiLanguage)
    val value = when {
        bytes >= 1073741824 -> String.format(locale, "%.2f GB", bytes / 1073741824.0)
        bytes >= 1048576 -> String.format(locale, "%.2f MB", bytes / 1048576.0)
        else -> bytesText(bytes)
    }
    return if (details.estimated) "≈ $value" else value
}

internal fun MainActivity.allFormatsHeader() = row().apply {
    put(buttonIcon(R.drawable.ic_back, "Volver") { back() }, 48, 48, left = 4)
    put(uiLabel("Más formatos", 16, ink, true), 0, full, 1f, left = 20, right = 12)
}

internal typealias MorePreferences = (YouTubePreview, QualityPreference, (QualityPreference) -> Unit) -> Unit

/** The summary shows the same four preferences before the first response. Once
 * actual dimensions arrive, the expanded list can request those qualities too. */
internal fun LinearLayout.pendingChoices(
    audio: Boolean, conversion: Boolean, queue: ((Format?) -> Unit)? = null, more: MorePreferences? = null,
    pick: (QualityPreference) -> Unit
): (YouTubePreview) -> Unit {
    val language = context.uiLanguage
    val quick = QualityPreference.quick.filter { conversion || !it.convert }
    val controls = mutableMapOf<QualityPreference, FormatRow>()
    var selected = if (audio) QualityPreference.ORIGINAL_AUDIO else QualityPreference.VIDEO_720
    val prompt = context.uiLabel("Elige una preferencia mientras comprobamos los formatos.", 12, context.soft, lines = 2)
    val samples = context.column()
    var latest: YouTubePreview? = null
    fun refresh() {
        if (queue == null) return
        val option = selected.request(latest, language)
        prompt.text = context.uiText(if (option != null) "Verificaremos esta calidad antes de descargar."
            else "Elige una preferencia mientras comprobamos los formatos.")
        queue(option)
    }
    fun render() {
        samples.removeAllViews()
        controls.clear()
        for (sound in listOf(true, false)) {
            samples.formatSection(if (sound) "Música" else "Video")
            val pair = quick.filter { it.sound == sound }
            val shown = if (selected.sound == sound && selected !in pair) pair.dropLast(1) + selected else pair
            for (value in shown) {
                val control = FormatRow(context, value.title(language), sound, "", FormatDetails(),
                    value == selected, expanded = false, simple = true) {
                    controls[selected]?.highlight(false)
                    selected = value
                    controls[value]?.highlight(true)
                    pick(value)
                    refresh()
                }
                latest?.let { control.updateEstimate(value.bytes(it)) }
                controls[value] = control
                samples.put(control)
            }
        }
    }
    formatHeader(context.spinner().apply { pad(10, 10) })
    put(samples)
    render()
    put(View(context).apply { setBackgroundColor(context.line) }, full, 1, left = 16, right = 16, top = 15)
    val expand = if (more == null) null else context.row().apply {
        visibility = View.GONE
        put(context.uiLabel("Más formatos"), 0, wrap, 1f, left = 16)
        put(context.uiLabel("Todo", 12, context.soft), wrap, wrap, right = 14)
        put(context.icon(R.drawable.ic_forward, context.soft), 18, 18, right = 20)
        action {
            latest?.let { sizes ->
                more(sizes, selected) { next ->
                    selected = next
                    pick(next)
                    if (next !in controls) render()
                    else controls.forEach { (choice, row) -> row.highlight(choice == next) }
                    refresh()
                }
            }
        }
    }
    if (expand != null) put(expand, full, 48)
    put(prompt, full, 48, left = 16, right = 16, bottom = 8)
    refresh()
    return { sizes ->
        latest = sizes
        for ((quality, row) in controls) row.updateEstimate(quality.bytes(sizes))
        expand?.visibility = if (sizes.preferences(conversion).any { it !in quick }) View.VISIBLE else View.GONE
        refresh()
    }
}

internal fun standardSections(formats: List<Format>, expanded: Boolean, selected: Format?): List<FormatSection> =
    listOf(true, false).mapNotNull { sound ->
        val options = formats.filter { it.audio == sound }
        if (options.isEmpty()) return@mapNotNull null
        val visible = if (expanded) options else {
            val preferred = if (sound) {
                listOfNotNull(options.firstOrNull { it.mp3 }, options.firstOrNull { "M4A" in it.label })
            } else {
                listOf("1080p", "720p", "360p").mapNotNull { resolution ->
                    options.firstOrNull { it.label.startsWith(resolution) }
                }
            }
            val sample = (preferred + options).distinct().take(if (sound) 2 else 3)
            if (selected != null && selected in options && selected !in sample) sample.dropLast(1) + selected else sample
        }
        FormatSection(if (sound) "Audio" else "Vídeo", visible)
    }
