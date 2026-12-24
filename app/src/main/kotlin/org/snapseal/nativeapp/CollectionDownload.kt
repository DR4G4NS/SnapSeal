package org.snapseal.nativeapp

import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

internal fun CollectionPage.nextIndex(from: Int, size: Int): Int? {
    if (received == 0 || received < size && count < from + size) return null
    return from + size
}

internal class CollectionRemainder(initial: List<Clip>, start: Int, val pageSize: Int = 150) {
    private val clips = linkedMapOf<Pair<String, Int>, Clip>()
    private val pages = mutableSetOf<List<Pair<String, Int>>>()
    var next: Int? = start
        private set
    val count get() = clips.size
    val items get() = clips.values.toList()

    init {
        require(pageSize in 1..250 && start > 0)
        add(initial)
    }
    private fun add(rows: List<Clip>) {
        for (clip in rows) {
            if (clip.live || clip.playlist || isCollectionUrl(clip.url) || linkIn(clip.url) != clip.url) continue
            clips.putIfAbsent(clip.identity, clip)
        }
    }

    suspend fun fetch(loader: suspend (Int, Int) -> CollectionPage, progress: (Int) -> Unit = {}) {
        while (true) {
            val from = next ?: break
            kotlin.coroutines.coroutineContext.ensureActive()
            val page = loader(from, pageSize)
            kotlin.coroutines.coroutineContext.ensureActive()
            if (page.clips.isNotEmpty() && !pages.add(page.clips.map { it.identity })) {
                // Some sites ignore start positions. Never loop or queue a page twice.
                next = null
                break
            }
            add(page.clips)
            next = page.nextIndex(from, pageSize)
            progress(count)
        }
    }
}

internal fun MainActivity.collectForBatch(url: String, loaded: List<Clip>, from: Int?) {
    if (from == null) return batchLinks(loaded)
    val remainder = CollectionRemainder(loaded, from)
    val report = column()
    var job: Job? = null
    fun review() {
        pop()
        batchLinks(remainder.items)
    }
    fun fetch() {
        report.removeAllViews()
        report.put(heading("Descargar lista completa"), full, 54)
        val count = label("", 14, soft)
        fun progress(number: Int) {
            count.text = availableItems(number)
        }
        progress(remainder.count)
        report.put(row().apply {
            put(spinner(), 26, 26, left = 18)
            put(count, 0, full, 1f, left = 16, right = 16)
        }, full, 68)
        report.put(uiLabel("Podrás revisar la selección antes de descargar.", 14, soft, lines = 3),
            left = 16, right = 16, bottom = 10)
        job = lifecycleScope.launch {
            try {
                remainder.fetch({ start, size -> app.engine.collection(url, start, size) }, ::progress)
                ensureActive()
                if (report.isAttachedToWindow) review()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                report.removeAllViews()
                report.put(noResults(error.userMessage()) { fetch() })
                if (remainder.count > 0) report.put(option(R.drawable.lib_select, "Revisar los ya cargados",
                    availableItems(remainder.count), ::review))
            }
        }
    }
    report.put(heading("Descargar lista"), full, 50)
    report.put(option(R.drawable.ic_download, "Descargar lista completa",
        "Reunir todos los vídeos disponibles antes de elegir la calidad.") { fetch() })
    if (remainder.count > 0) report.put(option(R.drawable.lib_select, "Revisar los ya cargados",
        availableItems(remainder.count), ::review))
    sheet(report, pill("Cancelar", false) { pop() }) { job?.cancel() }
}
