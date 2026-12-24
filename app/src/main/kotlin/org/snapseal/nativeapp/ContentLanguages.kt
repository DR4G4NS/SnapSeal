package org.snapseal.nativeapp

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.ListView
import androidx.core.widget.doAfterTextChanged
import java.text.Collator
import java.text.Normalizer
import java.util.Locale

// BCP 47 tags used by the video language settings. YouTube still uses "iw" for Hebrew.
internal val contentLanguageCodes = """
    af az id ms bs ca cs da de et en-IN en-GB en es es-419 es-US eu fil fr fr-CA gl hr zu is
    it sw lv lt hu nl no uz pl pt-PT pt ro sq sk sl sr-Latn fi sv vi tr tk be bg ky kk tg mk
    mn ru sr uk el hy iw ur ku ar fa ne mr hi as bn pa pa-IN pa-PK gu or ta te kn ml si th lo
    my ka am km zh-CN zh-TW zh-HK ja ko
""".trim().split(Regex("\\s+"))

internal val discoveryLanguageCodes = contentLanguageCodes - setOf("tk", "tg", "ku", "pa-IN", "pa-PK")

internal fun discoveryLanguage(tag: String?): String? = when (tag) {
    "pt-BR" -> "pt"
    "he" -> "iw"
    "pa-IN", "pa-PK" -> "pa"
    else -> tag?.takeIf { it in discoveryLanguageCodes }
}

internal fun String.languageSearchKey() = Normalizer.normalize(lowercase(Locale.ROOT), Normalizer.Form.NFD)
    .replace(Regex("\\p{M}+"), "").trim()

internal fun Context.trackTitle(code: String, fallback: String): String {
    val tag = code.substringBefore("-orig").replace('_', '-')
    val locale = Locale.forLanguageTag(tag)
    if (locale.language.isBlank() || locale.language == "und" || locale.language.length !in 2..3 ||
        locale.getDisplayLanguage(Locale.ENGLISH).equals(locale.language, true)) return fallback
    val name = Metadata.languageName(code, uiLanguage)
    return if (code.endsWith("-orig")) uiFormat("{0} · Original", name) else name
}

internal fun MainActivity.contentLanguagePicker(
    title: String, defaultName: String, discovery: Boolean, current: String, selected: (String) -> Unit
) {
    data class Row(val code: String, val name: String, val key: String)
    val language = uiLanguage
    val collator = Collator.getInstance(Locale.forLanguageTag(language))
    val tags = if (discovery) discoveryLanguageCodes else contentLanguageCodes
    val base = listOf(Row("", uiText(defaultName), uiText(defaultName).languageSearchKey()))
    val all = base + tags.map { code ->
        val locale = Locale.forLanguageTag(code)
        val translated = Metadata.languageName(code, language)
        val native = locale.getDisplayName(locale).replaceFirstChar { it.uppercase(locale) }
        val name = if (native.equals(translated, true)) translated else "$translated · $native"
        Row(code, name, "$code $name ${locale.getDisplayName(Locale.ENGLISH)}".languageSearchKey())
    }.sortedWith { a, b ->
        when {
            a.code == b.code -> 0
            a.code == current -> -1
            b.code == current -> 1
            else -> collator.compare(a.name, b.name)
        }
    }
    var shown = all
    val results = object : BaseAdapter() {
        override fun getCount() = shown.size
        override fun getItem(position: Int) = shown[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val languageRow = getItem(position)
            return row().apply {
                minimumHeight = dp(52)
                pad(16, 12)
                put(label(languageRow.name, 14, ink, lines = 3), 0, wrap, 1f, right = 8)
                put(checkmark(languageRow.code == current), 20, 20)
                action { pop(); selected(languageRow.code) }
            }
        }
    }
    val list = ListView(this).apply {
        divider = null
        adapter = results
    }
    val noMatch = noResults("Sin coincidencias").apply { visibility = View.GONE }
    val search = field("Buscar").apply {
        doAfterTextChanged {
            val key = it.toString().languageSearchKey()
            shown = if (key.isBlank()) all else all.filter { r -> key in r.key }
            noMatch.visibility = if (shown.isEmpty()) View.VISIBLE else View.GONE
            results.notifyDataSetChanged()
            list.setSelection(0)
        }
    }
    push(column().apply {
        put(topBar(title), full, 56)
        put(search, full, 44, left = 16, right = 16, bottom = 8)
        put(noMatch)
        put(list, full, 0, 1f)
    })
}
