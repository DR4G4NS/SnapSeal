package org.snapseal.nativeapp

import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Local illustrations only. The guide never loads a status or launches another app on its own. */
private fun MainActivity.statusStep(step: Int): View = FrameLayout(this).apply {
    val green = 0xff13885b.toInt()
    val sky = 0xffdbf4ea.toInt()
    val charcoal = 0xff243533.toInt()
    background = shape(surface, 12)
    val phone = column().apply {
        background = shape(page, 10, line)
        pad(4, 4)
        put(row().apply {
            background = shape(if (step == 0) green else charcoal, 6)
            put(icon(if (step == 0) R.drawable.site_whats else R.drawable.ic_folder, Color.WHITE),
                14, 14, left = 8)
            put(View(context).apply { background = shape(Color.WHITE, 3) }, 46, 4, left = 7)
        }, full, 20)
        if (step == 1) {
            for (index in 0..1) put(row().apply {
                if (index == 1) background = shape(sky, 4)
                put(icon(R.drawable.ic_folder, green), 19, 19, left = 5)
                put(label(if (index == 0) "Media" else ".Statuses", 11,
                    if (index == 0) ink else charcoal, true), 0, full, 1f, left = 5)
            }, full, 32, top = 2)
        } else {
            put(row().apply {
                for (index in 0..1) put(FrameLayout(context).apply {
                    background = shape(if (index == 1) charcoal else sky, 5)
                    place(icon(if (index == 1) R.drawable.ic_play else R.drawable.lib_photo,
                        if (index == 1) Color.WHITE else green), 23, 23)
                }, 0, 49, 1f, left = 2, right = 2)
            }, full, 51, top = 4)
            put(View(context).apply { background = shape(line, 3) }, 50, 4, left = 4, top = 4)
        }
    }
    place(phone, 126, 100)
    val badge = icon(when (step) {
        0 -> R.drawable.ic_play
        1 -> R.drawable.ic_check
        else -> R.drawable.ic_download
    }, blackInk).apply {
        background = shape(yellow, 18)
        pad(8, 8)
        elevation = dp(2).toFloat()
        translationX = dp(58).toFloat()
        translationY = dp(26).toFloat()
    }
    place(badge, 36, 36)
    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
}

internal fun MainActivity.statusGuide(
    appName: String, detailed: Boolean, unavailable: Boolean, open: () -> Unit, link: () -> Unit
): View = column().apply {
    gravity = Gravity.CENTER_HORIZONTAL
    if (!detailed) put(icon(R.drawable.site_whats, null), 62, 62, top = 18, bottom = 6)
    put(uiLabel("Cómo guardar estados", 18, ink, true).apply { gravity = Gravity.CENTER }, full, 44)
    if (unavailable) put(uiLabel(
        "La carpeta no está disponible. Vuelve a elegirla para consultar estados recientes.",
        14, soft, lines = 4), left = 20, right = 20, bottom = 10)
    val steps = listOf(
        "Abre {0} y mira los estados que quieres guardar.",
        "Vuelve a SnapSeal y elige la carpeta Media o .Statuses de {0}.",
        "Toca la flecha de descarga. El original se conserva en {0}."
    )
    steps.forEachIndexed { index, step ->
        put(row().apply {
            put(label("${index + 1}", 14, blackInk, true).apply {
                background = shape(yellow, 16)
                gravity = Gravity.CENTER
            }, 28, 28)
            put(label(uiFormat(step, appName), 14, ink, lines = 4), 0, wrap, 1f, left = 14)
        }, left = 20, top = 10, right = 20, bottom = 10)
        if (detailed) put(statusStep(index), full, 120, left = 20, right = 20, bottom = 7)
    }
    put(uiLabel("Elige la carpeta Media o .Statuses de esta aplicación. Solo se leerán los archivos de .Statuses.",
        13, soft, lines = 5), left = 20, top = 10, right = 20)
    put(pill(uiFormat("Abrir {0}", appName), false, open), full, 44, left = 20, top = 18, right = 20)
    put(pill(if (unavailable) "Elegir otra carpeta" else "Seleccionar carpeta", run = link), full, 44,
        left = 20, top = 12, right = 20, bottom = 20)
}

internal fun MainActivity.statusTile(
    item: Transfer, size: Int, downloaded: Boolean, selecting: Boolean, selected: Boolean,
    open: () -> Unit, toggle: () -> Unit, saveOrOpen: () -> Unit
): View {
    val duration = label("", 12, soft)
    val tile = column().apply {
        background = shape(surface, 6)
        clipToOutline = true
        elevation = dp(4).toFloat()
        put(FrameLayout(this@statusTile).apply {
            contentDescription = item.title
            isSelected = selected
            place(libraryCover(item, size))
            if (selecting) place(checkmark(selected), 26, 26, Gravity.END or Gravity.TOP, 5, 5)
            action(if (selecting) toggle else open)
            setOnLongClickListener { toggle(); true }
        }, full, size)
        put(row().apply {
            put(icon(if (item.image) R.drawable.lib_photo else R.drawable.ic_play, soft),
                if (item.image) 20 else 14, if (item.image) 20 else 14, left = 8)
            put(duration, 0, full, 1f, left = 4)
            put(buttonIcon(if (downloaded) R.drawable.ic_check else R.drawable.ic_download,
                when {
                    selecting -> if (selected) "Desmarcar" else "Seleccionar"
                    downloaded -> "Ver estado guardado"
                    else -> "Guardar estado"
                }, run = if (selecting) toggle else saveOrOpen).apply { pad(10, 10) }, 44, 44)
        }, full, maxOf(44, size / 4))
    }
    if (!item.image) tile.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
        private var reading: Job? = null
        override fun onViewAttachedToWindow(v: View) {
            reading = lifecycleScope.launch {
                val metadata = localMetadata(item)
                duration.text = durationText((metadata.durationMs / 1000).toInt())
            }
        }
        override fun onViewDetachedFromWindow(v: View) { reading?.cancel() }
    })
    return tile
}
