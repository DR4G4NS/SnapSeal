package org.snapseal.nativeapp

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.RippleDrawable
import android.text.Layout
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import androidx.core.view.isVisible

/** Single action or an expandable batch action, with a separate touch target for collapsing. */
internal class BatchDownloadButton(
    private val activity: MainActivity,
    open: () -> Unit,
    review: () -> Unit,
    private val selection: Boolean = false
) {
    private var fullLabel = ""
    val view: LinearLayout = object : LinearLayout(activity) {
        init { gravity = Gravity.CENTER_VERTICAL }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            // LinearLayout measures the label before the final touch target.
            // Reserve its width even in split screen and at large font scales.
            if (close.isVisible) {
                val available = MeasureSpec.getSize(widthMeasureSpec)
                val fixed = with(activity) { dp(48) + dp(4) + dp(40) + dp(6) + dp(2) }
                val compact = MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED &&
                    Layout.getDesiredWidth(fullLabel, buttonLabel.paint) + fixed > available
                val text = if (compact) count.toString() else fullLabel
                if (buttonLabel.text != text) buttonLabel.text = text
            }
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }
    private val iconSlot = FrameLayout(activity)
    private val image = activity.icon(R.drawable.ic_download, 0xff2f2f2f.toInt())
    private val progress = ProgressBar(activity, null, android.R.attr.progressBarStyleSmall)
    private val buttonLabel = activity.label("", 14, blackInk, true)
    private val close = activity.buttonIcon(R.drawable.ic_close, "Plegar botón de descarga", blackInk) {
        collapse()
    }

    private var collapsed = false
    private var count = 0
    private var picturesOnly = false
    private var musicCard = false

    init {
        with(activity) {
            progress.indeterminateTintList = ColorStateList.valueOf(blackInk)
            progress.isVisible = false
            view.background = shape(yellow, 24)
            view.foreground = RippleDrawable(ColorStateList.valueOf(0x33ffffff), null, shape(Color.WHITE, 24))
            view.elevation = dp(4).toFloat()
            view.put(iconSlot.apply {
                place(image, 24, 24)
                place(progress, 20, 20)
            }, 48, 48)
            view.put(buttonLabel, wrap, 48, left = 4)
            view.put(close, 40, 40, right = 6)
            view.action(open)
            view.setOnLongClickListener { review(); true }
            view.visibility = View.GONE
            update()
        }
    }

    fun collapse() {
        if (collapsed) return
        collapsed = true
        update()
    }

    fun musicInfo(available: Boolean) {
        if (musicCard == available) return
        musicCard = available
        update()
    }

    fun reset() {
        musicCard = false
        collapsed = false
        loading(false)
        picturesOnly = false
        count = 0
        update()
    }

    fun loading(busy: Boolean) {
        progress.isVisible = busy
        image.isVisible = !busy
    }

    fun show(media: Int, photos: Int) {
        val pictures = media == 0 && photos > 0
        val total = if (pictures) photos else media
        if (picturesOnly == pictures && count == total) return
        picturesOnly = pictures
        count = total
        update()
    }

    private fun update(): Unit = with(activity) {
        val batch = !musicCard && !collapsed && count > 1
        val single = count == 1 && !picturesOnly && !selection
        val expanded = musicCard || batch || single
        buttonLabel.isVisible = expanded
        close.isVisible = batch
        // The icon is centred alone. With a label, keep a 16 dp leading
        // inset, a 12 dp gap and a 20 dp end inset without a close button.
        iconSlot.setPadding(if (expanded) dp(8) else 0, 0, 0, 0)
        buttonLabel.setPadding(0, 0, if (batch) dp(2) else dp(20), 0)
        image.setImageResource(when {
            musicCard -> R.drawable.ic_play
            picturesOnly -> R.drawable.lib_photo
            else -> R.drawable.ic_download
        })
        val primary = if (picturesOnly) uiText("Fotos de la página") else uiText("Formatos de descarga")
        val number = getString(R.string.site_media_count, count)
        view.contentDescription = when {
            musicCard -> uiText("Ver ficha")
            selection -> uiText("Descargar varios")
            count == 0 -> primary
            else -> "$primary ($number)"
        }
        fullLabel = when {
            musicCard -> uiText("Ver ficha")
            single -> uiText("Descargar")
            !batch -> ""
            picturesOnly -> uiFormat("{0} imágenes", count.toString())
            else -> uiFormat("Descargar ({0})", count.toString())
        }
        buttonLabel.text = fullLabel
    }
}

internal fun MainActivity.browserTip(scan: () -> Unit): View = row().apply {
    setBackgroundColor(surface)
    put(uiLabel("Reproduce el vídeo o muestra la foto y vuelve a buscar.", 13, ink, lines = 4),
        0, wrap, 1f, left = 16, top = 10, right = 6, bottom = 10)
    put(pill("Buscar") { scan() }, wrap, 38)
    put(buttonIcon(R.drawable.ic_close, "Cerrar ayuda") { visibility = View.GONE }, 44, 44)
    gravity = Gravity.CENTER_VERTICAL
    visibility = View.GONE
}
