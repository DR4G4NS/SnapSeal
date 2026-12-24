package org.snapseal.nativeapp

import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.view.Gravity
import android.widget.LinearLayout
import androidx.core.content.IntentCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.*

internal fun Intent.sharedNote(): String {
    if (action != Intent.ACTION_SEND) return ""
    val note = runCatching { getCharSequenceExtra(Intent.EXTRA_TEXT) ?: clipData?.takeIf {
        it.itemCount > 0
    }?.getItemAt(0)?.text }.getOrNull()?.take(65_536)?.toString().orEmpty()
    // A rejected URL (for instance a login) should not become the default value of the paste form.
    return note.takeUnless { "://" in it }.orEmpty()
}

/** Only read text and HTTPS addresses. Never dereference a provider to coerce ClipData to text. */
internal fun Intent.sharedLinks(): List<String> {
    if (action == Intent.ACTION_VIEW) return listOfNotNull(screenAsset(dataString))
    if (action !in setOf(Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE)) return emptyList()
    val links = linkedSetOf<String>()
    var remaining = 65_536
    fun collect(value: CharSequence?) {
        if (remaining <= 0 || value.isNullOrBlank() || links.size >= 250) return
        val input = value.take(remaining).toString()
        // Do not accidentally request a truncated link at the size limit.
        val text = if (value.length > remaining) input.dropLastWhile { !it.isWhitespace() } else input
        remaining -= input.length
        for (candidate in linksIn(text)) {
            screenAsset(candidate)?.let { links.add(it) }
            if (links.size == 250) break
        }
    }
    runCatching {
        @Suppress("DEPRECATION")
        when (val text = extras?.get(Intent.EXTRA_TEXT)) {
            is CharSequence -> collect(text)
            is List<*> -> text.take(250).forEach { collect(it as? CharSequence) }
            is Array<*> -> text.take(250).forEach { collect(it as? CharSequence) }
        }
        clipData?.let { payload ->
            for (i in 0 until payload.itemCount.coerceAtMost(250)) {
                val item = payload.getItemAt(i)
                collect(item.text)
                item.uri?.takeIf { it.scheme == "https" }?.let { collect(it.toString()) }
                if (remaining <= 0 || links.size == 250) break
            }
        }
    }
    return links.toList()
}

private fun Intent.sharedUris(): List<Uri> = buildList {
    if (action == Intent.ACTION_VIEW) data?.let(::add)
    if (action == Intent.ACTION_SEND) IntentCompat.getParcelableExtra(this@sharedUris,
        Intent.EXTRA_STREAM, Uri::class.java)?.let(::add)
    if (action == Intent.ACTION_SEND_MULTIPLE) {
        IntentCompat.getParcelableArrayListExtra(this@sharedUris,
            Intent.EXTRA_STREAM, Uri::class.java)?.take(250)?.let(::addAll)
    }
    clipData?.let { payload ->
        for (i in 0 until payload.itemCount.coerceAtMost(250)) payload.getItemAt(i).uri?.let(::add)
    }
}.distinct().take(250)

internal fun MainActivity.receiveMedia(intent: Intent) {
    val values = runCatching { intent.sharedUris() }.getOrNull().orEmpty().filter {
        it.scheme == "content" && it.authority != null && it.authority != "$packageName.apk"
    }
    if (values.isEmpty() || intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION == 0)
        return message("Comparte los archivos con permiso de lectura.")
    val view = column().apply { put(loading()) }
    var job: Job? = null
    sheet(view, dispose = { job?.cancel() })
    job = lifecycleScope.launch {
        val files = withContext(Dispatchers.IO) {
            values.mapNotNull { uri ->
                ensureActive()
                runCatching {
                    val type = contentResolver.getType(uri) ?: intent.type.orEmpty()
                    val columns = arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
                    contentResolver.query(uri, columns, null, null, null)?.use { result ->
                        if (!result.moveToFirst()) return@use null
                        val name = result.getColumnIndex(columns[0])
                        val size = result.getColumnIndex(columns[1])
                        document(uri, if (name >= 0) result.getString(name).orEmpty() else "",
                            type, if (size >= 0) result.getLong(size) else 0L)
                    }
                }.getOrNull()
            }
        }
        if (files.isEmpty()) {
            view.removeAllViews()
            view.put(noResults("No se pudieron leer los archivos compartidos."))
            return@launch
        }
        if (intent.action == Intent.ACTION_VIEW && files.size == 1) {
            pop()
            val file = files.first()
            if (file.image) showLibraryImage(file, files) else playback.local(file)
            return@launch
        }
        view.removeAllViews()
        view.put(heading(if (files.size == 1) "Archivo compartido" else "${files.size} archivos"), full, 52)
        val first = files.first()
        view.put(row().apply {
            put(libraryCover(first), 58, 58)
            put(label(first.localName, 15, ink, true, 2), 0, wrap, 1f, left = 12)
        }, left = 16, top = 8, right = 16, bottom = 14)
        val playable = files.filterNot { it.image }
        val images = files.filter { it.image }
        if (playable.isNotEmpty()) view.put(option(R.drawable.ic_play, "Reproducir") {
            pop(); playback.playList(playable)
        })
        if (images.isNotEmpty()) view.put(option(R.drawable.lib_photo, "Ver imágenes") {
            pop(); showLibraryImage(images.first(), images)
        })
        if (playable.size == 1 && app.engine.canConvert)
            view.put(option(R.drawable.ic_music, "Convertir y cortar audio") { pop(); mediaTools(playable.first()) })
        view.put(option(R.drawable.ic_folder, "Guardar en Mis archivos", "Crear una copia en SnapSeal") {
            pop(); copySharedMedia(files)
        })
        view.put(option(R.drawable.tool_vault, "Guardar en la bóveda", "Los originales seguirán en la aplicación de origen.") {
            pop(); VaultScreen(this@receiveMedia.files).show(files)
        })
        view.gap(16)
    }
}

private fun MainActivity.copySharedMedia(files: List<Transfer>) {
    val detail = label("", 14, soft).apply { gravity = Gravity.CENTER }
    var job: Job? = null
    sheet(column().apply {
        put(heading("Guardar en Mis archivos"), full, 48)
        put(loading(80))
        put(detail, full, 44)
    }, pill("Cancelar", false) { pop() }) { job?.cancel() }
    job = lifecycleScope.launch {
        var success = 0
        files.forEachIndexed { index, item ->
            detail.text = getString(R.string.items_count, index + 1, files.size)
            try {
                copySharedItem(item)
                success++
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // An expired URI must not prevent saving the remaining shared files.
            }
        }
        pop()
        message("Se guardaron $success de ${files.size} archivos.")
    }
}
