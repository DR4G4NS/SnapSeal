package org.snapseal.nativeapp

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import org.json.JSONArray
import java.util.UUID

internal const val FAVORITES = "favorites"
internal const val HISTORY = "history"
internal const val WATCH_LATER = "later"

internal data class Shelf(val id: String, val name: String, val uris: List<String> = emptyList()) {
    val builtIn get() = id in setOf(FAVORITES, HISTORY, WATCH_LATER)
    fun displayName(context: Context) = if (builtIn) context.uiText(name) else name
}

// Collections point at content URIs. A playlist never owns the original media.
internal class PlaylistStore(private val prefs: SharedPreferences) {
    private val fixed = listOf(
        Shelf(FAVORITES, "Favoritos"), Shelf(WATCH_LATER, "Ver más tarde"),
        Shelf(HISTORY, "Reproducidos recientemente")
    )
    private fun collection(key: String): List<String> = runCatching {
        val array = JSONArray(prefs.getString(key, "[]"))
        (0 until array.length()).map { array.getString(it) }
    }.getOrDefault(emptyList())

    fun shelves(): List<Shelf> {
        val custom = collection("lists").mapNotNull { id ->
            prefs.getString("name.$id", null)?.let { Shelf(id, it) }
        }
        return (fixed + custom).map { it.copy(uris = collection("items.${it.id}")) }
    }

    fun get(id: String): Shelf? {
        val header = fixed.firstOrNull { it.id == id }
            ?: prefs.getString("name.$id", null)?.let { Shelf(id, it) }
            ?: return null
        return header.copy(uris = collection("items.$id"))
    }
    fun contains(id: String, uri: String) = uri in collection("items.$id")

    fun create(name: String): String {
        check(validName(name)) { "Elige un nombre distinto para la lista." }
        val id = UUID.randomUUID().toString()
        prefs.edit {
            putString("name.$id", name.trim())
            putString("lists", JSONArray(collection("lists") + id).toString())
        }
        return id
    }

    fun rename(id: String, name: String) {
        check(get(id)?.builtIn == false && validName(name, id))
        prefs.edit { putString("name.$id", name.trim()) }
    }

    fun validName(name: String, current: String? = null): Boolean =
        name.trim().isNotEmpty() && shelves().none { it.id != current && it.name.equals(name.trim(), true) }

    fun delete(id: String) {
        if (get(id)?.builtIn != false) return
        prefs.edit {
            remove("items.$id")
            remove("name.$id")
            putString("lists", JSONArray(collection("lists") - id).toString())
        }
    }

    fun assign(id: String, uris: List<String>) {
        val safe = uris.filter { it.startsWith("content://") }.distinct()
        prefs.edit { putString("items.$id", JSONArray(safe).toString()) }
    }

    fun add(id: String, uris: List<String>): Int {
        val before = collection("items.$id")
        assign(id, before + uris)
        return collection("items.$id").size - before.size
    }

    fun forget(uris: Set<String>) = applyChanges(uris, emptyMap())

    fun replace(from: String, to: String) {
        if (from != to) applyChanges(emptySet(), mapOf(from to to))
    }

    /** One preferences edit for all affected lists. Keep the position of moved tracks. */
    fun applyChanges(removed: Set<String>, moved: Map<String, String>) {
        if (removed.isEmpty() && moved.isEmpty()) return
        prefs.edit {
            for (shelf in shelves()) {
                if (shelf.uris.none { it in removed || it in moved }) continue
                val next = remapPlaylist(shelf.uris, removed, moved)
                putString("items.${shelf.id}", JSONArray(next).toString())
            }
        }
    }

    fun played(uri: String) {
        if (prefs.getBoolean("record", true) && uri.startsWith("content://"))
            assign(HISTORY, (listOf(uri) + collection("items.$HISTORY")).distinct().take(200))
    }

    var recording: Boolean
        get() = prefs.getBoolean("record", true)
        set(value) {
            prefs.edit {
                putBoolean("record", value)
                if (!value) remove("items.$HISTORY")
            }
        }
}

internal fun remapPlaylist(uris: List<String>, removed: Set<String>, moved: Map<String, String>): List<String> =
    uris.mapNotNull { uri ->
        moved[uri]?.takeIf { it.startsWith("content://") } ?: uri.takeUnless { it in removed }
    }.distinct()

internal val Context.playlists get() =
    PlaylistStore(getSharedPreferences("local-playlists", Context.MODE_PRIVATE))

fun Context.isFavorite(task: Transfer) = playlists.contains(FAVORITES, task.uri)

fun Context.toggleFavorite(task: Transfer): Boolean {
    if (!task.uri.startsWith("content://")) return false
    val store = playlists
    val previous = store.get(FAVORITES)?.uris.orEmpty()
    val add = task.uri !in previous
    store.assign(FAVORITES, if (add) previous + task.uri else previous - task.uri)
    return add
}

fun Context.recordLocalPlay(task: Transfer) {
    if (task.stage == Stage.DONE && !task.privateDownload) playlists.played(task.uri)
}

fun MainActivity.addToPlaylist(items: List<Transfer>) {
    val candidates = items.filter { !it.image && it.stage == Stage.DONE && !it.privateDownload }
    if (candidates.isEmpty()) return message("Elige un vídeo o una canción.")
    val store = playlists
    fun assign(id: String) {
        val count = store.add(id, candidates.map { it.uri })
        message(when (count) {
            0 -> "Ya estaba en esta lista."
            1 -> "Archivo añadido a la lista de reproducción"
            else -> "$count archivos añadidos"
        })
    }
    sheet(column().apply {
        put(heading("Añadir a la lista"), full, 48)
        put(option(R.drawable.lib_plus, "Nueva lista") {
            pop()
            namePlaylist(store, null) { assign(it) }
        })
        for (shelf in store.shelves().filterNot { it.id == HISTORY }) {
            put(dataOption(shelf.icon, shelf.displayName(this@addToPlaylist),
                uiText(if (shelf.uris.size == 1) "1 elemento" else "${shelf.uris.size} elementos")) {
                pop()
                assign(shelf.id)
            })
        }
        gap(8)
    })
}

internal val Shelf.icon get() = when (id) {
    FAVORITES -> R.drawable.lib_heart
    HISTORY -> R.drawable.ic_history
    WATCH_LATER -> R.drawable.lib_restore
    else -> R.drawable.lib_playlist
}

internal fun MainActivity.namePlaylist(store: PlaylistStore, shelf: Shelf?, accepted: (String) -> Unit) {
    val name = field("Nombre de la lista").apply {
        setText(shelf?.name.orEmpty())
        selectAll()
        filters = arrayOf(android.text.InputFilter.LengthFilter(80))
    }
    sheet(column().apply {
        pad(16)
        put(uiLabel(if (shelf == null) "Nueva lista" else "Editar nombre", 18, ink, true), full, 48)
        put(name, full, 48)
    }, pill("Guardar") {
        val value = name.text.toString().trim()
        if (!store.validName(value, shelf?.id) || store.shelves().any {
                it.builtIn && it.displayName(this).equals(value, true)
            }) {
            name.error = uiText("Escribe un nombre que no esté en uso.")
            return@pill
        }
        val id = if (shelf == null) store.create(value) else {
            store.rename(shelf.id, value)
            shelf.id
        }
        pop()
        accepted(id)
    })
    name.showKeyboard()
}
