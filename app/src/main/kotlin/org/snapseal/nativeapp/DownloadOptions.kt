package org.snapseal.nativeapp

import android.content.res.ColorStateList
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.SeekBar
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The UI labels use bits per second. Kotlin and the optional adapter share KiB/s units. */
internal val transferRates = listOf(16, 64, 128, 256, 640, 1280, 2560, 6400, 12800, 0)

internal fun transferRateLabel(rate: Int): String = when {
    rate <= 0 -> "Sin límite"
    rate % 128 == 0 -> "${rate / 128} Mbps"
    else -> "${rate * 8} Kbps"
}

internal fun MainActivity.centeredCard(body: View, width: Int = 300, dispose: () -> Unit = {}) {
    val panel = FrameLayout(this).apply {
        setBackgroundColor(0x77000000)
        setOnClickListener { pop() }
        val limited = minOf(width, (resources.configuration.screenWidthDp - 32).coerceAtLeast(160))
        val view = scroll(body).apply {
            isClickable = true
            isFillViewport = false
            background = shape(page, 16)
            clipToOutline = true
            elevation = dp(6).toFloat()
        }
        place(view, limited, wrap, Gravity.CENTER, y = 16)
    }
    push(panel, dispose)
}

internal fun MainActivity.speedLimit(rate: Int) {
    val result = label(uiText(transferRateLabel(rate)), 14).apply { gravity = Gravity.CENTER }
    val rates = if (rate in transferRates) transferRates else
        (transferRates.dropLast(1) + rate).sorted() + 0
    val slider = SeekBar(this).apply {
        max = rates.lastIndex
        progress = rates.indexOf(rate)
        contentDescription = uiText("Límite de velocidad de descarga")
        thumbTintList = ColorStateList.valueOf(yellow)
        progressTintList = ColorStateList.valueOf(yellow)
        progressBackgroundTintList = ColorStateList.valueOf(soft)
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seek: SeekBar, value: Int, fromUser: Boolean) {
                result.text = uiText(transferRateLabel(rates[value]))
                seek.stateDescriptionCompat(result.text)
            }
            override fun onStartTrackingTouch(seek: SeekBar) = Unit
            override fun onStopTrackingTouch(seek: SeekBar) = Unit
        })
    }
    centeredCard(column().apply {
        put(uiLabel("Límite de velocidad de descarga", 18, ink, true, 2), left = 24, right = 24, top = 20)
        put(uiLabel("Si tu teléfono se ralentiza durante la descarga, reduce el límite.", 14, soft, lines = 5),
            left = 24, top = 20, right = 24)
        put(result, full, wrap, top = 16)
        put(slider, full, 40, top = 12, left = 12, right = 12)
        put(row().apply {
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            put(uiLabel("Cancelar", 14, soft, true).apply { pad(12); action { pop() } }, wrap, 44)
            put(pill("Aceptar") {
                prefs.edit { putInt("limitKiB", rates[slider.progress]) }
                pop()
            }, wrap, 40, left = 8)
        }, top = 16, right = 16, bottom = 14)
    })
}

private fun SeekBar.stateDescriptionCompat(value: CharSequence) {
    if (android.os.Build.VERSION.SDK_INT >= 30) stateDescription = value
}

internal fun Format.forClip(clip: Clip) = copy(
    playlistIndex = clip.itemIndex.takeIf { it > 0 } ?: playlistIndex,
    pageSource = clip.pageSource.ifEmpty { pageSource }
)

internal fun Transfer.matchesDownload(clip: Clip, option: Format, folder: String): Boolean {
    val choice = option.forClip(clip)
    if (privateDownload || stage == Stage.ERROR || stage == Stage.PAUSED || destination != folder) return false
    if (format.audio != choice.audio || format.selector != choice.selector ||
        format.bitrate != choice.bitrate || format.conversion != choice.conversion || format.mp3 != choice.mp3 ||
        format.subtitle != choice.subtitle || format.autoSubtitle != choice.autoSubtitle ||
        format.selectedAudio != choice.selectedAudio || format.pageSource != choice.pageSource) return false
    if (format.playlistIndex != (clip.itemIndex.takeIf { it > 0 } ?: choice.playlistIndex)) return false
    if (clip.automaticName && automaticName && url.isNotBlank()) return url == clip.url
    if (fileTitle(title) != fileTitle(clip.title)) return false
    return if (url.isNotBlank()) url == clip.url else stage == Stage.DONE && uri.isNotBlank()
}

/** Check only entries already in SnapSeal. A file moved or deleted externally must not block a new copy. */
internal fun MainActivity.requestTransfer(
    clips: List<Clip>, format: Format, locked: Boolean, trigger: View, shareFile: Boolean = false
) {
    if (shareFile && (locked || clips.size != 1)) return
    if (!trigger.isEnabled || clips.isEmpty()) return
    fun save(entries: List<Clip>) {
        val tasks = app.queue.prepare(entries, format)
        if (tasks.isEmpty()) return
        app.queue.enqueue(tasks)
        select(1)
        files.openQueue()
        if (shareFile) shareProgress(tasks.single())
    }
    val folder = prefs.getString("saveTree", "").orEmpty()
    trigger.isEnabled = false
    lifecycleScope.launch {
        try {
            if (locked && !vaultReady()) return@launch openVault()
            val existing = withContext(Dispatchers.IO) {
                val known = app.queue.items.value
                if (locked) emptyMap() else clips.mapNotNull { clip ->
                    val duplicate = known.firstOrNull { task ->
                        (!shareFile || task.samePublication(clip)) && task.matchesDownload(clip, format, folder) &&
                            (task.stage != Stage.DONE || runCatching {
                                contentResolver.openAssetFileDescriptor(task.uri.toUri(), "r")?.use { true } == true
                            }.getOrDefault(false))
                    }
                    if (duplicate != null) clip.identity to duplicate else null
                }.toMap()
            }
            if (!canFinishAction(trigger)) return@launch
            val available = withContext(Dispatchers.IO) {
                runCatching {
                    val storage = getSystemService(android.os.storage.StorageManager::class.java)
                    storage.getAllocatableBytes(storage.getUuidForPath(noBackupFilesDir))
                }.getOrNull() ?: android.os.StatFs(noBackupFilesDir.absolutePath).availableBytes
            }
            if (!canFinishAction(trigger)) return@launch
            if (available > 0 && format.bytes > available) {
                centeredCard(column().apply {
                    put(uiLabel("No hay suficiente espacio", 18, ink, true, 2), left = 20, top = 20, right = 20)
                    put(label(uiFormat("Hay {0} disponibles. El archivo necesita al menos {1}.",
                        bytesText(available), bytesText(format.bytes)), 14, soft, lines = 5),
                        left = 20, top = 12, right = 20)
                    put(pill("Aceptar") { pop() }, full, 44, left = 20, right = 20, top = 18, bottom = 16)
                })
                return@launch
            }
            if (locked) {
                val tasks = try {
                    vaultStore.protectTransfers(app.queue.prepare(clips, format, privateDownload = true))
                } catch (cancel: kotlinx.coroutines.CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    return@launch message("No se pudo proteger la descarga privada. Inténtalo de nuevo.")
                }
                if (!canFinishAction(trigger)) return@launch
                app.queue.enqueue(tasks)
                select(1)
                files.openQueue()
                return@launch
            }
            if (existing.isEmpty()) return@launch save(clips)
            val first = existing.values.first()
            if (shareFile) {
                select(1)
                files.openQueue()
                shareProgress(first)
                return@launch
            }
            val remaining = clips.filterNot { it.identity in existing }
            centeredCard(column().apply {
                pad(18, 18)
                val title = when {
                    existing.size > 1 -> "${existing.size} archivos ya existen"
                    first.stage != Stage.DONE -> "Esta descarga ya está en la cola."
                    else -> "El archivo ya existe"
                }
                put(uiLabel(title, 18, ink, true, 3))
                put(uiLabel("¿Quieres descargar de nuevo?", 14, soft, lines = 2), top = 8)
                put(row().apply {
                    put(libraryCover(first, 54), 54, 54, right = 12)
                    if (first.stage == Stage.DONE) {
                        contentDescription = uiFormat("Mostrar {0} en Mis archivos", first.title)
                        action {
                            select(1)
                            if (!files.revealFile(first)) message("El archivo ya no está en Mis archivos.")
                        }
                    }
                    put(column().apply {
                        put(label(first.title, 14, ink, true, 2))
                        put(label(listOf(first.format.label, bytesText(first.size)).filter { it.isNotEmpty() }
                            .joinToString("  ·  "), 12, soft, lines = 2), top = 3)
                    }, 0, wrap, 1f)
                    if (first.stage == Stage.DONE) put(icon(R.drawable.ic_forward, soft), 18, 18, left = 6)
                }, top = 16)
                if (remaining.isNotEmpty()) put(pill("Omitir existentes", false) {
                    pop()
                    save(remaining)
                }, full, 44, top = 14)
                put(row().apply {
                    put(pill("Ver", false) {
                        pop()
                        if (first.stage == Stage.DONE) files.play(first, listOf(first))
                        else { select(1); files.openQueue() }
                    }, 0, 42, 1f, right = 8)
                    put(pill(if (clips.size == 1) "Descargar de nuevo" else "Descargar todos") {
                        pop()
                        save(clips)
                    }.apply { pad(8); textSize = 14f }, 0, 42, 2.1f)
                }, top = 12)
            }, 330)
        } finally {
            trigger.isEnabled = true
        }
    }
}
