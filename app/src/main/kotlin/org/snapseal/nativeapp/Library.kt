package org.snapseal.nativeapp

import android.net.Uri
import android.content.Context
import android.content.SharedPreferences
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import android.view.View
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

class Library(internal val activity: MainActivity) {
    internal val storage by lazy(LazyThreadSafetyMode.NONE) { LibraryFiles(activity) }
    // These helpers register ActivityResult launchers. They must stay eager and
    // retain their registration order, including on recreation.
    internal val tags = LibraryTags(this)
    internal val exchanges = PlaylistFiles(this)
    internal val copies = LibraryCopies(this)
    private var displayedTrack: Pair<String?, Boolean>? = null
    private val queue by lazy(LazyThreadSafetyMode.NONE) { LibraryQueue(activity, storage.transfers) }
    private val observers = mutableSetOf<() -> Unit>()
    private val home by lazy(LazyThreadSafetyMode.NONE) {
        LibraryPage(this, { activity.uiText("Descargado") }, storage::all, main = true)
    }
    private val content = lazy(LazyThreadSafetyMode.NONE) {
        activity.column().apply {
            put(queue.header)
            put(home.view, full, 0, 1f)
        }
    }
    val view: View get() = content.value
    internal val created get() = content.isInitialized()
    // The initial select() during onCreate adds the view before the window is
    // attached. Notifications must be able to reveal a file at that point.
    private val showing get() = created && view.parent != null

    private val openDocuments = activity.registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris -> linkDocuments(uris) }

    private val tree = activity.registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) activity.lifecycleScope.launch {
            try {
                val folder = storage.bindTree(uri)
                storage.register(folder)
                refresh()
                browse(folder)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                activity.message("No se pudo vincular la carpeta.")
            }
        }
    }

    // A distinct key keeps direct vault imports separate from public links
    // across Activity recreation. No unlocked vault or PIN survives the picker.
    private val vaultDocuments = activity.activityResultRegistry.register(
        "org.snapseal.nativeapp.vault-documents", activity, ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) VaultScreen(this).show(documents = uris)
    }

    internal fun chooseVaultDocuments() {
        runCatching { vaultDocuments.launch(arrayOf("audio/*", "video/*", "image/*")) }
            .onFailure { activity.message("No hay un selector de archivos disponible.") }
    }

    private val redraw = Runnable { refresh() }
    private var observing = false

    private fun observeChanges() {
        if (observing) return
        observing = true
        val anchor = activity.window.decorView
        val lists = activity.getSharedPreferences("local-playlists", Context.MODE_PRIVATE)
        val changes = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
            if (showing || observers.isNotEmpty()) {
                anchor.removeCallbacks(redraw)
                anchor.post(redraw)
            }
        }
        lists.registerOnSharedPreferenceChangeListener(changes)
        activity.lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) {
                anchor.removeCallbacks(redraw)
                lists.unregisterOnSharedPreferenceChangeListener(changes)
            }
        })
        activity.lifecycleScope.launch {
            val feed = activity.app.queue.items
            var previous = feed.value
            var done = storage.downloaded()
            feed.collect {
                // The first render already reads this same StateFlow snapshot.
                if (previous === it) return@collect
                previous = it
                if (!showing && observers.isEmpty()) return@collect
                val current = storage.downloaded()
                if (current !== done) {
                    done = current
                    refresh()
                } else if (showing) queue.refresh()
            }
        }
    }

    fun updatePlayback() {
        val active = PlaybackService.instance
        val status = active?.current?.local?.uri to (active?.player?.isPlaying == true)
        if (status == displayedTrack) return
        displayedTrack = status
        refresh()
    }

    fun refresh() {
        if (!showing && observers.isEmpty()) return
        observeChanges()
        if (showing) {
            queue.refresh()
            home.render()
        }
        observers.toList().forEach { it() }
    }

    internal fun observe(body: View, dispose: () -> Unit = {}, update: () -> Unit) {
        observeChanges()
        observers += update
        activity.push(body, {
            observers -= update
            dispose()
        })
        update()
    }

    /** The caller selects Reproducir first. Never match private or unfinished work by title. */
    internal fun revealFile(task: Transfer): Boolean = home.revealFile(task)

    fun openQueue() = queue.open()
    fun openVault() = VaultScreen(this).show()
    fun openTrash() = LibraryTrash(this).show()
    fun openHistory() = openPlaylist(HISTORY)
    fun openPlaylists() = showPlaylists()
    fun openFolders() = showFolders()

    fun selectFilter(i: Int) {
        if (i == 3) openQueue() else home.selectKind(i.coerceIn(0, 2))
    }

    internal fun chooseFiles() {
        runCatching { openDocuments.launch(arrayOf("audio/*", "video/*", "image/*")) }
            .onFailure { activity.message("No hay un selector de archivos disponible.") }
    }

    private fun linkDocuments(uris: List<Uri>) {
        if (uris.isEmpty()) return
        activity.lifecycleScope.launch {
            val incoming = uris.distinct().mapNotNull {
                try {
                    storage.bind(it)
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    null
                }
            }
            storage.link(incoming)
            refresh()
            activity.message(when {
                incoming.isEmpty() -> "Elige vídeos, música o imágenes con acceso de lectura."
                incoming.size < uris.size -> "Se vincularon ${incoming.size} de ${uris.size} archivos."
                incoming.size == 1 -> "Archivo vinculado"
                else -> "${incoming.size} archivos vinculados"
            })
        }
    }

    internal fun chooseTree() {
        runCatching { tree.launch(null) }
            .onFailure { activity.message("No hay un selector de carpetas disponible.") }
    }

    internal fun browse(folder: LocalFolder): Unit = with(activity) {
        val placeholder = column().apply {
            put(libraryBar(folder.title), full, 56)
            put(spinner(), 42, 42, top = 32, left = 20)
        }
        val pending = lifecycleScope.launch {
            try {
                val page = storage.list(folder)
                if (!isTop(placeholder)) return@launch
                pop()
                LibraryPage(this@Library, { folder.title }, { page.files },
                    folder = page).show()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                if (isTop(placeholder)) {
                    pop()
                    message("No se pudo abrir la carpeta. Vuelve a vincularla.")
                }
            }
        }
        push(placeholder, { pending.cancel() })
    }

    internal fun makeAvailable(items: List<Transfer>) {
        val known = storage.all().map { it.uri }.toHashSet()
        val incoming = items.filterNot { it.uri in known }
        if (incoming.isNotEmpty()) {
            storage.link(incoming)
            refresh()
        }
    }

    internal fun play(item: Transfer, items: List<Transfer>, shuffle: Boolean = false) {
        if (item.image) return activity.showLibraryImage(item, items.filter { it.image })
        val playable = items.filterNot { it.image }
        val index = playable.indexOfFirst { it.uri == item.uri }.coerceAtLeast(0)
        makeAvailable(playable)
        if (playable.size <= 1) activity.playback.local(item)
        else activity.playback.playList(playable, index, shuffle)
    }

    internal fun settings(): Unit = with(activity) {
        sheet(column().apply {
            put(heading("Mis archivos"), full, 50)
            fun item(icon: Int, name: String, action: () -> Unit) {
                put(option(icon, name) { pop(); action() })
            }
            item(R.drawable.lib_sort, "Ordenar", this@Library.home::sorting)
            item(R.drawable.lib_plus, "Añadir archivos", ::chooseFiles)
            item(R.drawable.ic_folder, "Carpetas", ::openFolders)
            item(R.drawable.lib_playlist, "Listas de reproducción", ::openPlaylists)
            item(R.drawable.ic_history, "Reproducidos recientemente", ::openHistory)
            item(R.drawable.ic_play, "Cola de reproducción", playback::openQueue)
            item(R.drawable.ic_download, "Descargando", ::openQueue)
            item(R.drawable.lib_lock, "Bóveda") { files.openVault() }
            item(R.drawable.ic_trash, "Papelera", ::openTrash)
            item(R.drawable.ic_music, "Convertir a MP3 o cortar audio") { mediaTools() }
            item(R.drawable.lib_photo, "Estados de WhatsApp") { statusGallery() }
            gap(10)
        })
    }
}

fun MainActivity.openVault() = files.openVault()

internal fun MainActivity.libraryConfirm(
    title: String, message: String, confirm: String, accepted: () -> Unit
) = libraryConfirm(title, message, confirm, null, accepted)

internal fun MainActivity.libraryConfirm(
    title: String, message: String, confirm: String, extra: View?, accepted: () -> Unit
) {
    sheet(column().apply {
        pad(20, 8)
        put(uiLabel(title, 18, ink, true, 3))
        put(uiLabel(message, 14, soft, lines = 8), top = 10)
        if (extra != null) put(extra)
    }, row().apply {
        put(pill("Cancelar", false) { pop() }, 0, full, 1f, right = 6)
        put(pill(confirm) { pop(); accepted() }, 0, full, 1.35f, left = 6)
    })
}
