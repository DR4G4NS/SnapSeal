package org.snapseal.nativeapp

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.RadioButton

/** Keep the same focused, accessible control when moving the checkmark. */
@android.annotation.SuppressLint("ViewConstructor") // Built from a resolved option and an action, never inflated.
internal class FormatRow(
    context: Context, name: String, audio: Boolean, size: String, details: FormatDetails,
    selected: Boolean, expanded: Boolean, private val simple: Boolean, pick: () -> Unit
) : LinearLayout(context) {
    private val symbol = context.icon(if (audio) R.drawable.ic_music else R.drawable.ic_video)
    private val title = context.label(name, 14, context.ink, selected && !simple, 2)
    private val length = context.label(size, 12, context.soft)
    private val check = context.icon(R.drawable.ic_check, blackInk)
    private val indicator = FrameLayout(context).apply { place(check, 15, 15) }

    init {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = context.dp(58)
        if (expanded) pad(0, 12)
        put(symbol, 24, 24, left = 18, right = 18)
        put(context.column().apply {
            put(context.row().apply {
                if (simple && expanded && details.badge.isNotEmpty()) put(title, wrap, wrap)
                else put(title, 0, wrap, 1f)
                if (expanded && details.badge.isNotEmpty()) {
                    put(context.label(details.badge, 10, context.ink, true).apply {
                        minWidth = context.dp(28)
                        gravity = Gravity.CENTER
                        background = context.shape(context.surface, 4, context.line)
                        pad(4, 1)
                    }, wrap, wrap, left = 8)
                }
            })
            if (expanded && details.info.isNotEmpty())
                put(context.label(details.info, 12, context.soft, lines = 3), top = 4)
        }, 0, wrap, 1f, right = 16)
        put(length.apply {
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            if (expanded) minWidth = context.dp(48)
        }, wrap, wrap)
        put(indicator, 20, 20, left = 14, right = 20)
        highlight(selected)
        action(pick)
    }

    fun updateEstimate(bytes: Long) {
        if (bytes > 0L) length.text = context.formatSize(bytes, FormatDetails(estimated = true))
    }

    fun highlight(chosen: Boolean) {
        isSelected = chosen
        if (!simple) {
            setBackgroundColor(if (chosen) context.getColor(R.color.highlight) else Color.TRANSPARENT)
            symbol.setColorFilter(if (chosen) context.ink else context.soft)
            title.typeface = if (chosen) medium else normal
        } else symbol.setColorFilter(context.soft)
        check.visibility = if (chosen) View.VISIBLE else View.INVISIBLE
        indicator.background = if (chosen) context.shape(yellow, 12) else context.shape(context.page, 12, context.soft).apply {
            if (simple) setStroke(context.dp(1), context.soft)
        }
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = RadioButton::class.java.name
        info.isCheckable = true
        androidx.core.view.accessibility.AccessibilityNodeInfoCompat.wrap(info).isChecked = isSelected
    }

    private companion object {
        val medium: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        val normal: Typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    }
}
