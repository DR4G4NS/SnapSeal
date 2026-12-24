package org.snapseal.nativeapp

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import android.net.Uri
import android.text.InputType
import android.view.inputmethod.EditorInfo
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import java.io.InputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val VAULT_BG = 0xff171717.toInt()
private const val VAULT_CARD = 0xff2b2b2b.toInt()
private const val MUTED = 0xffb9b9b9.toInt()
private const val WHITE = Color.WHITE
private const val SECURE = WindowManager.LayoutParams.FLAG_SECURE
private const val PIN_SIZE = 6
private enum class PinStep { UNLOCK, CREATE, CONFIRM, CURRENT, CHANGE, REPEAT }

internal class VaultScreen(
    private val library: Library,
    private val storage: VaultStorage = library.activity.vaultStore,
    private val tries: SharedPreferences = library.activity.getSharedPreferences("vault-lock", Context.MODE_PRIVATE),
    private val available: () -> List<Transfer> = { library.storage.all() },
    private val readPublic: (Transfer) -> InputStream = { task ->
        library.activity.contentResolver.openInputStream(task.uri.toUri()) ?: error("Sin acceso")
    }
) : DefaultLifecycleObserver {
    private val activity = library.activity
    private val root = FrameLayout(activity).apply { setBackgroundColor(VAULT_BG) }
    private val secure = activity.window.attributes.flags and SECURE != 0
    private var session: VaultSession? = null
    private var listing = VaultListing(emptyList(), 0)
    private var work: Job? = null
    private var preview: VaultPlayer? = null
    private var fromPlayer: (() -> Unit)? = null
    private var gallery: VaultGallery? = null
    private var navigate: (() -> Unit)? = null
    private var disposeSearch: (() -> Unit)? = null
    private var incoming = emptyList<Transfer>()
    private var documents = emptyList<Uri>()
    private var kind = 1
    private var firstPhoto = 0
    private val positions = Array(4) { RowPosition() }
    private var pin = CharArray(PIN_SIZE)
    private var previous = CharArray(PIN_SIZE)
    private val selected = mutableSetOf<String>()

    fun show(items: List<Transfer> = emptyList(), documents: List<Uri> = emptyList()) {
        require(items.isEmpty() || documents.isEmpty())
        incoming = items.distinctBy { it.uri }
        this.documents = documents.distinct()
        activity.window.addFlags(SECURE)
        activity.lifecycle.addObserver(this)
        activity.push(root, ::dispose, {
            val go = navigate
            if (go == null) false else {
                go()
                true
            }
        })
        keypad(if (storage.ready) PinStep.UNLOCK else PinStep.CREATE)
    }

    private fun stopPreview() {
        preview?.dispose()
        preview = null
        fromPlayer = null
    }

    private fun page(view: View, back: (() -> Unit)? = null, audioHost: (() -> Unit)? = null) {
        val active = preview
        if (active != null && active.view !== view) {
            if (active.minimized && audioHost != null) fromPlayer = audioHost else stopPreview()
        }
        if (gallery?.view !== view) {
            gallery?.dispose()
            gallery = null
        }
        activity.hideKeyboard()
        navigate = back
        root.removeAllViews()
        root.place(view)
        preview?.takeIf { it.minimized }?.mini?.let { bar ->
            (view.layoutParams as FrameLayout.LayoutParams).bottomMargin = activity.dp(64)
            root.place(bar.view, full, 64, Gravity.BOTTOM)
        }
    }

    private fun closeSearch() {
        disposeSearch?.invoke()
        disposeSearch = null
    }

    private fun clear() {
        closeSearch()
        work?.cancel()
        gallery?.dispose()
        gallery = null
        stopPreview()
        navigate = null
        pin.fill('\u0000')
        previous.fill('\u0000')
        listing = VaultListing(emptyList(), 0)
        incoming = emptyList()
        documents = emptyList()
        selected.clear()
        session = null
        root.removeAllViews()
    }

    private fun dispose() {
        clear()
        activity.lifecycle.removeObserver(this)
        if (!secure) activity.window.clearFlags(SECURE)
    }

    override fun onStop(owner: LifecycleOwner) {
        if (activity.isTop(root)) activity.pop()
        else {
            clear()
            keypad(if (storage.ready) PinStep.UNLOCK else PinStep.CREATE)
        }
    }

    private fun topBar(title: String, tools: LinearLayout.() -> Unit = {}) = with(activity) {
        row().apply {
            put(buttonIcon(R.drawable.ic_back, "Atrás", WHITE) { back() }, 48, 48)
            put(uiLabel(title, 18, WHITE, true), 0, full, 1f, left = 6)
            tools()
            gap(6)
        }
    }

    private fun busy(text: String): android.widget.TextView {
        val status = activity.uiLabel(text, 15, WHITE, true, 2)
        page(activity.column().apply {
            gravity = Gravity.CENTER
            put(activity.spinner(), 42, 42)
            put(status, wrap, wrap, top = 18)
            put(activity.uiLabel("Cancelar", 14, MUTED).apply {
                gravity = Gravity.CENTER
                action { activity.pop() }
            }, 140, 48, top = 12)
        })
        return status
    }

    private fun keypad(step: PinStep, feedback: String = ""): Unit = with(activity) {
        pin.fill('\u0000')
        var entered = 0
        val changing = step in setOf(PinStep.CURRENT, PinStep.CHANGE, PinStep.REPEAT)
        val title = when (step) {
            PinStep.UNLOCK -> "Introduce tu PIN"
            PinStep.CREATE -> "Crea un PIN de 6 cifras"
            PinStep.CURRENT -> "Introduce el PIN actual"
            PinStep.CHANGE -> "Elige un PIN nuevo"
            PinStep.CONFIRM, PinStep.REPEAT -> "Confirma el PIN"
        }
        val dots = row().apply { gravity = Gravity.CENTER }
        val status = uiLabel(feedback, 13, yellow, lines = 2).apply {
            gravity = Gravity.CENTER
        }
        fun update() {
            dots.removeAllViews()
            for (index in 0 until PIN_SIZE) dots.put(View(activity).apply {
                background = shape(if (index < entered) yellow else 0xff555555.toInt(), 6)
            }, 12, 12, left = 7, right = 7)
            dots.contentDescription = uiFormat("{0} de {1} dígitos", entered.toString(), PIN_SIZE.toString())
        }
        fun digit(value: Int) {
            if (entered >= PIN_SIZE) return
            val remaining = tries.getLong("until", 0) - System.currentTimeMillis()
            if (remaining > 0 && step in setOf(PinStep.UNLOCK, PinStep.CURRENT)) {
                status.text = getString(R.string.lib_retry_delay, 1 + remaining / 1000)
                return
            }
            status.text = ""
            pin[entered++] = ('0'.code + value).toChar()
            update()
            if (entered == PIN_SIZE) processPin(step)
        }
        update()
        val body = column().apply {
            gravity = Gravity.CENTER_HORIZONTAL
            pad(16, 16)
            put(icon(R.drawable.lib_lock, yellow), 46, 46)
            put(uiLabel(title, 21, WHITE, true, 2).apply { gravity = Gravity.CENTER }, top = 20)
            put(dots, full, 44, top = 10)
            put(status, full, 42)
            for (i in 0..3) put(row().apply {
                gravity = Gravity.CENTER
                for (j in 0..2) {
                    val number = i * 3 + j + 1
                    val key = when (number) {
                        10 -> View(activity)
                        12 -> buttonIcon(R.drawable.lib_backspace, "Borrar dígito", WHITE) {
                            if (entered > 0) pin[--entered] = '\u0000'
                            update()
                        }.apply { pad(16, 16) }
                        else -> label((number % 11).toString(), 28, WHITE).apply {
                            gravity = Gravity.CENTER
                            background = shape(VAULT_CARD, 30)
                            action { digit(number % 11) }
                        }
                    }
                    put(key, 60, 60, left = 14, right = 14)
                }
            }, full, 72)
            put(uiLabel("El PIN no se puede recuperar. Si lo olvidas, borras los datos o " +
                "desinstalas SnapSeal, perderás el acceso a los archivos privados.",
                13, MUTED, lines = 6).apply { gravity = Gravity.CENTER }, top = 18)
        }
        page(column().apply {
            put(topBar(if (changing) "Cambiar PIN" else "Bóveda"), full, 52)
            put(scroll(body), full, 0, 1f)
        }, if (changing) ({ previous.fill('\u0000'); home() }) else null)
    }

    private fun processPin(step: PinStep) {
        if (step == PinStep.CREATE || step == PinStep.CHANGE) {
            previous.fill('\u0000')
            previous = pin.copyOf()
            keypad(if (step == PinStep.CREATE) PinStep.CONFIRM else PinStep.REPEAT)
            return
        }
        if ((step == PinStep.CONFIRM || step == PinStep.REPEAT) && !pin.contentEquals(previous)) {
            previous.fill('\u0000')
            keypad(if (step == PinStep.CONFIRM) PinStep.CREATE else PinStep.CHANGE, "Los PIN no coinciden.")
            return
        }
        val value = pin.copyOf()
        pin.fill('\u0000')
        previous.fill('\u0000')
        busy("Preparando la Bóveda…")
        work = activity.lifecycleScope.launch {
            try {
                val current = session
                session = withContext(Dispatchers.IO) {
                    when (step) {
                        PinStep.CONFIRM -> storage.create(value)
                        PinStep.REPEAT -> checkNotNull(current).also { storage.changePin(it, value) }
                        else -> storage.unlock(value)
                    }
                }
                tries.edit { clear() }
                if (step == PinStep.CURRENT) {
                    keypad(PinStep.CHANGE)
                    return@launch
                }
                if (step == PinStep.REPEAT) activity.message("PIN actualizado")
                if (step == PinStep.CONFIRM) activity.message("Bóveda configurada")
                reload()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                if (step == PinStep.UNLOCK || step == PinStep.CURRENT) {
                    val failed = tries.getInt("errors", 0) + 1
                    val until = if (failed >= 5) System.currentTimeMillis() +
                        30_000L * (failed - 4).coerceAtMost(10) else 0L
                    tries.edit {
                        putInt("errors", failed)
                        putLong("until", until)
                    }
                    keypad(step, "PIN incorrecto o clave del dispositivo no disponible.")
                } else {
                    keypad(if (storage.ready) PinStep.UNLOCK else PinStep.CREATE,
                        "No se pudo guardar el PIN.")
                }
            } finally { value.fill('\u0000') }
        }
    }

    private suspend fun reload(after: () -> Unit = ::home) {
        val current = session ?: return
        listing = withContext(Dispatchers.IO) { storage.list(current) }
        selected.clear()
        val pending = incoming
        val picked = documents
        incoming = emptyList()
        documents = emptyList()
        when {
            picked.isNotEmpty() -> {
                // Only inspect the chosen documents after reauthentication.
                // Never save the grant or register the source in the public library.
                val local = library.storage
                val files = withContext(Dispatchers.IO) {
                    picked.mapNotNull { uri ->
                        try { local.bind(uri, persist = false) }
                        catch (cancel: CancellationException) { throw cancel }
                        catch (_: Exception) { null }
                    }
                }
                if (files.isEmpty()) {
                    activity.message("Elige vídeos, música o imágenes con acceso de lectura.")
                    after()
                } else confirmImport(files, copyOnly = true, requested = picked.size)
            }
            pending.isNotEmpty() -> confirmImport(pending)
            else -> after()
        }
    }

    private fun refreshFiles() {
        if (session == null || !activity.isTop(root)) return
        busy("Actualizando…")
        work = activity.lifecycleScope.launch { reload() }
    }

    private fun home(): Unit = with(activity) {
        closeSearch()
        if (session == null) return@with
        val groups = (1..3).map { type -> listing.entries.filter { it.task.matchesKind(type) } }
        if (selected.isNotEmpty()) {
            selection(groups[kind - 1])
            return@with
        }
        val select = buttonIcon(R.drawable.lib_select, "Seleccionar todo", WHITE) {
            val current = groups[kind - 1]
            if (current.isNotEmpty()) {
                selected.addAll(current.map { it.task.id })
                home()
            }
        }
        fun showSelect(type: Int) {
            select.visibility = if (groups[type - 1].isEmpty()) View.GONE else View.VISIBLE
        }
        val tabs = VaultTabs(activity, kind, pageFor = { type ->
            val rows = groups[type - 1]
            if (rows.isEmpty()) emptyMedia() else mediaPage(rows, type, selecting = false)
        }, changed = {
            kind = it
            showSelect(it)
        })
        tabs.update(groups.map { it.size })
        showSelect(kind)
        val content = column().apply {
            put(topBar("Bóveda") {
                if (listing.entries.isNotEmpty()) put(
                    buttonIcon(R.drawable.ic_search, "Buscar archivos", WHITE) { localSearch() }, 46, 46)
                put(select, 46, 46)
                put(buttonIcon(R.drawable.ic_more, "Ajustes de la Bóveda", WHITE) { settings() }, 46, 46)
            }, full, 48)
            if (listing.unreadable > 0) put(uiLabel(
                "Hay ${fileCount(listing.unreadable)} sin acceso. Se conservará el contenido en la Bóveda.",
                13, yellow, lines = 4), left = 16, top = 8, right = 16)
            put(tabs.view, full, 0, 1f)
        }
        val container = VaultFloat(activity, content, ::chooseItems) { action -> navigate = action }
        page(container.view, audioHost = ::home)
    }

    private fun emptyMedia(): View = with(activity) {
        scroll(column().apply {
            gravity = Gravity.CENTER
            pad(24, 12)
            put(FrameLayout(activity).apply {
                background = shape(VAULT_CARD, 55)
                place(icon(R.drawable.lib_lock, yellow), 56, 56)
            }, 110, 110)
            put(uiLabel("Protege tus archivos privados", 18, WHITE, true, 2).apply {
                gravity = Gravity.CENTER
            }, top = 20)
            put(uiLabel("Los archivos en la Bóveda no se verán en la pestaña Reproducir.",
                14, MUTED, lines = 4).apply { gravity = Gravity.CENTER }, top = 10)
        })
    }

    private fun mediaPage(rows: List<VaultEntry>, type: Int, selecting: Boolean): View = with(activity) {
        fun selectEntry(entry: VaultEntry) {
            kind = type
            toggle(entry)
        }
        fun openEntry(entry: VaultEntry) {
            kind = type
            if (selecting) toggle(entry) else preview(entry)
        }
        val list = if (type == 3) {
            val photos = rows.map { entry ->
                LocalPhoto(entry.task, entry::open, { selectEntry(entry) }, { openEntry(entry) })
            }
            privatePhotos(photos, selected, firstPhoto) { firstPhoto = it }
        } else {
            val options: ((VaultEntry) -> Unit)? = if (selecting) null else ::entryActions
            val adapter = VaultRows(activity, positions[type], selected, ::selectEntry, ::openEntry, options)
            adapter.update(rows)
            adapter.view
        }
        vaultList(list, if (selecting) null else ::refreshFiles)
    }

    private fun selection(rows: List<VaultEntry>): Unit = with(activity) {
        val chosen = rows.filter { it.task.id in selected }
        fun exit() {
            selected.clear()
            home()
        }
        if (chosen.isEmpty()) return@with exit()
        page(column().apply {
            put(row().apply {
                put(buttonIcon(R.drawable.ic_close, "Cancelar selección", WHITE, ::exit), 48, 48)
                put(label(getString(R.string.lib_count_selected, chosen.size), 18, WHITE, true),
                    0, full, 1f, left = 8)
                val all = chosen.size == rows.size
                put(buttonIcon(if (all) R.drawable.ic_check else R.drawable.lib_select,
                    if (all) "Ninguno" else "Seleccionar todo", if (all) yellow else WHITE) {
                    if (all) exit() else {
                        selected.addAll(rows.map { it.task.id })
                        home()
                    }
                }, 48, 48, right = 4)
            }, full, 48)
            put(mediaPage(rows, kind, selecting = true), full, 0, 1f)
            put(row().apply {
                put(pill("Eliminar", false) { confirmDelete(chosen) }.apply {
                    setTextColor(WHITE)
                    background = shape(VAULT_CARD, 24)
                }, 0, 44, 1f, left = 16, right = 8)
                put(pill("Desbloquear") { confirmRestore(chosen) }, 0, 44, 1f, left = 8, right = 16)
            }, full, 76)
        }, ::exit)
    }

    // Keep private actions inside the same secure root. An ordinary sheet would
    // outlive the unlock session if Android stopped the activity underneath it.
    private fun entryActions(entry: VaultEntry): Unit = with(activity) {
        page(column().apply {
            put(topBar("Detalles"), full, 48)
            put(scroll(column().apply {
                put(label(entry.task.localName, 16, WHITE, true, 4), left = 16, right = 16, top = 16)
                put(label(bytesText(entry.task.size), 13, MUTED), left = 16, top = 6, bottom = 20)
                fun optionRow(icon: Int, name: String, run: () -> Unit) {
                    put(row().apply {
                        put(icon(icon, WHITE), 24, 24, left = 16)
                        put(uiLabel(name, 14, WHITE), 0, full, 1f, left = 16)
                        action(run)
                    }, full, 48)
                }
                optionRow(R.drawable.ic_play, "Vista previa") { preview(entry) }
                optionRow(R.drawable.lib_select, "Seleccionar varios") { toggle(entry) }
                optionRow(R.drawable.lib_lock, "Desbloquear") { confirmRestore(listOf(entry)) }
                optionRow(R.drawable.ic_trash, "Eliminar") { confirmDelete(listOf(entry)) }
            }), full, 0, 1f)
        }, ::home)
    }

    // Keep private queries in this FLAG_SECURE page. Never pass them to online
    // search, recent searches, or a public thumbnail/metadata cache.
    private fun localSearch(): Unit = with(activity) {
        closeSearch()
        val query = field("Buscar archivos locales").apply {
            setTextColor(WHITE)
            setHintTextColor(MUTED)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            setOnEditorActionListener { _, _, _ -> hideKeyboard(); true }
        }
        val bar = row()
        val chosen = linkedSetOf<String>()
        val empty = uiLabel("Sin resultados", 15, MUTED).apply { gravity = Gravity.CENTER }
        lateinit var results: VaultRows
        val body = column()
        var names: VaultSearch<VaultEntry>? = VaultSearch { it.task }
        var scan: Job? = null
        var source: VaultListing? = null
        var visible = LibraryHits<VaultEntry>()
        fun renderResults(reset: Boolean = false) {
            val rows = visible.items
            val marked = if (chosen.isEmpty()) emptyList() else rows.filter { it.task.id in chosen }
            empty.visibility = if (rows.isEmpty()) View.VISIBLE else View.GONE
            results.view.visibility = if (rows.isEmpty()) View.GONE else View.VISIBLE
            results.update(rows, reset, visible.sections)
            bar.removeAllViews()
            bar.visibility = if (marked.isEmpty()) View.GONE else View.VISIBLE
            if (marked.isNotEmpty()) {
                bar.put(buttonIcon(R.drawable.ic_close, "Cancelar selección", WHITE) {
                    chosen.clear()
                    renderResults()
                }, 48, 48, left = 8)
                bar.put(pill("Desbloquear") { confirmRestore(marked) }, 0, 46, 1f, left = 8)
                bar.put(buttonIcon(R.drawable.ic_trash, "Eliminar", WHITE) { confirmDelete(marked) },
                    48, 48, left = 12, right = 16)
            }
        }
        fun filterResults() {
            val index = names ?: return
            scan?.cancel()
            source = null
            chosen.clear()
            // Suppress actions on stale matches while the next scan runs.
            results.view.visibility = View.GONE
            bar.visibility = View.GONE
            empty.visibility = View.GONE
            val entries = listing
            val text = query.text.toString().trim()
            scan = lifecycleScope.launch {
                val found = index.find(entries.entries, text)
                if (session == null || names !== index || listing !== entries ||
                    query.text.toString().trim() != text) return@launch
                source = entries
                visible = found
                renderResults(reset = true)
            }
        }
        fun showResults() {
            if (names == null || session == null) return
            page(body, ::home, ::showResults)
            if (source === listing) renderResults() else filterResults()
        }
        fun toggleResult(entry: VaultEntry) {
            if (!chosen.add(entry.task.id)) chosen.remove(entry.task.id)
            renderResults()
        }
        results = VaultRows(activity, RowPosition(), chosen, toggle = ::toggleResult, open = { entry ->
                if (source === listing) {
                    if (chosen.isEmpty()) preview(entry, ::showResults, visible.items)
                    else toggleResult(entry)
                }
            })
        body.put(row().apply {
            put(buttonIcon(R.drawable.ic_back, "Atrás", WHITE) { back() }, 48, 48)
            put(query, 0, 48, 1f)
            put(buttonIcon(R.drawable.ic_close, "Borrar búsqueda", WHITE) { query.setText("") }, 48, 48)
        }, full, 54)
        body.put(empty, full, 96)
        body.put(vaultList(results.view), full, 0, 1f)
        body.put(bar, full, 72)
        val watcher = query.doAfterTextChanged { filterResults() }
        disposeSearch = {
            scan?.cancel()
            scan = null
            query.removeTextChangedListener(watcher)
            query.text?.clear()
            names = null
            source = null
            chosen.clear()
            visible = LibraryHits()
            results.update(emptyList(), reset = true)
            bar.removeAllViews()
        }
        showResults()
        query.showKeyboard()
    }

    private fun toggle(entry: VaultEntry) {
        if (!selected.add(entry.task.id)) selected.remove(entry.task.id)
        home()
    }

    private fun preview(
        entry: VaultEntry, returnTo: () -> Unit = ::home, scope: List<VaultEntry> = listing.entries
    ) {
        if (entry.task.image) {
            val photos = scope.filter { it.task.image }
            fun resumePhoto(current: VaultEntry) {
                // An operation reloads the encrypted directory. Match only the
                // previous gallery's IDs, never a new or nonmatching search hit.
                if (session == null) return
                val fresh = listing.entries.associateBy { it.task.id }
                val remaining = photos.mapNotNull { fresh[it.task.id] }
                if (remaining.isEmpty()) returnTo() else {
                    val position = photos.indexOf(current).coerceIn(0, remaining.lastIndex)
                    preview(fresh[current.task.id] ?: remaining[position], returnTo, remaining)
                }
            }
            val viewer = VaultGallery(activity, photos, entry, returnTo,
                unlock = { photo -> confirmRestore(listOf(photo)) { resumePhoto(photo) } },
                delete = { photo -> confirmDelete(listOf(photo)) { resumePhoto(photo) } })
            gallery = viewer
            page(viewer.view, returnTo)
            return
        }
        stopPreview()
        fromPlayer = returnTo
        val player = VaultPlayer(activity, entry, scope, leave = {
            val destination = fromPlayer
            stopPreview()
            destination?.invoke()
        }, minimize = { fromPlayer?.invoke() }, expand = {
            preview?.let { page(it.view, it::back) }
        })
        preview = player
        page(player.view, player::back)
        player.start()
    }

    private fun settings(): Unit = with(activity) {
        page(column().apply {
            put(topBar("Ajustes de la Bóveda"), full, 54)
            fun item(id: Int, name: String, run: () -> Unit) {
                put(row().apply {
                    put(icon(id, WHITE), 24, 24, left = 16)
                    put(uiLabel(name, 15, WHITE), 0, full, 1f, left = 16)
                    action(run)
                }, full, 56)
            }
            item(R.drawable.lib_lock, "Cambiar PIN") { keypad(PinStep.CURRENT) }
            item(R.drawable.ic_reload, "Actualizar archivos", ::refreshFiles)
            item(R.drawable.ic_close, "Cerrar la Bóveda") { pop() }
            put(uiLabel("Los archivos están cifrados en este dispositivo. Desbloquéalos antes de " +
                "borrar datos, desinstalar la aplicación o cambiar de teléfono.",
                14, MUTED, lines = 8), top = 24, left = 16, right = 16)
        }, ::home)
    }

    private fun chooseItems(initial: Int): Unit = with(activity) {
        closeSearch()
        val choices = LibraryChoices(available())
        val search = field("Buscar en Mis archivos").apply {
            setTextColor(WHITE)
            setHintTextColor(MUTED)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            setOnEditorActionListener { _, _, _ -> hideKeyboard(); true }
        }
        val done = pill("Bloquear") {
            val selection = choices.chosen()
            if (selection.isNotEmpty()) {
                closeSearch()
                confirmImport(selection)
            } else message("Elige al menos un archivo.")
        }
        val groups = (1..3).map { type -> choices.items.filter { it.matchesKind(type) } }
        var visible = groups
        var tab = initial
        lateinit var update: () -> Unit
        lateinit var lists: List<LibraryCheckRows<Transfer>>
        lateinit var gridRows: BaseAdapter
        // Build readers for visible cells only. The picker uses the original
        // URI for selection, while encrypted files are keyed by vault ID.
        val photos = object : AbstractList<LocalPhoto>() {
            override val size get() = visible[2].size
            override fun get(index: Int): LocalPhoto {
                val item = visible[2][index]
                val toggle = {
                    choices.toggle(item)
                    update()
                }
                return LocalPhoto(item, { readPublic(item) }, toggle, toggle)
            }
        }
        val grid = privatePhotos(photos, choices.selected, 0, picking = true) {}
        gridRows = grid.adapter as BaseAdapter
        val select = buttonIcon(R.drawable.lib_select, "Seleccionar todo", WHITE) {
            choices.toggleVisible(visible[tab - 1])
            update()
        }
        update = {
            if (tab == 3) grid.refreshPhotoChecks(choices.selected) else lists[tab - 1].refreshChecks()
            val count = choices.selected.size
            done.text = uiText(if (count == 0) "Bloquear" else "Bloquear ($count)")
            done.isEnabled = count != 0
            done.alpha = if (count == 0) .45f else 1f
            val rows = visible[tab - 1]
            val all = rows.isNotEmpty() && rows.all { it.uri in choices.selected }
            select.visibility = if (rows.isNotEmpty()) View.VISIBLE else View.GONE
            select.setImageResource(if (all) R.drawable.ic_check else R.drawable.lib_select)
            select.setColorFilter(if (all) yellow else WHITE)
            select.contentDescription = uiText(if (all) "Ninguno" else "Seleccionar todo")
        }
        lists = List(2) {
            LibraryCheckRows<Transfer>(activity, true, task = { it },
                checked = { it.uri in choices.selected }, toggle = {
                    choices.toggle(it)
                    update()
                })
        }
        val panels = (lists.map { it.list } + grid).map { rows ->
            FrameLayout(activity).apply {
                place(vaultList(rows))
                val empty = uiLabel("Sin resultados", 15, MUTED).apply { gravity = Gravity.CENTER }
                place(empty)
                rows.emptyView = empty
            }
        }
        val tabs = VaultTabs(activity, tab, pageFor = { panels[it - 1] }, changed = {
            tab = it
            update()
        })
        val names = LibrarySearch()
        var scan: Job? = null
        fun render(rows: List<List<Transfer>>) {
            visible = rows
            lists.forEachIndexed { index, adapter -> adapter.update(visible[index], reset = true) }
            gridRows.notifyDataSetChanged()
            grid.setSelection(0)
            tabs.update(visible.map { it.size })
            tabs.view.visibility = View.VISIBLE
            update()
        }
        val watcher = search.doAfterTextChanged {
            scan?.cancel()
            val term = search.text.toString().trim()
            if (term.isEmpty()) render(groups) else {
                tabs.view.visibility = View.INVISIBLE
                select.visibility = View.INVISIBLE
                scan = lifecycleScope.launch {
                    val found = names.find(choices.items, term, grouped = false).items
                    if (session != null && search.text.toString().trim() == term) {
                        render((1..3).map { kind -> found.filter { it.matchesKind(kind) } })
                    }
                }
            }
        }
        disposeSearch = {
            scan?.cancel()
            search.removeTextChangedListener(watcher)
            search.text?.clear()
        }
        render(groups)
        page(column().apply {
            put(topBar("Seleccionar archivos") { put(select, 46, 46) }, full, 48)
            put(search, full, 46, left = 16, right = 16)
            put(tabs.view, full, 0, 1f)
            put(uiLabel("Añadir archivos locales", 14, yellow, true).apply {
                gravity = Gravity.CENTER
                action { pop(); library.chooseVaultDocuments() }
            }, full, 48, left = 16, right = 16)
            if (choices.items.isNotEmpty()) put(done, full, 44, left = 16, right = 16, bottom = 16)
        }, ::home)
    }

    private fun confirm(
        title: String, info: String, button: String,
        useDownloads: (() -> Unit)? = null, cancelled: () -> Unit = ::home,
        apply: () -> Unit
    ): Unit = with(activity) {
        page(column().apply {
            put(topBar("Bóveda"), full, 54)
            put(scroll(column().apply {
                gravity = Gravity.CENTER
                pad(24, 24)
                put(icon(R.drawable.lib_lock, yellow), 54, 54)
                put(uiLabel(title, 18, WHITE, true, 3).apply { gravity = Gravity.CENTER }, top = 18)
                put(uiLabel(info, 14, MUTED, lines = 12).apply { gravity = Gravity.CENTER }, top = 12)
                put(pill(button, run = apply), full, 46, top = 28)
                if (useDownloads != null) put(uiLabel("Usar Descargas/SnapSeal", 15, yellow, true).apply {
                    gravity = Gravity.CENTER
                    action(useDownloads)
                }, full, 48, top = 8)
                put(uiLabel("Cancelar", 15, WHITE).apply {
                    gravity = Gravity.CENTER
                    action(cancelled)
                }, full, 48, top = 8)
            }), full, 0, 1f)
        }, cancelled)
    }

    private fun confirmImport(items: List<Transfer>, copyOnly: Boolean = false, requested: Int = items.size) {
        val moving = if (copyOnly) emptySet() else items.filter(library.storage::owned).mapTo(hashSetOf()) { it.uri }
        val owned = moving.size
        val info = listOfNotNull(
            if (items.size < requested) activity.getString(R.string.items_count, items.size, requested) else null,
            when (owned) {
                0 -> null
                1 -> "Se cifrará una descarga y se eliminará el original público."
                else -> "Se cifrarán $owned descargas y se eliminarán los originales públicos."
            },
            when {
                copyOnly -> "Se conservarán los originales en su carpeta."
                owned != items.size -> "Se copiarán los archivos externos y se quitarán sus vínculos. " +
                    "Sus originales seguirán visibles fuera de la Bóveda."
                else -> null
            },
            "Para recuperarlos necesitarás tu PIN."
        ).joinToString(" ") { activity.uiText(it) }
        confirm("¿Bloquear ${fileCount(items.size)}?", info, "Bloquear") {
            val current = session ?: return@confirm
            kind = when {
                items.first().image -> 3
                items.first().format.audio -> 2
                else -> 1
            }
            process(items, "Cifrando…") { file ->
                val move = file.uri in moving
                check(!move || library.storage.owned(file))
                var proof: CopyProof? = null
                storage.save(file, current, onVerified = { proof = it }) { readPublic(file) }
                if (move) discardOriginal(file, checkNotNull(proof))
                else if (!copyOnly) unlink(file)
            }
        }
    }

    private fun confirmRestore(entries: List<VaultEntry>, after: () -> Unit = ::home) {
        fun restore(original: Boolean) {
            process(entries, "Desbloqueando…", after) { entry ->
                val restored = activity.publishLocal(entry.task, original, stream = entry::open)
                queueAddition(restored, entry::erase)
            }
        }
        val custom = entries.any { it.task.destination.isNotEmpty() }
        val info = if (custom) "Se recuperarán en las carpetas originales o en Descargas/SnapSeal si no " +
            "tenían carpeta asignada. Si ya no hay permiso, el archivo seguirá en la Bóveda."
        else "Se moverán a Descargas/SnapSeal y volverán a estar visibles en Mis archivos."
        confirm("¿Desbloquear ${fileCount(entries.size)}?", info,
            if (custom) "Usar carpeta original" else "Desbloquear",
            useDownloads = if (custom) ({ restore(false) }) else null, cancelled = after) { restore(custom) }
    }

    private fun confirmDelete(entries: List<VaultEntry>, after: () -> Unit = ::home) {
        confirm("¿Eliminar ${fileCount(entries.size)}?", "Se eliminarán definitivamente. " +
            "Los archivos privados no pasan por la Papelera.", "Eliminar", cancelled = after) {
            process(entries, "Eliminando…", after) { entry -> withContext(Dispatchers.IO) { entry.erase() } }
        }
    }

    private fun <T> process(
        items: List<T>, text: String, after: () -> Unit = ::home, run: suspend FileBatch.(T) -> Unit
    ) {
        val status = busy(text)
        work = activity.lifecycleScope.launch {
            val completion = library.runBatch(items, progress = { index ->
                status.text = activity.getString(R.string.lib_operation_progress, activity.uiText(text), index + 1, items.size)
            }, operation = run)
            library.refresh()
            val error = completion.message(activity)
            if (error.isNotEmpty()) activity.message(error)
            reload(after)
        }
    }
}
