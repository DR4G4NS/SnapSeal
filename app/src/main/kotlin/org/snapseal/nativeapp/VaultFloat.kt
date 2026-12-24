package org.snapseal.nativeapp

import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import androidx.core.view.isVisible

/** Bottom-right action menu in the secure layer. Back first closes the menu. */
internal class VaultFloat(
    private val host: MainActivity, private val content: View,
    private val selectType: (Int) -> Unit, private val onBackChanged: ((() -> Unit)?) -> Unit
) {
    val view = FrameLayout(host)
    private val dim = FrameLayout(host)
    private val choices = host.column()
    private val button = host.row().apply {
        background = host.shape(yellow, 28)
        gravity = Gravity.CENTER
        elevation = host.dp(4).toFloat()
        contentDescription = host.uiText("Bloquear archivos")
        put(host.icon(R.drawable.lib_plus, blackInk), 24, 24, left = 16)
        put(host.uiLabel("Bloquear", 14, blackInk, true).apply { isAllCaps = true },
            wrap, full, left = 8, right = 20)
        action { show() }
    }

    init {
        view.place(content)
        view.place(button, wrap, 54, Gravity.END or Gravity.BOTTOM, 16, 24)
        dim.setBackgroundColor(0x80000000.toInt())
        dim.setOnClickListener { dismiss() }
        dim.isVisible = false
        val formats = listOf("Vídeo" to R.drawable.ic_video, "Música" to R.drawable.ic_music,
            "Foto" to R.drawable.lib_photo)
        formats.forEachIndexed { index, (name, iconId) ->
            choices.put(host.row().apply {
                background = host.shape(yellow, 24)
                put(host.icon(iconId, blackInk), 24, 24, left = 16)
                put(host.uiLabel(name, 14, blackInk), 0, full, 1f, left = 16)
                action {
                    dismiss()
                    selectType(index + 1)
                }
            }, 117, 48, bottom = if (index == 2) 0 else 20)
        }
        dim.place(choices, 117, wrap, Gravity.END or Gravity.BOTTOM, 20, 96)
        dim.place(host.buttonIcon(R.drawable.ic_close, "Cerrar", blackInk, ::dismiss).apply {
            background = host.shape(yellow, 24)
        }, 48, 48, Gravity.END or Gravity.BOTTOM, 20, 24)
        view.place(dim)
    }

    private fun show() {
        content.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        button.isVisible = false
        onBackChanged(::dismiss)
        dim.isVisible = true
        dim.alpha = 0f
        dim.animate().alpha(1f).setDuration(300).start()
        choices.pivotX = host.dp(117).toFloat()
        choices.pivotY = host.dp(184).toFloat()
        choices.scaleX = .6f
        choices.scaleY = .6f
        choices.translationY = host.dp(72).toFloat()
        choices.animate().translationY(0f).scaleX(1f).scaleY(1f).setDuration(300).start()
    }

    private fun dismiss() {
        onBackChanged(null)
        content.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        dim.animate().cancel()
        choices.animate().cancel()
        dim.isVisible = false
        button.isVisible = true
    }
}
