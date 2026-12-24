package org.snapseal.nativeapp

import android.view.Gravity
import android.view.inputmethod.EditorInfo
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** No request is made while opening this page, typing, or changing tracks. */
internal fun MainActivity.findLyrics(
    entry: PlayEntry, initial: String, seconds: Int,
    current: () -> Boolean, catalog: LyricsCatalog = PublicLyrics(releaseName),
    selected: (List<LyricLine>) -> Unit
) {
    if (!entry.canLookUpLyrics() || !current()) return
    val page = column()
    val results = column()
    val terms = field("Canción o artista").apply {
        background = shape(surface, 24)
        pad(16)
        setText(lyricQuery(initial).orEmpty())
        setSelection(length())
        imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
    }
    val note = label("", 14, soft, lines = 3).apply { gravity = Gravity.CENTER; isVisible = false }
    val loading = spinner().apply { isVisible = false }
    var job: Job? = null
    fun valid() = current() && entry.canLookUpLyrics()
    fun status(value: String) {
        note.text = uiText(value)
        note.isVisible = value.isNotEmpty()
    }
    fun request(action: suspend () -> Unit) {
        if (job?.isActive == true) return
        if (!valid()) return status("La canción ha cambiado. Abre la letra de la pista actual.")
        hideKeyboard()
        status("")
        loading.isVisible = true
        terms.isEnabled = false
        job = lifecycleScope.launch {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                status(if (failure is IllegalStateException) failure.userMessage() else "No se pudo consultar LRCLIB.")
            } finally {
                loading.isVisible = false
                terms.isEnabled = true
            }
        }
    }
    fun load(row: LyricsRecord) = request {
        val lines = catalog.load(row.id)
        when {
            !canFinishAction(terms) -> Unit
            !valid() -> status("La canción ha cambiado. Abre la letra de la pista actual.")
            lines.isEmpty() -> status("No se encontró la letra.")
            else -> { selected(lines); pop() }
        }
    }
    fun search() {
        val query = lyricQuery(terms.text.toString())
        if (query == null) {
            terms.error = uiText("Escribe un título o artista sin enlaces.")
            return
        }
        request {
            results.removeAllViews()
            val items = catalog.search(query, seconds)
            if (!canFinishAction(terms)) return@request
            if (!valid()) return@request status("La canción ha cambiado. Abre la letra de la pista actual.")
            if (items.isEmpty()) return@request status("No se encontró la letra.")
            for (row in items) {
                val mode = uiText(if (row.synced) "Sincronizada" else "Solo texto")
                val time = durationText(row.seconds)
                val title = listOf(row.title, time).filter(String::isNotBlank).joinToString("  ·  ")
                val detail = listOf(row.artist, row.album, mode).filter(String::isNotBlank).joinToString("  ·  ")
                results.put(dataOption(R.drawable.player_lyrics, title, detail) { load(row) })
            }
        }
    }
    terms.setOnEditorActionListener { _, action, _ ->
        (action == EditorInfo.IME_ACTION_SEARCH).also { if (it) search() }
    }
    page.put(topBar("Buscar letra"), full, 56)
    page.put(row().apply {
        put(terms, 0, 44, 1f, left = 16)
        put(buttonIcon(R.drawable.ic_search_on, "Buscar letra", blackInk) { search() }.apply {
            background = shape(yellow, 24)
        }, 44, 44, left = 8, right = 16)
    }, full, 56)
    page.put(uiLabel("Al buscar, se envía este texto a LRCLIB. La letra elegida se usa solo en esta cola.",
        13, soft, lines = 4), left = 16, top = 6, right = 16, bottom = 10)
    page.put(loading, 28, 28, top = 8, bottom = 8, left = 18)
    page.put(note, left = 16, top = 8, right = 16, bottom = 8)
    page.put(scroll(results), full, 0, 1f)
    push(page, dispose = { job?.cancel() })
    if (terms.text.isEmpty()) terms.showKeyboard()
}
