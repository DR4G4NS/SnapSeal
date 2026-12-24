package org.snapseal.nativeapp

import android.content.res.ColorStateList
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.SeekBar
import androidx.core.view.children
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch

private fun humanTime(millis: Long): String {
    val sec = millis / 1000
    val centi = (millis % 1000) / 10
    return String.format(Locale.US, "%02d:%02d.%02d", sec / 60, sec % 60, centi)
}

private data class ConversionDisplay(val index: Int, val codec: String, val update: AudioUpdate)

fun MainActivity.mediaTools(task: Transfer? = null) {
    if (!app.engine.canConvert) return message("Este dispositivo no admite el conversor incluido.")
    if (task == null) return documents.audioSource()
    convertSelection(listOf(task))
}

internal fun MainActivity.convertSelection(selection: List<Transfer>) {
    if (!app.engine.canConvert) return message("Este dispositivo no admite el conversor incluido.")
    val items = selection.filter { !it.image && !it.privateDownload && it.stage == Stage.DONE &&
        it.uri.isNotEmpty() }.distinctBy { it.uri }
    if (items.isEmpty()) return message("No hay archivos disponibles.")
    val batch = LibraryAudioBatch(items)
    val single = items.size == 1
    val task = items.first()
    val screen = column()
    val body = column()
    val formats = listOf("mp3", "m4a", "opus")
    val rates = listOf(64, 96, 128, 160, 192, 256, 320)
    var codec = formats.first()
    var bitrate = 192
    var length = 0L
    var process: Job? = null
    val name = field("Nombre del archivo").apply {
        setText(task.title)
        filters = arrayOf(InputFilter.LengthFilter(70))
        pad(14)
        background = shape(surface, 8)
    }
    fun timeField(hint: String) = field(hint).apply {
        inputType = InputType.TYPE_CLASS_DATETIME or InputType.TYPE_DATETIME_VARIATION_TIME
        keyListener = android.text.method.DigitsKeyListener.getInstance("0123456789:.,")
        background = shape(surface, 8)
        pad(10)
    }
    val start = timeField("00:00.00")
    val end = timeField("Fin")
    val total = label("", 13, soft)
    val segment = label("", 13, soft, lines = 2).apply { gravity = Gravity.CENTER_VERTICAL or Gravity.END }
    val options = column()
    val alert = label("", 13, 0xffdc5959.toInt(), lines = 4).apply { isVisible = false }
    fun warning(value: String) {
        alert.text = value
        alert.isVisible = value.isNotEmpty()
    }
    fun cut() = audioCut(start.text.toString(), end.text.toString(), length)
    fun previewText(elapsed: Long? = null) {
        val duration = cut()?.length(length) ?: 0L
        val estimate = expectedAudioBytes(duration, bitrate)
        segment.text = when {
            elapsed != null && duration > 0 -> getString(R.string.lib_player_position, humanTime(elapsed), humanTime(duration))
            elapsed != null -> humanTime(elapsed)
            duration > 0 -> "${humanTime(duration)}  ·  ≈ ${bytesText(estimate)}"
            else -> ""
        }
    }
    fun refresh() {
        options.removeAllViews()
        options.put(option(R.drawable.ic_music, "Formato", codec.uppercase()) {
            choices("Formato", listOf("MP3", "M4A · AAC", "Opus"), formats.indexOf(codec)) {
                codec = formats[it]
                refresh()
            }
        })
        options.put(option(R.drawable.lib_filter, "Calidad", "$bitrate kbps") {
            choices("Calidad", rates.map { "$it kbps" }, rates.indexOf(bitrate)) {
                bitrate = rates[it]
                refresh()
            }
        })
        previewText()
    }
    refresh()
    val previewButton = pill("Vista previa", false) {}
    val preview = if (single) LibraryAudioPreview(this, task, { active, elapsed ->
        previewButton.text = uiText(if (active) "Detener" else "Vista previa")
        previewText(elapsed.takeIf { active })
    }, { warning(uiText("No se pudo reproducir el contenido.")) }) else null
    fun slider(input: EditText, last: Boolean) = SeekBar(this).apply {
        max = 10000
        isEnabled = false
        contentDescription = uiText(if (last) "Fin" else "Inicio")
        progress = if (last) max else 0
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(view: SeekBar, value: Int, user: Boolean) {
                if (user) input.setText(if (last && value == max) ""
                    else humanTime((length.toDouble() * value / max).toLong()))
            }
            override fun onStartTrackingTouch(view: SeekBar) = Unit
            override fun onStopTrackingTouch(view: SeekBar) = Unit
        })
        input.doAfterTextChanged { value ->
            preview?.stop()
            warning("")
            previewText()
            if (length > 0 && !isPressed) {
                val position = if (last && value.isNullOrBlank()) length
                    else parseTimestamp(value.toString()) ?: return@doAfterTextChanged
                progress = (position.toDouble() * max / length).toInt().coerceIn(0, max)
            }
        }
    }
    val from = slider(start, false)
    val to = slider(end, true)
    previewButton.action {
        val selectionCut = cut()
        if (selectionCut == null) warning(getString(R.string.cut_warning)) else {
            warning("")
            hideKeyboard()
            preview?.toggle(selectionCut)
        }
    }
    val convert = pill("Convertir") {}
    val current = label("", 14, ink, true, 2)
    val action = label("", 13, soft, lines = 2)
    val percent = label("", 13, ink, true)
    val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
        max = 100
        progressTintList = ColorStateList.valueOf(yellow)
        indeterminateTintList = ColorStateList.valueOf(yellow)
        progressBackgroundTintList = ColorStateList.valueOf(line)
        contentDescription = uiText("Progreso de conversión")
    }
    val status = column().apply {
        put(current, bottom = 4)
        put(row().apply {
            put(action, 0, wrap, 1f)
            put(percent, wrap, wrap, left = 8)
        })
        put(bar, full, 6, top = 8)
        isVisible = false
    }
    screen.put(topBar(if (single) "Convertir y cortar audio" else "Convertir a audio"), full, 56)
    body.put(row().apply {
        if (single) put(libraryCover(task), 64, 64, right = 14)
        else put(icon(R.drawable.ic_music), 44, 44, right = 14)
        put(column().apply {
            put(label(if (single) task.title else uiText(fileCount(items.size)), 15, ink, true, 2))
            if (single) put(total, top = 4) else put(uiLabel(
                "Se creará una copia de audio de cada archivo. Se conservarán los originales.",
                13, soft, lines = 4), top = 4)
        }, 0, wrap, 1f)
    }, left = 16, top = 10, right = 16, bottom = 16)
    if (single) body.put(name, full, 46, left = 16, right = 16)
    body.put(options, top = 10)

    if (single) {
        body.put(uiLabel("Recortar audio", 16, ink, true), left = 16, top = 12)
        body.put(uiLabel("Minutos y segundos, o segundos con decimales.", 13, soft, lines = 2),
            left = 16, top = 6, right = 16, bottom = 14)
        fun inputRow(title: String, field: EditText, seek: SeekBar) {
            body.put(row().apply {
                put(uiLabel(title, 14, soft), 42, full)
                put(seek, 0, 44, 1f)
                put(field, 110, 42)
            }, left = 16, right = 16, bottom = 10)
        }
        inputRow("Inicio", start, from)
        inputRow("Fin", end, to)
        body.put(row().apply {
            put(previewButton, wrap, 44)
            put(segment, 0, wrap, 1f, left = 10)
        }, full, wrap, left = 16, right = 16, top = 2, bottom = 12)
    } else {
        items.take(4).forEach { body.put(label(it.localName, 13, soft), left = 18, top = 12, right = 18) }
        if (items.size > 4) body.put(label("+${items.size - 4}", 13, soft), left = 18, top = 8)
    }
    screen.put(scroll(body), full, 0, 1f)
    screen.put(status, left = 16, right = 16, top = 8, bottom = 4)
    screen.put(alert, left = 16, right = 16, bottom = 6)
    screen.put(convert, full, 44, left = 16, top = 10, right = 16, bottom = 16)
    fun busy(active: Boolean) {
        listOf(name, start, end, previewButton).forEach { it.isEnabled = !active }
        options.children.forEach { it.isEnabled = !active }
        options.alpha = if (active) .5f else 1f
        from.isEnabled = !active && length > 0
        to.isEnabled = from.isEnabled
        status.isVisible = active
        convert.isEnabled = true
        convert.text = when {
            active -> getString(R.string.cancel)
            batch.saved > 0 -> uiText("Reintentar pendientes")
            else -> getString(R.string.convert)
        }
    }
    val load = if (single) lifecycleScope.launch {
        val meta = localMetadata(task)
        length = meta.durationMs
        if (length > 0) {
            total.text = humanTime(length)
            from.isEnabled = process == null
            to.isEnabled = process == null
            end.hint = humanTime(length)
        }
        previewText()
    } else null
    val meter = MutableStateFlow<ConversionDisplay?>(null)
    val render = lifecycleScope.launch {
        meter.filterNotNull().collect { display ->
            if (process == null) return@collect
            val step = display.update
            val title = items[display.index].localName
            current.text = if (single) title else
                getString(R.string.lib_operation_progress, title, display.index + 1, items.size)
            action.text = when (step.step) {
                AudioStep.READING -> uiText("Preparando el audio…")
                AudioStep.CONVERTING -> getString(R.string.converting, display.codec.uppercase())
                AudioStep.CHECKING -> uiText("Comprobando el audio…")
                AudioStep.SAVING -> uiText("Guardando copia…")
                AudioStep.DONE -> uiText("Guardado en Mis archivos")
            }
            bar.isIndeterminate = step.percent < 0
            if (!bar.isIndeterminate) bar.progress = step.percent
            percent.text = if (step.percent < 0) "" else "${step.percent}%"
        }
    }
    fun summary() = uiFormat("{0} de {1} guardados en Mis archivos", batch.saved.toString(), items.size.toString())
    var last: Transfer? = null
    convert.action {
        if (process != null) {
            convert.isEnabled = false
            process?.cancel()
            return@action
        }
        val selected = if (single) cut() else Cut(0, 0)
        if (selected == null) {
            warning(getString(R.string.cut_warning))
            return@action
        }
        if (single && name.text.isNullOrBlank()) {
            name.error = uiText("Elige un nombre para la copia.")
            return@action
        }
        val output = fileTitle(name.text.toString())
        val format = codec
        val rate = bitrate
        preview?.stop()
        hideKeyboard()
        warning("")
        busy(true)
        process = lifecycleScope.launch(start = CoroutineStart.LAZY) {
            val failure = try {
                batch.run { index, input ->
                    meter.value = ConversionDisplay(index, format, AudioUpdate(AudioStep.READING))
                    val title = if (single) output else fileTitle(input.title)
                    convertAudio(input, title, format, rate, selected, registered = { copy ->
                        last = copy
                        batch.registered(index)
                    }) { update ->
                        meter.value = ConversionDisplay(index, format, update)
                    }
                }
            } catch (cancelled: CancellationException) {
                if (batch.saved == items.size && isTop(screen)) null else {
                    if (!single && batch.saved > 0) warning(summary())
                    throw cancelled
                }
            } finally {
                process = null
                meter.value = null
                busy(false)
            }
            if (failure != null) {
                warning(listOfNotNull(if (single) null else summary(), uiText(failure.userMessage())).joinToString("\n"))
            } else if (batch.saved == items.size) {
                message(if (single) "Guardado en Mis archivos" else summary())
                if (isTop(screen)) {
                    pop()
                    sheet(column().apply {
                        put(heading("Conversión completada"), full, 52)
                        if (single) last?.let { result ->
                            put(dataOption(R.drawable.ic_play, result.localName, bytesText(result.size)) {
                                pop()
                                playback.local(result)
                            })
                        } else put(label(summary(), 14, soft, lines = 2), left = 16, right = 16, bottom = 8)
                    }, pill("Ver mis archivos") {
                        select(1)
                        last?.let { files.revealFile(it) }
                    })
                }
            }
        }
        process?.start()
    }
    push(screen, dispose = {
        load?.cancel()
        render.cancel()
        preview?.dispose()
        process?.cancel()
    })
}
