package org.snapseal.nativeapp

import android.annotation.SuppressLint
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.Space
import androidx.core.view.isVisible
import kotlin.math.abs

/** The folded bar and expanded header have the same gesture contract. Use
 * screen coordinates because the header itself follows the user's finger.
 */
@SuppressLint("ViewConstructor") // Bound to the player's callbacks, never inflated from XML.
private class VaultGrip(
    owner: MainActivity,
    private val opening: Boolean,
    private val move: (Float) -> Unit,
    private val settle: (Boolean) -> Unit,
    click: () -> Unit
) : FrameLayout(owner) {
    private val slop = ViewConfiguration.get(owner).scaledTouchSlop
    private var originX = 0f
    private var originY = 0f
    private var moved = false
    private var dragging = false
    private var cancelled = false
    private val command = if (opening) AccessibilityNodeInfo.AccessibilityAction.ACTION_EXPAND
        else AccessibilityNodeInfo.AccessibilityAction.ACTION_COLLAPSE

    init {
        contentDescription = owner.uiText(if (opening) "Cola privada" else "Cerrar cola")
        action(click)
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.addAction(command)
    }

    override fun performAccessibilityAction(action: Int, args: Bundle?): Boolean =
        if (action == command.id) performClick() else super.performAccessibilityAction(action, args)

    override fun performClick() = super.performClick()

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val dx = event.rawX - originX
        val dy = (event.rawY - originY) * if (opening) 1f else -1f
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                originX = event.rawX
                originY = event.rawY
                moved = false
                dragging = false
                cancelled = false
                isPressed = true
            }
            MotionEvent.ACTION_MOVE -> {
                if (cancelled) return true
                if (!moved && maxOf(abs(dx), abs(dy)) > slop) {
                    isPressed = false
                    moved = true
                    dragging = dy < 0 && -dy > abs(dx)
                }
                if (dragging) move((-dy).coerceAtLeast(0f))
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> {
                isPressed = false
                cancelled = true
                if (dragging) {
                    dragging = false
                    settle(false)
                }
            }
            MotionEvent.ACTION_UP -> {
                isPressed = false
                if (!cancelled) {
                    if (!moved && maxOf(abs(dx), abs(dy)) <= slop) performClick()
                    else if (dragging) settle(opensAudioQueue(
                        dx, dy, resources.displayMetrics.density, event.eventTime - event.downTime))
                }
                dragging = false
            }
        }
        return true
    }
}

internal class VaultTray(
    private val owner: MainActivity,
    private val video: Boolean,
    private val open: () -> Unit,
    private val close: () -> Unit
) {
    private val shade = View(owner).apply {
        setBackgroundColor(0x66000000)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        setOnClickListener { close() }
    }
    private val panel = owner.column().apply {
        isClickable = true
        setBackgroundColor(0xff222222.toInt())
    }
    val view = FrameLayout(owner).apply {
        place(shade)
        place(owner.column().apply {
            put(Space(owner), full, 0, .20f)
            put(panel, full, 0, .80f)
        })
        isVisible = false
    }
    private val count = owner.label("", 13, Color.LTGRAY)
    private val title = if (video) "Todos los vídeos" else "Todas las canciones"
    private fun indicator() = FrameLayout(owner).apply {
        place(View(owner).apply { background = owner.shape(0xff929292.toInt(), 2) }, 48, 4)
    }

    val trigger: View = VaultGrip(owner, true, { delta ->
        if (!view.isVisible) open()
        if (view.isVisible) slide(travel() - delta)
    }, { reveal -> if (reveal) expand() else close() }, open).apply {
        setBackgroundColor(0xff282828.toInt())
        place(owner.column().apply {
            put(indicator(), full, 14)
            put(owner.row().apply {
                put(owner.uiLabel(title, 16, Color.WHITE, true), 0, full, 1f, left = 16)
                put(count, wrap, full, left = 8)
                put(owner.icon(R.drawable.player_down, Color.LTGRAY).apply { rotation = 180f },
                    22, 22, left = 12, right = 16)
            }, full, 46)
        })
    }

    fun position(index: Int, total: Int) {
        count.text = owner.getString(R.string.lib_photo_position, index + 1, total)
    }

    fun show(list: View, locate: () -> Unit, action: () -> Unit) {
        if (view.isVisible) return
        val header = VaultGrip(owner, false, ::slide, { dismiss ->
            if (dismiss) close() else expand()
        }, close).apply {
            place(owner.column().apply {
                put(indicator(), full, 18)
                put(owner.row().apply {
                    put(owner.uiLabel(title, 16, Color.WHITE, true, 2), 0, full, 1f, left = 16)
                    put(owner.buttonIcon(R.drawable.lib_locate, "Ir al archivo en reproducción",
                        Color.WHITE, locate), 44, 48)
                    put(owner.queueBadge(video, action), wrap, 32)
                    put(owner.buttonIcon(R.drawable.ic_close, "Cerrar", Color.WHITE, close), 44, 48, right = 2)
                }, full, 48)
            })
        }
        panel.put(header, full, 66)
        panel.put(list, full, 0, 1f)
        view.isVisible = true
        slide(0f)
    }

    private fun travel(): Float {
        val height = (view.parent as? View)?.height ?: view.height
        return (height * .8f - trigger.height).coerceAtLeast(1f)
    }

    private fun slide(distance: Float) {
        panel.animate().cancel()
        shade.animate().cancel()
        val limit = travel()
        val offset = distance.coerceIn(0f, limit)
        panel.translationY = offset
        shade.alpha = 1f - offset / limit
    }

    private fun expand() {
        if (!view.isVisible) return
        panel.animate().translationY(0f).setDuration(160L).start()
        shade.animate().alpha(1f).setDuration(160L).start()
    }

    fun clear() {
        slide(0f)
        view.isVisible = false
        panel.removeAllViews()
    }
}
