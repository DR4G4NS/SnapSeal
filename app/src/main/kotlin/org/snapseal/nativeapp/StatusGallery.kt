package org.snapseal.nativeapp

import android.content.Context
import android.content.SharedPreferences
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.view.*
import android.widget.*
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.core.view.isVisible
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import kotlinx.coroutines.*
import java.io.File
import java.io.InputStream
import java.util.UUID

private val statusPhotos = setOf("jpg", "jpeg", "png", "webp", "gif", "heic", "heif", "avif")
private val statusVideos = setOf("mp4", "3gp", "webm", "mkv", "mov", "m4v")

/** Skip hidden placeholders, incomplete files and documents whose declared type conflicts with the name. */
internal fun statusExtension(name: String, mime: String?, bytes: Long?): String? {
    if (name.isBlank() || name.trimStart().startsWith('.') || name.any { it == '/' || it == '\\' || it.isISOControl() } ||
        bytes == 0L) return null
    val ext = name.substringAfterLast('.', "").lowercase()
    val kind = when (ext) {
        in statusPhotos -> "image/"
        in statusVideos -> "video/"
        else -> return null
    }
    val type = mime.orEmpty().substringBefore(';').trim().lowercase()
    return ext.takeIf { type.isEmpty() || type == "application/octet-stream" ||
        type.startsWith(kind) || type == "application/mp4" && ext == "mp4" }
}

/** Read only the immediate children of the selected .Statuses folder. */
internal suspend fun statusItems(
    tree: DocumentFile, resolver: android.content.ContentResolver? = null
): List<Transfer> = withContext(Dispatchers.IO) {
    val folder = tree.statusFolder() ?: error("No se encontró la carpeta .Statuses.")
    check(folder.isDirectory && folder.canRead()) { "Carpeta no disponible." }
    val found = mutableListOf<Pair<Long, Transfer>>()
    fun add(uri: String, name: String, length: Long?, time: Long, mime: String? = null) {
        val ext = statusExtension(name, mime, length) ?: return
        val bytes = (length ?: 0).coerceAtLeast(0)
        val id = UUID.nameUUIDFromBytes("$uri\n$time\n$bytes".toByteArray()).toString()
        found += time to Transfer(id, name.substringBeforeLast('.'), "", Format(ext.uppercase(), "", false),
            Stage.DONE, 100, uri = uri, extension = ext, size = bytes.coerceAtLeast(0))
    }
    if (resolver == null || folder.uri.scheme != "content") {
        for (file in folder.listFiles()) {
            ensureActive()
            if (file.isFile) add(file.uri.toString(), file.name.orEmpty(), file.length(), file.lastModified())
        }
    } else {
        // A single query avoids repeated calls into the document provider per status.
        val root = folder.uri
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(root, DocumentsContract.getDocumentId(root))
        val projection = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED)
        checkNotNull(resolver.query(children, projection, null, null, null)).use { rows ->
            while (rows.moveToNext()) {
                ensureActive()
                val id = rows.getString(0)?.takeIf { it.isNotBlank() } ?: continue
                val mime = rows.getString(2)
                if (mime == Document.MIME_TYPE_DIR) continue
                val uri = DocumentsContract.buildDocumentUriUsingTree(root, id).toString()
                add(uri, rows.getString(1).orEmpty(), if (rows.isNull(3)) null else rows.getLong(3),
                    rows.getLong(4), mime)
            }
        }
    }
    found.sortedWith(compareByDescending<Pair<Long, Transfer>> { it.first }.thenBy { it.second.id })
        .map { it.second }.distinctBy { it.uri }
}

/** Only explicitly saved statuses leave a marker. No sender, name or source URI is stored. */
internal class StatusCopies(private val preferences: SharedPreferences, business: Boolean) {
    private val prefix = if (business) "business." else "personal."

    fun remember(original: Transfer, copy: Transfer) = rememberAll(listOf(original to copy))

    fun rememberAll(pairs: List<Pair<Transfer, Transfer>>) {
        if (pairs.isEmpty()) return
        preferences.edit {
            for ((original, copy) in pairs) {
                require(!copy.privateDownload && copy.stage == Stage.DONE && copy.uri.startsWith("content://"))
                putString(prefix + original.id, copy.id)
            }
        }
    }

    fun index(downloads: List<Transfer>): Map<String, Transfer> {
        val references = preferences.all.filterKeys { it.startsWith(prefix) }
        val byCopy = references.entries.associate { it.value to it.key.removePrefix(prefix) }
        val saved = linkedMapOf<String, Transfer>()
        for (item in downloads) {
            if (item.privateDownload || item.stage != Stage.DONE || !item.uri.startsWith("content://")) continue
            val original = byCopy[item.id] ?: continue
            saved[original] = item
        }
        if (saved.size != references.size) preferences.edit {
            references.keys.filterNot { it.removePrefix(prefix) in saved }.forEach { remove(it) }
        }
        return saved
    }
}

/** Publish directly from the granted source, without creating a second local working file. */
internal suspend fun Context.copySharedContent(
    item: Transfer,
    destination: String = prefs.getString("saveTree", "").orEmpty(),
    publish: suspend (String, String, String, Long, () -> InputStream) -> PublishedCopy =
        { name, mime, tree, bytes, source -> publishCheckedMedia(name, mime, tree, bytes, stream = source) }
): Transfer {
    require(!item.privateDownload && item.extension.matches(Regex("[a-z0-9]{2,8}")))
    val source = item.uri.toUri()
    if (source.scheme != "content") {
        // Internal scratch files are also used by the isolated instrumentation fixture.
        require(source.scheme == "file" && File(checkNotNull(source.path)).canonicalFile.startsWith(cacheDir.canonicalFile))
    }
    val title = fileTitle(item.title)
    val output = publish("$title.${item.extension}", item.mime, destination, item.size) {
        contentResolver.openInputStream(source) ?: error("El estado ya no está disponible.")
    }
    return Transfer(UUID.randomUUID().toString(), title, "", Format(item.extension.uppercase(), "", item.format.audio),
        Stage.DONE, 100, uri = output.uri.toString(), size = output.proof.bytes,
        extension = item.extension, destination = destination)
}

internal suspend fun Context.copySharedItem(item: Transfer): Transfer {
    val result = copySharedContent(item)
    withContext(NonCancellable + Dispatchers.Main.immediate) { app.queue.registerLocal(result) }
    return result
}

fun MainActivity.statusGallery() = showStatusGallery(DeviceStatusAccess(this))

/** Recent statuses and the independent saved album share a viewer but never a source grant. */
internal fun MainActivity.showStatusGallery(source: StatusAccess) {
    val screen = column()
    val toolbar = column()
    val head = column()
    val body = FrameLayout(this)
    val dock = FrameLayout(this)
    val bar = row()
    val update = label("", 14, blackInk, true).apply {
        setBackgroundColor(yellow)
        gravity = Gravity.CENTER
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        isVisible = false
    }
    val hideUpdate = Runnable { update.isVisible = false }
    var data = StatusAlbums()
    var business = false
    var unavailable = false
    var disposed = false
    var loaded = false
    var loadingJob: Job? = null
    var savingJob: Job? = null
    var generation = 0
    val positions = IntArray(2)

    fun name() = if (business) "WhatsApp Business" else "WhatsApp"
    fun target() = if (business) "com.whatsapp.w4b" else "com.whatsapp"
    fun launchApp() {
        val intent = packageManager.getLaunchIntentForPackage(target())
        if (intent == null || runCatching { startActivity(intent) }.isFailure)
            message(uiFormat("{0} no está instalado.", name()))
    }
    fun guide(detail: Boolean): View = statusGuide(name(), detail, unavailable,
        open = { if (detail) pop(); launchApp() },
        link = { if (detail) pop(); documents.statuses(business) })
    fun stopAnnouncement() {
        update.removeCallbacks(hideUpdate)
        update.isVisible = false
    }
    fun forgetSources() { data.originals.forEach { forgetMetadata(it.uri) } }
    fun sync(afterSave: Boolean = false) = data.updateSaved(source.saved(business), afterSave)
    lateinit var render: () -> Unit
    lateinit var load: (Boolean) -> Unit
    lateinit var browseAlbum: (Boolean) -> Unit

    fun save(values: List<Transfer>, onDone: () -> Unit = {}) {
        if (savingJob != null || disposed) return
        sync()
        val pending = values.distinctBy { it.id }.filterNot(data::saved)
        if (pending.isEmpty()) {
            message("Guardado en Mis archivos")
            render()
            onDone()
            return
        }
        val edition = business
        val owner = data
        val count = label("", 14, soft).apply { gravity = Gravity.CENTER }
        val progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = pending.size
        }
        val content = column().apply {
            put(heading("Guardando estados"), full, 50)
            put(progress, full, 6, left = 16, right = 16, top = 10)
            put(count, full, 46)
        }
        var dismissed = false
        sheet(content, pill("Cancelar", false) { pop() }) {
            dismissed = true
            savingJob?.cancel()
        }
        savingJob = lifecycleScope.launch(start = CoroutineStart.LAZY) {
            var cancelled = false
            try {
                source.save(edition, pending) { position ->
                    progress.progress = position
                    count.text = getString(R.string.items_count, position + 1, pending.size)
                }
                ensureActive()
            } catch (stop: CancellationException) {
                cancelled = true
                throw stop
            } catch (_: Exception) {
                // The source keeps completed copies. Rebuild from that index even after a partial failure.
            } finally {
                savingJob = null
                if (!disposed && !isFinishing && !isDestroyed && owner === data) {
                    sync(afterSave = true)
                    val complete = pending.count(data::saved)
                    progress.progress = complete
                    if (!dismissed && content.isAttachedToWindow) pop()
                    if (!cancelled) message(when {
                        complete == 0 -> "No se pudo guardar el archivo."
                        complete == 1 && pending.size == 1 -> "Estado guardado"
                        else -> uiFormat("{0} de {1} guardados en Mis archivos",
                            complete.toString(), pending.size.toString())
                    })
                    render()
                    onDone()
                }
            }
        }
        savingJob?.start()
    }

    fun preview(item: Transfer, fromAlbum: Boolean = data.album) {
        val session = data
        val items = if (fromAlbum && !session.album) source.saved(business).values.toList() else session.rows
        if (items.none { it.id == item.id }) return message("El estado ya no está disponible.")
        openLibraryGallery(item, items, StatusActions(name(), target(),
            saved = { fromAlbum || session.saved(it) }) { value, done ->
            if (session === data && !fromAlbum) save(listOf(value), done)
            else message("El estado ya no está disponible.")
        })
    }

    val grid = GridView(this)
    val pull = SwipeRefreshLayout(this).apply {
        addView(grid, full, full)
        setColorSchemeColors(yellow)
        setOnRefreshListener { load(true) }
    }
    fun selectPending() {
        data.selectAll(unsavedOnly = true)
        render()
    }
    val multiple = BatchDownloadButton(this, ::selectPending, ::selectPending, selection = true)
    var columns = 2
    var size = (resources.configuration.screenWidthDp - 32) / columns
    val adapter = object : BaseAdapter() {
        override fun getCount() = data.rows.size
        override fun getItem(position: Int) = data.rows[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, recycle: View?, parent: ViewGroup): View {
            val file = getItem(position)
            return statusTile(file, size, data.saved(file), data.selecting, data.selected(file),
                open = { preview(file) },
                toggle = { data.toggle(file); render() },
                saveOrOpen = {
                    val copy = data.existingCopy(file)
                    when {
                        data.album -> preview(file)
                        copy != null -> preview(copy, fromAlbum = true)
                        else -> save(listOf(file))
                    }
                })
        }
    }
    grid.apply {
        numColumns = columns
        verticalSpacing = dp(8)
        horizontalSpacing = dp(8)
        clipToPadding = false
        this.adapter = adapter
        addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
            val width = right - left
            if (width > 0 && width != oldRight - oldLeft) {
                val dpWidth = (width / resources.displayMetrics.density).toInt()
                columns = (dpWidth / 240).coerceIn(2, 5)
                size = ((dpWidth - 16) / columns - 8).coerceAtLeast(64)
                numColumns = columns
                adapter.notifyDataSetChanged()
            }
        }
    }

    fun chooseKind(kind: StatusAlbums.Kind) {
        stopAnnouncement()
        data.filter(kind)
        multiple.reset()
        render()
        grid.setSelection(0)
    }
    fun changeEdition(next: Boolean) {
        val inAlbum = data.album
        business = next
        forgetSources()
        data = StatusAlbums().apply { openSaved(inAlbum) }
        positions.fill(0)
        unavailable = false
        loaded = false
        multiple.reset()
        load(false)
        grid.setSelection(0)
    }
    fun showOptions() {
        val selection = data.rows.isNotEmpty()
        sheet(column().apply {
            put(option(R.drawable.ic_reload, "Actualizar") { pop(); load(true) })
            if (selection) {
                put(option(R.drawable.lib_select, "Seleccionar todo") {
                    pop()
                    data.selectAll()
                    render()
                })
                if (!data.album && data.pending.isNotEmpty()) {
                    put(option(R.drawable.ic_download, "Seleccionar sin guardar") { pop(); selectPending() })
                }
                put(option(R.drawable.lib_sort, "Orden de los estados",
                    if (data.newest) "Más recientes" else "Más antiguos") {
                    pop()
                    choices("Orden de los estados", listOf("Más recientes", "Más antiguos"),
                        if (data.newest) 0 else 1) {
                        data.sort(it == 0)
                        render()
                        grid.setSelection(0)
                    }
                })
            }
            put(option(R.drawable.site_whats, uiFormat("Abrir {0}", name())) { pop(); launchApp() })
            put(option(R.drawable.ic_folder, if (source.linked(business)) "Elegir otra carpeta" else "Seleccionar carpeta") {
                pop()
                documents.statuses(business)
            })
            if (source.linked(business)) put(option(R.drawable.ic_close, "Desvincular carpeta") {
                pop()
                val current = business
                sheet(column().apply {
                    put(label(uiFormat("¿Desvincular la carpeta de {0}?", name()), 18, ink, true, 3),
                        left = 16, right = 16, top = 10, bottom = 12)
                    put(uiLabel("Dejarás de ver los estados recientes de esta aplicación. Tus copias guardadas se conservarán.",
                        14, soft, lines = 5), left = 16, right = 16, bottom = 14)
                }, row().apply {
                    put(pill("Cancelar", false) { pop() }, 0, 44, 1f, right = 6)
                    put(pill("Desvincular") { pop(); source.unlink(current) }, 0, 44, 1f, left = 6)
                })
            })
        })
    }

    fun titleBar() {
        toolbar.removeAllViews()
        if (data.selecting) {
            val count = data.selectedCount
            val all = count == data.rows.size
            toolbar.put(row().apply {
                put(buttonIcon(R.drawable.ic_close, "Cancelar selección") { data.clear(); render() }, 46, 48)
                put(label(if (count == 1) uiText("1 seleccionado") else uiFormat("{0} seleccionados", count.toString()),
                    15, ink, true, 2), 0, full, 1f)
                put(buttonIcon(if (all) R.drawable.ic_check else R.drawable.lib_select,
                    if (all) "Ninguno" else "Seleccionar todo") {
                    if (all) data.clear() else data.selectAll()
                    render()
                }, 46, 48)
                put(buttonIcon(R.drawable.ic_share, "Compartir") { shareLocal(data.selection) }, 46, 48)
            }, full, 48)
        } else {
            val shortcut = if (data.album) buttonIcon(R.drawable.ic_history, "Estados recientes") {
                browseAlbum(false)
            } else buttonIcon(R.drawable.ic_download, "Guardados") { browseAlbum(true) }
            toolbar.put(topBar(if (data.album) "Guardados" else "Descargador de estados", shortcut,
                buttonIcon(R.drawable.lib_help, "Cómo guardar estados") { sheet(guide(true)) },
                buttonIcon(R.drawable.ic_more, "Opciones de estados", run = ::showOptions)), full, 48)
        }
    }

    fun emptyPage(): View = when {
        !data.album && (!source.linked(business) || unavailable) -> scroll(guide(false))
        !data.album && loadingJob != null -> loading()
        data.album && !data.hasCopies -> noResults("Aún no hay estados guardados.")
        data.kind != StatusAlbums.Kind.ALL -> column().apply {
            gravity = Gravity.CENTER
            put(uiLabel(if (data.kind == StatusAlbums.Kind.PHOTOS) "No hay fotos en este álbum."
                else "No hay vídeos en este álbum.", 15, soft, lines = 3).apply { gravity = Gravity.CENTER })
            put(pill("Ver todos los estados", false) { chooseKind(StatusAlbums.Kind.ALL) }, wrap, 44, top = 16)
        }
        else -> noResults(uiFormat("No hay estados recientes. Abre {0} y mira un estado.", name())) { load(true) }
    }

    render = {
        titleBar()
        head.removeAllViews()
        val linked = source.linked(business) && !unavailable
        if (!data.selecting) {
            head.put(choiceStrip(listOf("WhatsApp", "WhatsApp Business"), if (business) 1 else 0) {
                if (business != (it == 1)) changeEdition(it == 1)
            }, full, 44)
            if (linked || data.album || data.hasCopies) {
                val tabs = StatusAlbums.Kind.entries.map { it.label } +
                    if (data.album) emptyList() else listOf("Guardados")
                head.put(choiceStrip(tabs, data.kind.ordinal) { index ->
                    val kind = StatusAlbums.Kind.entries.getOrNull(index)
                    if (kind == null) browseAlbum(true) else chooseKind(kind)
                }, full, 44)
            }
        }
        val pending = if (data.album) 0 else data.pending.size
        multiple.view.isVisible = pending > 1 && !data.selecting && loadingJob == null
        multiple.show(pending, 0)
        val inset = dp(if (multiple.view.isVisible) 78 else 8)
        grid.setPadding(dp(12), dp(8), dp(12), inset)
        adapter.notifyDataSetChanged()
        if (data.rows.isNotEmpty()) {
            if (pull.parent !== body) {
                body.removeAllViews()
                body.place(pull)
            }
        } else {
            body.removeAllViews()
            body.place(emptyPage())
        }
        bar.removeAllViews()
        bar.isVisible = data.selecting
        if (data.selecting) {
            val remaining = data.selection.count { !data.saved(it) }
            bar.put(pill("Reenviar", remaining == 0) { shareLocal(data.selection, target()) }.apply {
                contentDescription = uiFormat("Reenviar a {0}", name())
            }, 0, 44, 1f, left = 16, right = if (remaining > 0) 5 else 16)
            if (remaining > 0) bar.put(pill(uiFormat("Guardar ({0})", remaining.toString())) {
                save(data.selection)
            }, 0, 44, 1f, left = 5, right = 16)
        }
    }

    load = fun(announce: Boolean) {
        if (disposed) return
        val version = ++generation
        loadingJob?.cancel()
        loadingJob = null
        stopAnnouncement()
        sync()
        if (data.album || !source.linked(business)) {
            if (!data.album) data.updateRecent(emptyList())
            pull.isRefreshing = false
            render()
            return
        }
        unavailable = false
        val edition = business
        val owner = data
        loadingJob = lifecycleScope.launch(start = CoroutineStart.LAZY) {
            try {
                val latest = source.read(edition)
                ensureActive()
                if (generation != version || disposed || owner !== data) return@launch
                val ids = latest.mapTo(hashSetOf()) { it.id }
                data.originals.filter { it.id !in ids }.forEach { forgetMetadata(it.uri) }
                val fresh = data.updateRecent(latest)
                loaded = true
                if (announce && fresh > 0 && !data.selecting) {
                    update.text = uiText(if (fresh == 1) "Se actualizó 1 estado" else "Se actualizaron $fresh estados")
                    update.isVisible = true
                    update.postDelayed(hideUpdate, 2500)
                    grid.setSelection(0)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (version == generation && !disposed) {
                    unavailable = true
                    loaded = false
                    forgetSources()
                    data.updateRecent(emptyList())
                }
            } finally {
                if (version == generation && !disposed) {
                    loadingJob = null
                    pull.isRefreshing = false
                    render()
                }
            }
        }
        render()
        loadingJob?.start()
    }
    browseAlbum = { show ->
        if (data.album != show) {
            positions[if (data.album) 1 else 0] = grid.firstVisiblePosition.coerceAtLeast(0)
            data.openSaved(show)
            multiple.reset()
            stopAnnouncement()
            if (show || !loaded) load(false) else {
                sync()
                render()
            }
            grid.setSelection(positions[if (show) 1 else 0].coerceAtMost(data.rows.lastIndex.coerceAtLeast(0)))
        }
    }

    screen.put(toolbar, full, 48)
    screen.put(head)
    screen.put(update, full, 40)
    dock.place(body)
    dock.place(multiple.view, wrap, 48, Gravity.BOTTOM or Gravity.END, 16, 18)
    screen.put(dock, full, 0, 1f)
    screen.put(bar, full, 62)
    val stopWatching = source.observe { changed ->
        if (!disposed && changed == business) changeEdition(business)
    }
    val focus = object : DefaultLifecycleObserver {
        private var returning = false
        override fun onPause(owner: LifecycleOwner) { returning = isTop(screen) }
        override fun onResume(owner: LifecycleOwner) {
            if (returning && isTop(screen)) load(true)
            returning = false
        }
    }
    lifecycle.addObserver(focus)
    push(screen, dispose = {
        disposed = true
        generation++
        lifecycle.removeObserver(focus)
        stopWatching()
        loadingJob?.cancel()
        savingJob?.cancel()
        stopAnnouncement()
        grid.adapter = null
        forgetSources()
    }, onBack = {
        when {
            data.selecting -> { data.clear(); render(); true }
            data.album -> { browseAlbum(false); true }
            else -> false
        }
    })
    load(false)
}
