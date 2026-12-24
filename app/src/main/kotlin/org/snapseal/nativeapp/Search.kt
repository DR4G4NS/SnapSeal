package org.snapseal.nativeapp

import android.net.Uri
import android.view.*
import android.view.inputmethod.EditorInfo
import android.widget.*
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import kotlinx.coroutines.*
import org.json.JSONArray

/** Discovery follows the selected content language. User-entered searches are never rewritten. */
internal fun discoveryTerm(topic: String, music: Boolean, preference: String, ui: String,
                          provider: SearchProvider = SearchProvider.YOUTUBE): String {
    val locale = java.util.Locale.forLanguageTag(preference.ifBlank { uiLanguageCode(ui) })
    val language = when (locale.language) { "pt" -> "pt-BR"; "en" -> "en"; "es" -> "es"; else -> "en" }
    val translated = translateUi(topic, language)
    if (provider == SearchProvider.SOUNDCLOUD) return translated
    val term = when (language) {
        "en" -> when { music -> "$translated music"; topic == "Todo" -> "popular videos"; else -> translated }
        "pt-BR" -> when { music -> "$translated música"; topic == "Todo" -> "vídeos populares"; else -> translated }
        else -> when { music -> "$translated música"; topic == "Todo" -> "videos populares"; else -> translated }
    }
    val suffix = when (language) { "en" -> "in"; "pt-BR" -> "em"; else -> "en" }
    return "$term $suffix ${locale.getDisplayLanguage(java.util.Locale.forLanguageTag(language))}".trim()
}

internal typealias SearchPageLoader = suspend (String, QueryFilters, Int) -> List<Clip>

private fun MainActivity.searchLoader(): SearchPageLoader = { query, options, index ->
    app.engine.search(query, options, index)
}

private fun MainActivity.feedPolicy() = FeedPolicy(
    prefs.getString("videoLanguage", "").orEmpty(), uiLanguage,
    prefs.getBoolean("youtubeRestricted", false), prefs.getBoolean("compatibility", true)
)

class Feed internal constructor(
    private val activity: MainActivity, private val music: Boolean,
    loader: SearchPageLoader, private val policy: () -> FeedPolicy
) {
    constructor(activity: MainActivity, music: Boolean) :
        this(activity, music, activity.searchLoader(), activity::feedPolicy)

    private var loaded: FeedPolicy? = null
    private var currentTopic = 0
    private val results = OnlineResults(activity, true, loader) { load(currentTopic) }
    private val topics = if (music) musicTopics else videoTopics
    private val chips = activity.row()
    private val kinds = activity.row()
    private var musicKind = 0
    val view = with(activity) {
        column().apply {
            put(row().apply {
                put(chips, 0, full, 1f)
                put(buttonIcon(R.drawable.ic_search, if (music) "Buscar música" else "Buscar en YouTube") {
                    search(music = music, initialCategory = if (!music) Category.ALL
                        else if (musicKind == 1) Category.PLAYLIST else Category.MUSIC,
                        provider = if (musicKind == 2) SearchProvider.SOUNDCLOUD else SearchProvider.YOUTUBE)
                }, 46, 46)
            }, full, 54)
            if (music) put(kinds, full, 40)
            put(results.view, full, 0, 1f)
        }
    }

    fun start(topic: Int = currentTopic) {
        val index = topic.coerceIn(topics.indices)
        if (currentTopic != index || loaded != policy()) load(index)
    }

    // Hidden neighbours may still be partially visible during a swipe. Discard stale rows
    // immediately, but wait until this tab is selected to request replacement content.
    internal fun invalidateIfChanged() {
        if (loaded != null && loaded != policy()) {
            loaded = null
            results.clear()
        }
    }

    private fun load(index: Int): Unit = with(activity) {
        val options = policy()
        loaded = options
        currentTopic = index
        chips.removeAllViews()
        chips.put(choiceStrip(topics, index, ::load), full, full)
        val provider = if (musicKind == 2) SearchProvider.SOUNDCLOUD else SearchProvider.YOUTUBE
        val term = discoveryTerm(topics[index], music, options.language, options.uiLanguage, provider)
        if (music) {
            kinds.removeAllViews()
            kinds.put(musicKinds(musicKind) {
                musicKind = it
                load(index)
            }, full, full)
        }
        val category = when {
            music && musicKind == 1 -> Category.PLAYLIST
            music -> Category.MUSIC
            index == 1 -> Category.SHORTS
            else -> Category.VIDEO
        }
        results.load(term, QueryFilters(category, provider = provider))
    }
}

internal typealias SearchShelf = (String, QueryFilters) -> (() -> View)?

private class OnlineResults(
    private val activity: MainActivity, private val home: Boolean,
    private val fetch: SearchPageLoader, private val shelf: SearchShelf? = null,
    private val canAutoLoad: () -> Boolean = activity::unmeteredWifi,
    private val reload: (() -> Unit)? = null
) {
    private var job: Job? = null
    private var query = ""
    var filters = QueryFilters()
        private set
    private var interruptedFirstPage = false
    private var pageIndex = 0
    private var more: View? = null
    private val pages = SearchPages { isCollectionUrl(it.url) }
    private val clips get() = pages.items
    private val rows = SearchResultList(activity) { clips.toList() }
    private val content = rows.footer
    private val up = with(activity) {
        buttonIcon(R.drawable.site_up, "Volver al principio") {
            rows.scrollToTop()
        }.apply {
            background = shape(surface, 24, line)
            elevation = dp(2).toFloat()
            isVisible = false
        }
    }
    private val refresh = SwipeRefreshLayout(activity).apply {
        setColorSchemeColors(yellow)
        setProgressBackgroundColorSchemeColor(activity.surface)
        addView(rows.list)
        setOnRefreshListener { reload?.invoke() ?: load(query, filters) }
    }
    private val selection = BatchDownloadButton(activity,
        open = { activity.batchLinks(playable()) },
        review = { activity.batchLinks(playable()) },
        selection = true)
    private val floating = selection.view
    val view = FrameLayout(activity).apply {
        place(refresh)
        place(up, 44, 44, Gravity.END or Gravity.BOTTOM, 34, 72)
        rows.observeScroll(::advanceAutomatically) { showTop, collapse ->
            up.isVisible = showTop
            if (collapse) selection.collapse()
        }
        place(floating, wrap, 48, Gravity.END or Gravity.BOTTOM, 32, 12)
    }

    private fun stopRequest() {
        rows.stopAdvance()
        rows.stopWatching()
        job?.cancel()
        job = null
    }

    fun cancel() {
        stopRequest()
        refresh.isRefreshing = false
    }

    /** Hiding a tab cancels both explicit and automatic fetches. An interrupted
     * append can be resumed manually at its original page, without refetching
     * the rows above it. Do not turn an already displayed error into a retry. */
    fun hide() {
        val interrupted = job?.isActive == true
        cancel()
        if (!interrupted) return
        content.removeAllViews()
        if (pageIndex == 0) interruptedFirstPage = true else showMore()
    }

    fun resume() {
        if (interruptedFirstPage) next()
    }

    private fun playable() = pages.playable()

    fun clear() {
        cancel()
        reset()
    }

    private fun reset() {
        more = null
        pages.clear()
        rows.reset()
        up.isVisible = false
        floating.isVisible = false
        selection.reset()
        pageIndex = 0
    }

    fun load(term: String, options: QueryFilters) {
        reset()
        query = term
        filters = options
        next()
    }

    // Give the pending request exactly the same space as its button. Changing the
    // footer height while the last row is visible would move the user's scroll anchor.
    private fun putPageAction(view: View) {
        content.put(view, full, 44, left = 26, top = 12, right = 26, bottom = 80)
    }

    private fun showMore() = with(activity) {
        val button = pill("Mostrar más", false) {}
        more = button
        button.action { if (more === button) next() }
        putPageAction(button)
    }

    private fun allowed() = rows.userVisible() && runCatching(canAutoLoad).getOrDefault(false)

    private fun advanceAutomatically() {
        if (more != null && job?.isActive != true && allowed()) next(automatic = true)
    }

    private fun next(automatic: Boolean = false): Unit = with(activity) {
        stopRequest()
        interruptedFirstPage = false
        more = null
        content.removeAllViews()
        val loading = loading(when {
            automatic -> 44
            clips.isEmpty() -> 168
            else -> 84
        })
        if (automatic) putPageAction(loading) else content.put(loading)
        val index = pageIndex
        val music = filters.category == Category.MUSIC
        val shorts = filters.category == Category.SHORTS
        if (automatic) rows.watchVisibility {
            stopRequest()
            content.removeView(loading)
            showMore()
        }
        job = lifecycleScope.launch {
            try {
                val page = fetch(query, filters, index)
                ensureActive()
                content.removeView(loading)
                if (automatic && !allowed()) {
                    showMore()
                    return@launch
                }
                val extra = if (!home && index == 0 && filters == QueryFilters(Category.ALL))
                    shelf?.invoke(query, filters) else null
                val fresh = pages.append(page)
                if (fresh.isEmpty() && clips.isEmpty() && extra == null)
                    error("No se encontraron resultados para «$query».")
                if (music && home && index == 0 && pages.hasTracks) {
                    rows.add(Unit, shelf = true) { column().apply { musicHighlights(this, ::playable) } }
                }
                if (shorts) shortTiles(fresh) else {
                    val insertion = minOf(2, fresh.size)
                    fresh.forEachIndexed { position, clip ->
                        if (!music && !clip.live && !pages.collection(clip)) rows.addVideo(clip, home)
                        else rows.add(clip) { tile(clip, music) }
                        if (extra != null && position + 1 == insertion) rows.add(Unit, shelf = true, create = extra)
                    }
                    if (extra != null && fresh.isEmpty()) rows.add(Unit, shelf = true, create = extra)
                }
                rows.notifyDataSetChanged()
                if (index == 0) rows.list.setSelectionFromTop(0, 0)
                val downloadable = pages.downloadable
                selection.show(downloadable, 0)
                floating.isVisible = downloadable > 1
                pageIndex++
                if (fresh.isNotEmpty() && index < 98) showMore() else content.gap(84)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                ensureActive()
                content.removeView(loading)
                val block = column()
                block.put(noResults(e.userMessage()) { if (block.parent === content) next() })
                block.put(pill("Buscar en el navegador") { browser(filters.url(query)) },
                    full, 44, left = 32, right = 32, bottom = 80)
                content.put(block)
            } finally {
                if (isActive) {
                    rows.stopWatching()
                    refresh.isRefreshing = false
                }
            }
        }
    }

    private fun tile(clip: Clip, music: Boolean): View = with(activity) {
        when {
            pages.collection(clip) || !home && !music -> searchResultRow(clip) { clips.toList() }
            music -> onlineRow(clip, music = true, batch = ::playable, open = {
                val all = playable()
                playback.openList(all, all.indexOf(clip).coerceAtLeast(0), true)
            })
            else -> onlineRow(clip, large = true, batch = { clips.toList() })
        }
    }

    private fun shortTiles(fresh: List<Clip>) = with(activity) {
        val columns = (resources.configuration.screenWidthDp / 134).coerceIn(2, 6)
        val width = (resources.configuration.screenWidthDp - 24) / columns - 8
        fresh.chunked(columns).forEach { chunk ->
            rows.add(chunk) {
                row().apply {
                    setPadding(dp(12), dp(8), dp(12), 0)
                    chunk.forEach { clip ->
                        put(column().apply {
                            put(art(clip, 4), width, width * 3 / 2)
                            put(label(clip.title, 14, ink, false, 2).apply { setLines(2) }, top = 4)
                            put(row().apply {
                                put(label(clip.author, 12, soft), 0, full, 1f)
                                put(buttonIcon(R.drawable.ic_download, uiFormat("Descargar {0}", clip.title)) {
                                    choose(clip.url)
                                }.apply { pad(7, 7) }, 36, 36)
                            }, full, 36)
                            action {
                                val next = if (query.isBlank() || pageIndex >= 99) null else
                                    ShortsContinuation(from = pageIndex, query = query, filters = filters)
                                playback.openShorts(clips.toList(), clips.indexOf(clip).coerceAtLeast(0), next)
                            }
                            setOnLongClickListener { onlineMenu(clip, clips.toList()); true }
                        }, width, wrap, left = 4, right = 4)
                    }
                }
            }
        }
    }
}

/** One result list per visited tab of the current search. Detach inactive
 * lists so artwork, viewport observers and gestures stay with the active tab. */
private class SearchPanels(
    activity: MainActivity, private val policy: () -> FeedPolicy, private val create: () -> OnlineResults
) {
    val view = FrameLayout(activity)
    private val visited = mutableMapOf<SearchTab, OnlineResults>()
    private var current: OnlineResults? = null
    private var loaded: FeedPolicy? = null
    private var query = ""

    fun stale() = loaded != null && loaded != policy()

    fun hide() {
        current?.hide()
        current = null
        view.removeAllViews()
    }

    fun clear() {
        hide()
        visited.clear()
        loaded = null
        query = ""
    }

    fun select(term: String, requested: QueryFilters, restore: Boolean): QueryFilters {
        val options = policy()
        if (term != query || loaded != options) {
            clear()
            query = term
            loaded = options
        }
        val tab = requested.searchTab
        val saved = visited[tab]
        val selected = saved ?: create().also { visited[tab] = it }
        if (current !== selected) {
            hide()
            current = selected
            view.place(selected.view)
        }
        if (restore && saved != null) selected.resume() else selected.load(term, requested)
        return selected.filters
    }
}

private val dates = linkedMapOf(0 to "Cualquier fecha", 1 to "Última hora", 2 to "Hoy",
    3 to "Esta semana", 4 to "Este mes", 5 to "Este año")
private val lengths = linkedMapOf(0 to "Duración", 1 to "Menos de 4 min", 3 to "De 4 a 20 min", 2 to "Más de 20 min")
private val orders = linkedMapOf(0 to "Relevancia", 1 to "Valoración", 2 to "Fecha de subida", 3 to "Vistas")

fun MainActivity.search(initial: String = "", music: Boolean = false,
                        initialCategory: Category = if (music) Category.MUSIC else Category.ALL,
                        provider: SearchProvider = SearchProvider.YOUTUBE,
                        submitInitial: Boolean = false) {
    searchScreen(initial, music, QueryFilters(initialCategory, provider = provider), submitInitial,
        searchLoader(), ::searchSuggestions, ::history,
        record = { if (prefs.getBoolean("history", true)) remember(it) },
        shelf = { query, filters ->
            val items = app.engine.shortsShelf(query, filters)
            if (items.isEmpty()) null else ({ shortsShelfRow(query, items) })
        })
}

internal fun MainActivity.searchScreen(
    initial: String, music: Boolean, initialFilters: QueryFilters, submitInitial: Boolean,
    loader: SearchPageLoader, complete: suspend (String, String) -> List<String>,
    recent: () -> List<String>, record: (String) -> Unit, shelf: SearchShelf? = null,
    canAutoLoad: () -> Boolean = ::unmeteredWifi, policy: () -> FeedPolicy = ::feedPolicy
) {
    val screen = column()
    val results = SearchPanels(this, policy) { OnlineResults(this, false, loader, shelf, canAutoLoad) }
    val suggestions = column()
    val suggestionScroll = scroll(suggestions)
    val input = field("Buscar o pegar enlace")
    val body = column()
    val filterBar = row()
    val tabs = row()
    val hits = column().apply {
        put(tabs, full, 48)
        put(filterBar, full, 48)
        put(results.view, full, 0, 1f)
    }
    var filters = initialFilters
    var submitted = ""
    var editing = true
    var suggestionJob: Job? = null

    fun runQuery(next: QueryFilters, restore: Boolean = false): Unit {
        suggestionJob?.cancel()
        filters = results.select(submitted, next, restore)
        tabs.removeAllViews()
        tabs.put(searchTabs(filters, submitted) { target ->
            runQuery(target, restore = target.searchTab != filters.searchTab)
        }, full, full)
        filterBar.removeAllViews()
        filterBar.isVisible = filters.category in setOf(Category.ALL, Category.VIDEO, Category.SHORTS)
        val row = row()
        row.gap(8)
        fun chip(name: String, active: Boolean, click: (View) -> Unit) {
            row.put(row().apply {
                background = shape(if (active) getColor(R.color.highlight) else surface, 6)
                put(uiLabel(name, 12, ink, active), wrap, full, left = 10)
                put(icon(R.drawable.ic_forward, soft).apply { rotation = 90f }, 12, 12, left = 6, right = 7)
                action { click(this) }
            }, wrap, 32, right = 4)
        }
        val categories = listOf(Category.ALL, Category.VIDEO, Category.PLAYLIST, Category.CHANNEL, Category.SHORTS)
        chip(filters.category.label, filters.category != Category.ALL) { anchor ->
            searchFilter(anchor, "Tipo", categories.map { it.label }, categories.indexOf(filters.category)) {
                runQuery(QueryFilters(categories[it]))
            }
        }
        fun flag(title: String, map: Map<Int, String>, current: Int, nextFilter: (Int) -> QueryFilters) {
            chip(map.getValue(current), current != 0) { anchor ->
                searchFilter(anchor, title, map.values.toList(), map.keys.indexOf(current)) {
                    runQuery(nextFilter(map.keys.elementAt(it)))
                }
            }
        }
        if (filters.category == Category.VIDEO || filters.category == Category.ALL) {
            flag("Fecha de subida", dates, filters.date) { filters.copy(date = it) }
            flag("Duración", lengths, filters.duration) { filters.copy(duration = it) }
            flag("Ordenar por", orders, filters.order) { filters.copy(order = it) }
            chip("HD", filters.hd) { runQuery(filters.copy(hd = !filters.hd)) }
            chip("Subtítulos", filters.captions) { runQuery(filters.copy(captions = !filters.captions)) }
        }
        filterBar.put(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(row, wrap, full)
        }, full, full)
    }

    fun showSubmitted(restore: Boolean) {
        editing = false
        input.setText(submitted)
        input.setSelection(submitted.length)
        body.removeAllViews()
        body.put(hits, full, full)
        runQuery(filters, restore)
    }

    fun submit(text: String = input.text.toString()) {
        val term = text.trim()
        if (term.isBlank()) return input.showKeyboard()
        suggestionJob?.cancel()
        hideKeyboard()
        val links = linksIn(term)
        if (links.size > 1) return acceptLinks(term)
        typedSearchAddress(term, links)?.let { return browser(it) }
        if (links.size == 1) return choose(links.first(), filters.category == Category.MUSIC)
        if (term.contains("://")) return message("Usa un enlace HTTPS.")
        submitted = term.take(240)
        record(submitted)
        showSubmitted(restore = false)
    }

    fun suggest() {
        editing = true
        suggestionJob?.cancel()
        results.hide()
        body.removeAllViews()
        suggestions.removeAllViews()
        body.put(suggestionScroll, full, full)
        suggestionScroll.scrollTo(0, 0)
        val text = input.text.toString().trim()
        val active = filters
        val audio = active.category == Category.MUSIC
        val links = linksIn(text)
        if (links.size > 1) {
            suggestions.put(option(R.drawable.lib_select, "Descargar ${links.size} enlaces") { acceptLinks(text) })
            return
        }
        val address = typedSearchAddress(text, links)
        val url = address ?: links.firstOrNull()
        if (url != null) {
            if (address != null) suggestions.put(option(R.drawable.ic_world, "Abrir enlace", url) { browser(url) })
            suggestions.put(option(R.drawable.ic_download, "Descargar", url) { choose(url, audio) })
            if (address == null) suggestions.put(option(R.drawable.ic_world, "Abrir enlace") { browser(url) })
            suggestions.put(option(R.drawable.ic_play, "Reproducir en línea") {
                openOnline(Clip(url, url.toUri().host.orEmpty()), audio)
            })
            return
        }
        if (text.isNotEmpty()) {
            val source = if (active.provider == SearchProvider.SOUNDCLOUD) "Buscar en SoundCloud" else "Buscar en YouTube"
            suggestions.put(dataOption(R.drawable.ic_search, uiText(source), text) { submit() })
            suggestions.put(option(R.drawable.ic_world, "Buscar en la web") {
                browser("https://www.google.com/search?q=" + Uri.encode(text))
            })
        } else {
            suggestions.put(option(R.drawable.ic_copy, "Pegar enlace") { paste() })
            suggestions.put(option(R.drawable.ic_world, "Sitios web") { browseSites() })
            suggestions.put(exploreTopics(audio || music && active.category == Category.PLAYLIST) { topic ->
                val category = when (topic) {
                    "Shorts" -> Category.SHORTS
                    "Música" -> Category.MUSIC
                    else -> active.category
                }
                if (category != active.category) filters = QueryFilters(category, provider = active.provider)
                submit(uiText(topic))
            })
        }
        val matches = recent().filter { it.contains(text, ignoreCase = true) }
        fun canSuggest() = editing && filters == active && isTop(screen) &&
            text == input.text.toString().trim() &&
            active.permitsSuggestions(prefs.getBoolean("onlineSuggestions", false),
                prefs.getBoolean("youtubeRestricted", false))
        if (canSuggest() && suggestible(text)) {
            val recommendations = column()
            suggestions.put(recommendations)
            suggestionJob = lifecycleScope.launch {
                delay(350)
                if (!canSuggest()) return@launch
                val titles = try {
                    complete(text, uiLanguage)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) { emptyList() }
                ensureActive()
                if (!canSuggest()) return@launch
                for (title in titles.filterNot { it in matches }) {
                    recommendations.put(row().apply {
                        put(icon(R.drawable.ic_search, soft), 20, 20, left = 18)
                        put(label(title, 15), 0, full, 1f, left = 16)
                        put(buttonIcon(R.drawable.site_up, uiFormat("Completar con {0}", title), soft) {
                            input.setText(title)
                            input.setSelection(title.length)
                            input.showKeyboard()
                        }.apply { rotation = -45f }, 42, 42, right = 8)
                        action { submit(title) }
                    }, full, 48)
                }
            }
        }
        if (matches.isEmpty()) return
        suggestions.put(row().apply {
            put(uiLabel("Búsquedas recientes", 16, ink, true), 0, wrap, 1f, left = 16)
            put(buttonIcon(R.drawable.ic_trash, "Borrar historial", soft) {
                confirmHistoryRemoval("Búsquedas") {
                    prefs.edit { remove("searches") }
                    suggest()
                }
            }, 44, 44, right = 8)
        }, full, 56)
        matches.forEach { item ->
            suggestions.put(row().apply {
                put(icon(R.drawable.ic_history, soft), 20, 20, left = 18)
                put(label(item, 15), 0, full, 1f, left = 16)
                put(buttonIcon(R.drawable.ic_close, "Quitar $item", soft) {
                    val remaining = recent().filterNot { it == item }
                    prefs.edit { putString("searches", JSONArray(remaining).toString()) }
                    suggest()
                }, 42, 42, right = 8)
                action { submit(item) }
            }, full, 48)
        }
    }
    input.inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI or
        android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
    input.imeOptions = EditorInfo.IME_ACTION_SEARCH
    input.setOnEditorActionListener { _, _, _ -> submit(); true }
    input.doAfterTextChanged { if (editing || it.toString() != submitted) suggest() }
    screen.put(row().apply {
        put(buttonIcon(R.drawable.ic_back, "Volver") { back() }, 46, 46)
        put(row().apply {
            background = shape(surface, 22)
            put(input, 0, full, 1f, left = 14)
            put(buttonIcon(R.drawable.ic_close, "Borrar texto", soft) {
                input.setText("")
                input.showKeyboard()
            }, 40, 40)
        }, 0, 42, 1f)
        put(buttonIcon(R.drawable.ic_search_on, "Buscar") { submit() }, 46, 46)
    }, full, 58)
    screen.put(body, full, 0, 1f)
    pushLayer(screen, dispose = { results.clear(); suggestionJob?.cancel() }, onBack = {
        if (editing && submitted.isNotEmpty()) {
            hideKeyboard()
            showSubmitted(restore = true)
            true
        } else false
    }, onReveal = {
        if (results.stale()) {
            if (editing) results.clear() else runQuery(filters)
        }
    })
    if (submitInitial && initial.isNotBlank()) submit(initial)
    if (editing) {
        input.setText(initial)
        input.setSelection(initial.length)
        if (isTop(screen)) input.showKeyboard()
    }
}
