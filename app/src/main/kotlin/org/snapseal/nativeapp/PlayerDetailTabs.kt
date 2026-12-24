package org.snapseal.nativeapp

import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.widget.HorizontalScrollView
import androidx.core.view.isVisible

internal enum class DetailSection(val title: String, val block: Int) {
    QUEUE("Lista de reproducción", 12), RELATED("Relacionados", 4), CHAPTERS("Capítulos", 20)
}

internal fun detailSections(queue: List<PlayEntry>, history: Boolean, hasChapters: Boolean): List<DetailSection> =
    buildList {
        if (history && queue.size > 1 && queue.all { it.clip != null && it.recordHistory }) add(DetailSection.QUEUE)
        if (history) add(DetailSection.RELATED)
        if (hasChapters) add(DetailSection.CHAPTERS)
    }

internal fun List<Chapter>.playingChapter(positionMs: Long): Int {
    val exact = binarySearchBy(positionMs) { it.startMs }
    return if (exact >= 0) exact else -exact - 2
}

/** Remember expanded tabs independently. A redraw or an empty loading state
 * never advances a page. Only a deliberate tap supplies advance=true. */
internal class DetailPages(restored: String?, count: Int) {
    private val visible = DetailSection.entries.associateWith {
        if (it.name == restored) maxOf(count, it.block) else it.block
    }.toMutableMap()

    fun end(tab: DetailSection, total: Int, advance: Boolean = false): Int {
        if (total <= 0) return 0
        val current = minOf(visible.getValue(tab), total)
        val next = if (advance) current + minOf(tab.block, total - current) else current
        visible[tab] = maxOf(tab.block, next)
        return next
    }
}

// The search screen treats pasted links as downloads. Never pass a URL from a
// publisher's title into that command path when the user asked for a search.
internal fun relatedSearchTerm(title: String): String =
    if ("://" in title) "" else title.trim().take(140).replace(Regex("""\s+"""), " ")

/**
 * Keep the tabs in the same scrolling pane as the video header. Only inflate the
 * visible batch of the selected tab, even for a channel with hundreds of items.
 */
internal class PlayerDetailTabs(
    private val screen: PlayerScreen, private val info: Clip, restored: DetailsPage?
) {
    private val activity = screen.activity
    private val active = screen.svc
    private val entry = screen.selected
    private var chapters = active.chapters
    private val strip = activity.row()
    private val actions = activity.row()
    private val list = activity.column()
    private val more = activity.uiLabel("Mostrar más", 14, activity.ink, true).apply {
        background = activity.shape(activity.surface, 22)
        gravity = Gravity.CENTER
        action { if (isVisible && active.current === entry) append(advance = true) }
    }
    val view = activity.column().apply {
        put(activity.row().apply {
            put(HorizontalScrollView(activity).apply {
                isHorizontalScrollBarEnabled = false
                addView(strip)
            }, 0, full, 1f)
            put(actions, wrap, full, right = 4)
        }, full, 50)
        put(list)
        put(more, full, 44, left = 16, top = 6, right = 16)
        gap(18)
    }
    private var selected: DetailSection? = DetailSection.entries.firstOrNull { it.name == restored?.tab }
    private val pages = DetailPages(restored?.tab, restored?.shown ?: 0)
    private var sections = emptyList<DetailSection>()
    private var snapshot = emptyList<PlayEntry>()
    private var suggestions = emptyList<Clip>()
    private var shown = 0
    private var chapter = -1
    private var waiting = true

    fun presentation(offset: Int) = DetailsPage(selected?.name.orEmpty(), shown, offset)

    fun update() {
        if (active.loading == waiting && snapshot == active.queue && suggestions === active.related &&
            chapters === active.chapters && sections.isNotEmpty()) return
        waiting = active.loading
        chapters = active.chapters
        snapshot = active.queue.toList()
        suggestions = active.related
        sections = detailSections(snapshot, entry.recordHistory, chapters.isNotEmpty())
        view.isVisible = sections.isNotEmpty()
        if (selected !in sections) selected = sections.firstOrNull()
        render()
    }

    private fun render(): Unit = with(activity) {
        clearRows()
        strip.removeAllViews()
        actions.removeAllViews()
        val tab = selected ?: return@with
        for (part in sections) {
            val current = tab == part
            strip.put(column().apply {
                val text = uiLabel(part.title, if (current) 15 else 14, if (current) ink else soft, current)
                put(text.apply { gravity = Gravity.CENTER }, wrap, 45, left = 14, right = 14)
                put(View(activity).apply { background = shape(if (current) yellow else Color.TRANSPARENT, 2) },
                    full, 3, left = 14, right = 14)
                isSelected = current
                action {
                    if (!current) {
                        suspendWork()
                        selected = part
                        render()
                    }
                }
            }, wrap, full)
        }
        when (tab) {
            DetailSection.RELATED -> {
                if (suggestions.isNotEmpty()) actions.put(buttonIcon(R.drawable.ic_play, "Reproducir todo") {
                    playback.openList(suggestions)
                }, 42, 46)
                val downloadable = suggestions.filterNot { it.live }
                if (downloadable.size > 1) actions.put(buttonIcon(R.drawable.lib_select, "Descargar varios") {
                    batchLinks(downloadable)
                }, 42, 46)
            }
            DetailSection.QUEUE -> {
                actions.put(buttonIcon(R.drawable.player_queue, "Cola de reproducción") {
                    playback.openQueue()
                }, 42, 46)
                val downloadable = snapshot.filterNot { it.live }.mapNotNull { it.clip }
                if (downloadable.size > 1) actions.put(buttonIcon(R.drawable.lib_select, "Descargar varios") {
                    batchLinks(downloadable)
                }, 42, 46)
            }
            DetailSection.CHAPTERS -> {
                chapter = chapters.playingChapter(active.player.currentPosition)
                actions.put(buttonIcon(R.drawable.player_queue, "Capítulos") { screen.chapters() }, 42, 46)
            }
        }
        append()
    }

    private fun clearRows() {
        list.removeAllViews()
        more.isVisible = false
        shown = 0
    }

    private fun append(advance: Boolean = false) {
        val tab = selected ?: return
        val total = when (tab) {
            DetailSection.QUEUE -> snapshot.size
            DetailSection.RELATED -> suggestions.size
            DetailSection.CHAPTERS -> chapters.size
        }
        val end = pages.end(tab, total, advance)
        for (index in shown until end) {
            val row = when (tab) {
                DetailSection.QUEUE -> queueRow(snapshot[index])
                DetailSection.RELATED -> activity.relatedTile(suggestions[index], suggestions)
                DetailSection.CHAPTERS -> chapterRow(index)
            }
            list.put(row)
        }
        shown = end
        more.isVisible = shown < total
        if (tab == DetailSection.RELATED && !waiting && shown == total && !screen.protectedContent)
            offerSearch()
    }

    private fun queueRow(item: PlayEntry): View = with(activity) {
        val clip = checkNotNull(item.displayClip())
        onlineRow(clip, batch = { snapshot.mapNotNull { it.displayClip() } }, open = {
            val at = active.queue.indexOf(item)
            if (active.current === item) active.toggle() else if (at >= 0) active.jump(at)
        }).apply {
            if (item === entry) {
                setBackgroundColor(getColor(R.color.highlight))
                isSelected = true
            }
        }
    }

    private fun chapterRow(index: Int) = with(activity) {
        val item = chapters[index]
        val title = screen.chapterName(index)
        row().apply {
            minimumHeight = dp(54)
            put(label(item.startMs.playerTime(), 12, ink, true).apply {
                gravity = Gravity.CENTER
                background = shape(surface, 6)
            }, 68, 30, left = 16)
            put(label(title, 14, ink, lines = 2), 0, wrap, 1f, left = 12, right = 12)
            put(icon(R.drawable.ic_play, soft), 18, 18, right = 16)
            contentDescription = uiFormat("Ir al capítulo {0}", title)
            action {
                if (active.current === entry && screen.player.isCurrentMediaItemSeekable)
                    screen.player.seekTo(item.startMs)
            }
            highlight(this, index == chapter)
        }
    }

    private fun highlight(row: View?, current: Boolean) {
        if (row == null) return
        row.isSelected = current
        androidx.core.view.ViewCompat.setStateDescription(row,
            if (current) activity.uiText("Capítulo actual") else null)
        row.setBackgroundColor(if (current) activity.getColor(R.color.highlight) else Color.TRANSPARENT)
    }

    fun tick() {
        if (selected == DetailSection.CHAPTERS) {
            val next = chapters.playingChapter(active.player.currentPosition)
            if (next != chapter) {
                highlight(list.getChildAt(chapter), false)
                highlight(list.getChildAt(next), true)
                chapter = next
            }
        }
    }

    private fun offerSearch(): Unit = with(activity) {
        val term = relatedSearchTerm(info.title)
        val action = {
            if (active.current === entry && entry.recordHistory && selected == DetailSection.RELATED &&
                !screen.protectedContent && isTop(screen.root)) {
                search(term, initialCategory = Category.VIDEO, submitInitial = term.isNotEmpty())
            }
        }
        list.put(dataOption(R.drawable.ic_search, uiText("Buscar en YouTube"), term, action))
    }

    fun suspendWork() {
        view.cancelPendingInputEvents()
    }
}

internal fun MainActivity.relatedTile(clip: Clip, choices: List<Clip>): View =
    FeedVideoCard(this, batch = { choices }, open = { openOnline(clip, choices = choices) },
        recommendation = true).apply { bind(clip) }.view
