package org.snapseal.nativeapp

import android.content.res.ColorStateList
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ProgressBar
import androidx.core.net.toUri
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Reuse only the recording of this exact publication and carousel slot.
 * Identical titles, local imports and anonymous sources cannot match. */
internal fun Transfer.samePublication(clip: Clip): Boolean {
    if (privateDownload || image || url.isBlank() || format.playlistIndex != clip.itemIndex ||
        clip.pageSource.isNotEmpty() && clip.pageSource != format.pageSource) return false
    return url == clip.url || inspectionAddress(url) == inspectionAddress(clip.url)
}

internal val Transfer.shareableFile get() =
    !privateDownload && stage == Stage.DONE && uri.startsWith("content://") && !image

private fun MainActivity.shareChecked(item: Transfer, button: View, opening: () -> Unit) {
    if (!button.isEnabled || !item.shareableFile) return
    button.isEnabled = false
    lifecycleScope.launch {
        try {
            val readable = withContext(Dispatchers.IO) {
                runCatching {
                    contentResolver.openAssetFileDescriptor(item.uri.toUri(), "r")?.use { true } == true
                }.getOrDefault(false)
            }
            if (!canFinishAction(button)) return@launch
            val latest = app.queue.items.value.firstOrNull { it.id == item.id }
            if (!readable || latest == null || !latest.shareableFile || latest.uri != item.uri) {
                message("El archivo ya no está disponible.")
                return@launch
            }
            opening()
            shareLocal(listOf(latest))
        } finally { button.isEnabled = true }
    }
}

internal fun MainActivity.onlineShare(clip: Clip, music: Boolean, opening: () -> Unit = {}) {
    val link = screenAsset(clip.url) ?: return message("No se puede compartir este enlace.")
    val canDownload = !clip.live && !clip.playlist && !isCollectionUrl(link) &&
        NativeOpenMusic.link(link) == null && photoUrl(link) == null
    val copies = if (canDownload) app.queue.items.value.asSequence()
        .filter { it.samePublication(clip) && (it.stage != Stage.DONE || it.shareableFile) }
        .take(6).toList() else emptyList()
    val panel = column().apply {
        put(heading("Compartir"), full, 50)
        put(label(clip.title, 15, soft, lines = 2), left = 18, right = 18, bottom = 8)
        put(option(R.drawable.ic_share, "Compartir enlace") {
            opening()
            shareBrowserUrl(link)
        })
        for (copy in copies) {
            val type = if (copy.format.audio) R.drawable.ic_music else R.drawable.ic_play
            val title = if (copy.shareableFile) "Compartir archivo" else "Ver descarga"
            val details = listOf(uiText(copy.format.label), bytesText(copy.size), copy.title)
                .filter { it.isNotBlank() }.joinToString("  ·  ")
            lateinit var action: View
            action = dataOption(type, uiText(title), details) {
                if (copy.shareableFile) shareChecked(copy, action, opening)
                else shareProgress(copy, opening)
            }
            put(action)
        }
        if (canDownload) put(option(R.drawable.ic_download, "Descargar y compartir",
            "Elige el formato. Podrás compartir el archivo cuando termine.") {
            pop()
            choose(link, music, null, clip.itemIndex, shareFile = true, inspect = app.engine::inspectWithPreview)
        })
        gap(10)
    }
    sheet(panel)
}

/** Closing the progress panel does not send the file or remove the download.
 * The chooser is opened by a final user action, only while this view is current. */
internal fun MainActivity.shareProgress(
    task: Transfer, opening: () -> Unit = {},
    records: kotlinx.coroutines.flow.StateFlow<List<Transfer>> = app.queue.items
) {
    if (task.privateDownload) return
    val title = label(task.title, 16, ink, true, 2)
    val status = label("", 14, soft, lines = 3)
    val amount = label("", 14, soft)
    val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
        max = 100
        progressTintList = ColorStateList.valueOf(yellow)
        indeterminateTintList = ColorStateList.valueOf(yellow)
    }
    val done = pill("Compartir archivo") {}.apply {
        isVisible = false
        textSize = 14f
        pad(8)
    }
    val body = column().apply {
        put(FrameLayout(this@shareProgress).apply {
            setBackgroundColor(surface)
            val cover = task.previewCover
            if (cover.isNotEmpty()) place(art(Clip(task.url, task.title, cover = cover)), full, full)
            else place(icon(if (task.format.audio) R.drawable.ic_music else R.drawable.ic_download, soft), 48, 48)
        }, full, 120)
        put(title, left = 24, top = 16, right = 24)
        put(row().apply {
            put(status, 0, wrap, 1f)
            put(amount, wrap, wrap, left = 8)
        }, left = 24, right = 24, top = 8)
        put(bar, full, 4, left = 24, right = 24, top = 16, bottom = 12)
        put(row().apply {
            gravity = Gravity.END
            put(pill("Cerrar", false) { pop() }.apply { pad(10) }, wrap, 40, right = 8)
            put(done, wrap, 40)
        }, left = 8, right = 8, bottom = 12)
    }
    var watcher: Job? = null
    centeredCard(body, 324) { watcher?.cancel() }
    watcher = lifecycleScope.launch {
        repeatOnLifecycle(Lifecycle.State.STARTED) {
            records.map { rows -> rows.firstOrNull { it.id == task.id && !it.privateDownload } }
                .distinctUntilChanged().collect { item ->
                    val stage = item?.stage
                    if (item != null) title.text = item.title
                    val pending = stage == Stage.RUNNING || stage == Stage.WAITING
                    val ready = item?.shareableFile == true
                    status.text = uiText(when {
                        ready -> "Listo para compartir"
                        item == null || stage == Stage.DONE -> "El archivo ya no está disponible."
                        item.error.isNotBlank() -> item.error
                        stage == Stage.PAUSED -> "Descarga en pausa"
                        stage == Stage.ERROR -> "No se pudo descargar."
                        stage == Stage.RUNNING -> "Descargando…"
                        else -> "En espera"
                    })
                    val progress = item?.progress ?: -1
                    amount.text = if (pending && progress in 0..100) "$progress%" else ""
                    bar.isVisible = pending
                    bar.isIndeterminate = pending && progress < 0
                    if (pending && progress >= 0) bar.progress = progress
                    done.isVisible = item != null && (stage != Stage.DONE || ready)
                    done.text = uiText(when {
                        ready -> "Compartir archivo"
                        stage == Stage.ERROR -> "Reintentar"
                        stage == Stage.PAUSED -> "Reanudar"
                        else -> "Ver descargas"
                    })
                    done.action {
                        val current = records.value.firstOrNull { it.id == task.id && !it.privateDownload }
                            ?: return@action
                        when {
                            ready && current.uri == item?.uri && current.shareableFile ->
                                shareChecked(current, done, opening)
                            stage == current.stage && stage in setOf(Stage.PAUSED, Stage.ERROR) ->
                                app.queue.resume(task.id)
                            pending -> { select(1); files.openQueue() }
                        }
                    }
                }
        }
    }
}
