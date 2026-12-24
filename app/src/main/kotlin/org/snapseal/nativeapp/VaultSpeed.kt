package org.snapseal.nativeapp

import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible

/** Kept inside the secure root, so Back, lifecycle teardown and accessibility
 * stay with the private player even in full screen.
 */
internal class VaultSpeed(
    private val owner: MainActivity,
    private val select: (VaultRate) -> Unit,
    private val dismiss: () -> Unit
) {
    val view = FrameLayout(owner).apply {
        setBackgroundColor(0x77000000)
        isVisible = false
        setOnClickListener { dismiss() }
    }

    fun show(current: VaultRate) = with(owner) {
        val menu = column().apply {
            isClickable = true
            setBackgroundColor(0xff242424.toInt())
            put(FrameLayout(owner).apply {
                place(View(owner).apply { background = shape(0xff999999.toInt(), 2) }, 48, 4)
            }, full, 20)
            put(row().apply {
                put(uiLabel("Velocidad de reproducción", 16, Color.WHITE, true, 2), 0, full, 1f, left = 18)
                put(buttonIcon(R.drawable.ic_close, "Cerrar", Color.WHITE, dismiss), 48, 48, right = 4)
            }, full, 48)
            for (rate in VaultRate.entries) {
                val active = rate == current
                val tint = if (active) yellow else Color.WHITE
                val value = rate.label(uiLanguage)
                put(row().apply {
                    isSelected = active
                    put(icon(R.drawable.player_speed, tint), 24, 24, left = 20)
                    put(label(value, 15, tint, active), 0, full, 1f, left = 16)
                    if (rate == VaultRate.NORMAL) put(uiLabel("Normal", 14, tint), wrap, full, right = 14)
                    put(checkmark(active), 20, 20, right = 20)
                    action { select(rate) }
                }, full, 52)
            }
            gap(8)
        }
        view.removeAllViews()
        view.place(scroll(menu).apply { isFillViewport = false }, full, wrap, Gravity.BOTTOM)
        view.isVisible = true
        ViewCompat.setAccessibilityPaneTitle(view, uiText("Velocidad de reproducción"))
    }

    fun clear() {
        view.isVisible = false
        view.removeAllViews()
    }
}
