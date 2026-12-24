package org.snapseal.nativeapp

import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.ListView
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** Keep the queue UI independent of notification jobs, including in the
 * instrumented fixture, which supplies a private StateFlow and no-op jobs.
 */
internal class LibraryQueueActions(
    val pause: (String) -> Unit,
    val resume: (String) -> Unit,
    val pauseAll: () -> Unit,
    val resumeAll: () -> Unit,
    val cancel: (Set<String>) -> Unit
) {
    constructor(queue: Downloads) : this(queue::pause, queue::resume, { queue.pauseAll() },
        queue::resumeAll, queue::cancelTransfers)
}

internal class LibraryQueue(
    private val activity: MainActivity,
    private val transfers: LibraryTransfers = LibraryTransfers(),
    private val feed: StateFlow<List<Transfer>> = activity.app.queue.items,
    private val commands: LibraryQueueActions = LibraryQueueActions(activity.app.queue)
) {
    val header = activity.column().apply { visibility = View.GONE }
    private val titleView by lazy(LazyThreadSafetyMode.NONE) {
        activity.label("", 16, activity.ink, true).apply { pad(16) }
    }
    private val card by lazy(LazyThreadSafetyMode.NONE) {
        val progress = ProgressCard(activity, { open() })
        with(activity) {
            header.put(titleView, full, 48, top = 8)
            header.put(progress.view)
            header.put(View(activity).apply { setBackgroundColor(surface) }, full, 8, top = 8)
            header.action { open() }
        }
        progress
    }

    fun refresh() {
        val rows = transfers.read(feed.value).queued
        header.isVisible = rows.isNotEmpty()
        if (rows.isEmpty()) return
        titleView.text = activity.getString(R.string.lib_count_downloading, rows.size)
        card.bind(rows.first(), behind = rows.getOrNull(1))
    }

    fun open() = QueuePage().show()

    private inner class QueuePage {
        private val choices = LibraryQueueChoices()
        private val heading = activity.uiLabel("Descargando", 18, activity.ink, true)
        private val close = activity.buttonIcon(R.drawable.ic_back, "Atrás") { activity.back() }
        private val select = activity.buttonIcon(R.drawable.ic_trash, "Seleccionar descargas") {
            choices.start()
            refreshSelection()
        }
        private val operationIcon = FrameLayout(activity)
        private val operationText = activity.label("", 14)
        private val operation = with(activity) {
            row().apply {
                put(operationIcon, 24, 24, left = 16)
                put(operationText, 0, full, 1f, left = 16, right = 18)
                action { handleOperation() }
            }
        }
        private val remove = activity.pill("Eliminar") {
            cancel(choices.selected) { endSelection() }
        }
        private val footer = activity.row().apply {
            put(remove, 0, 44, 1f, left = 16, right = 16)
        }
        private val empty = activity.emptyLibrary(R.drawable.ic_download, "La cola está vacía",
            "Las descargas completas aparecen en Mis archivos.")
        private val adapter = object : BaseAdapter() {
            override fun getCount() = choices.rows.size
            override fun getItem(position: Int) = choices.rows[position]
            override fun getItemId(position: Int) = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val row = convertView?.tag as? ProgressCard
                    ?: ProgressCard(activity, ::chooseRow, ::toggleRow, ::startSelection)
                bind(row, getItem(position))
                return row.view
            }
        }
        private val list = ListView(activity).apply {
            divider = null
            setPadding(0, 0, 0, activity.dp(4))
            adapter = this@QueuePage.adapter
        }
        private val body = with(activity) {
            column().apply {
                put(row().apply {
                    put(close, 48, 48)
                    put(this@QueuePage.heading, 0, full, 1f, left = 6)
                    put(this@QueuePage.select, 48, 48, right = 4)
                }, full, 56)
                put(operation, full, 48)
                put(FrameLayout(activity).apply {
                    place(list)
                    place(empty)
                }, full, 0, 1f)
                put(footer, full, 76)
            }
        }
        private var resume = false
        private var lastMode = -1

        fun show() {
            val update = activity.lifecycleScope.launch {
                feed.collect { render(it) }
            }
            activity.push(body, dispose = {
                update.cancel()
                list.adapter = null
            }, onBack = {
                if (!choices.selecting) false else {
                    endSelection()
                    true
                }
            })
        }

        private fun startSelection(task: Transfer) {
            if (lookup(task.id) == null) return
            choices.start()
            choices.toggle(task.id)
            refreshSelection()
        }

        private fun chooseRow(task: Transfer) {
            if (choices.selecting) startSelection(task) else actions(task)
        }

        private fun toggleRow(task: Transfer) {
            if (choices.selecting) startSelection(task) else toggle(task)
        }

        private fun endSelection() {
            choices.clear()
            render(feed.value)
        }

        private fun handleOperation() {
            if (choices.selecting) {
                choices.toggleAll()
                refreshSelection()
            } else {
                // Do not turn a displayed pause command into a resume if a
                // transfer changes its state between drawing and the tap.
                val current = transfers.read(feed.value)
                if (current.queued.isEmpty()) return
                if (resume) commands.resumeAll() else commands.pauseAll()
            }
        }

        private fun render(latest: List<Transfer>) {
            val current = transfers.read(latest)
            val previous = choices.rows
            val anchor = list.firstVisiblePosition
            val offset = list.getChildAt(0)?.top ?: 0
            choices.update(current.queued)
            val next = choices.rows
            resume = current.hasStopped
            val reordered = previous.size != next.size || previous.indices.any { previous[it].id != next[it].id }
            if (reordered) {
                list.isFastScrollEnabled = next.size >= 100
                adapter.notifyDataSetChanged()
                if (anchor > 0 && anchor < previous.size) {
                    val target = next.indexOfFirst { it.id == previous[anchor].id }
                    if (target >= 0) list.setSelectionFromTop(target, offset)
                }
            }
            empty.isVisible = next.isEmpty()
            operation.isVisible = next.isNotEmpty()
            refreshSelection(rebind = !reordered)
            // Return to Mis archivos after the final public transfer finishes.
            // Never dismiss a confirmation dialog or close an initially empty list.
            if (previous.isNotEmpty() && next.isEmpty() && activity.isTop(body)) {
                val ids = previous.mapTo(hashSetOf()) { it.id }
                if (latest.any { it.stage == Stage.DONE && it.id in ids }) activity.pop()
            }
        }

        private fun bind(card: ProgressCard, item: Transfer) {
            card.bind(item, if (choices.selecting) item.id in choices.selected else null)
        }

        private fun refreshSelection(rebind: Boolean = true) {
            val count = choices.selected.size
            val selecting = choices.selecting
            val mode = when {
                !selecting -> if (resume) 1 else 0
                count == 0 -> 2
                choices.all -> 4
                else -> 3
            }
            if (lastMode != mode) {
                lastMode = mode
                close.setImageResource(if (selecting) R.drawable.ic_close else R.drawable.ic_back)
                close.contentDescription = activity.uiText(if (selecting) "Cancelar selección" else "Atrás")
                operationIcon.removeAllViews()
                val text = when {
                    selecting -> "Seleccionar todo"
                    resume -> "Continuar todo"
                    else -> "Pausar todo"
                }
                operationText.text = activity.uiText(text)
                operation.contentDescription = activity.uiText(if (selecting && choices.all) "Ninguno" else text)
                if (selecting) {
                    val check = activity.checkmark(choices.all)
                    if (count > 0 && !choices.all) {
                        check.background = activity.shape(yellow, 10)
                        check.contentDescription = activity.uiText("Selección parcial")
                        check.place(View(activity).apply { setBackgroundColor(blackInk) }, 11, 2, Gravity.CENTER)
                    }
                    operationIcon.place(check, 20, 20)
                } else operationIcon.place(activity.icon(
                    if (resume) R.drawable.ic_play else R.drawable.ic_pause), 24, 24)
            }
            if (selecting || heading.text != activity.uiText("Descargando"))
                heading.text = if (selecting) activity.getString(R.string.lib_count_selected, count)
                    else activity.uiText("Descargando")
            select.isVisible = !selecting && choices.rows.isNotEmpty()
            footer.isVisible = selecting
            remove.isEnabled = count > 0
            remove.alpha = if (count > 0) 1f else .45f
            if (!rebind) return
            // Byte updates keep the same adapter order. Only touch visible
            // holders. ProgressCard also skips unchanged Transfer instances.
            for (i in 0 until list.childCount) {
                val row = list.getChildAt(i)?.tag as? ProgressCard ?: continue
                val item = choices.rows.getOrNull(list.firstVisiblePosition + i) ?: continue
                bind(row, item)
            }
        }
    }

    private fun lookup(id: String) = feed.value.firstOrNull { it.id == id && it.stage != Stage.DONE }

    private fun toggle(task: Transfer) {
        val current = lookup(task.id) ?: return
        if (current.downloading != task.downloading) return
        if (current.downloading) commands.pause(current.id) else commands.resume(current.id)
    }

    private fun actions(task: Transfer): Unit = with(activity) {
        val current = lookup(task.id) ?: return@with
        val command = if (current.downloading) "Pausar" else
            if (current.stage == Stage.ERROR) "Reintentar" else "Continuar"
        sheet(column().apply {
            put(label(current.publicTitle(activity), 17, ink, true, 2).apply { pad(16, 8) })
            if (!current.privateDownload && current.error.isNotBlank())
                put(uiLabel(current.error, 13, soft, lines = 10).apply { pad(16, 8) })
            put(option(if (current.downloading) R.drawable.ic_pause else R.drawable.ic_play, command) {
                pop()
                if (lookup(current.id)?.downloading == current.downloading) toggle(current)
            })
            if (!current.privateDownload && linkIn(current.url) == current.url) {
                if (screenPageAllowed(current.url) && mediaUrl(current.url) == null) {
                    put(option(R.drawable.ic_world, "Abrir en el navegador") {
                        pop()
                        browser(current.url)
                    })
                }
                put(option(R.drawable.ic_download, "Ver formatos") {
                    pop()
                    choose(current.url, audio = current.format.audio, itemIndex = current.format.playlistIndex)
                })
            }
            put(option(R.drawable.ic_close, "Cancelar descarga") {
                pop()
                cancel(setOf(current.id))
            })
            gap(10)
        })
    }

    private fun cancel(request: Set<String>, finish: () -> Unit = {}): Unit = with(activity) {
        val targets = pendingCancellations(request, feed.value)
        if (targets.isEmpty()) return@with
        val heading = if (targets.size == 1) "¿Cancelar la descarga?" else "¿Cancelar ${targets.size} descargas?"
        libraryConfirm(heading, "Se borrarán los archivos parciales. Las descargas terminadas se conservarán.",
            "Cancelar descargas") {
            val pending = pendingCancellations(targets, feed.value)
            if (pending.isNotEmpty()) commands.cancel(pending)
            finish()
        }
    }
}
