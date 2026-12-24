package org.snapseal.nativeapp

import android.animation.ValueAnimator
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout

/**
 * The progress header shows at most two covers. A private item always becomes a padlock, even if
 * a caller accidentally passes its draft. Reuse the views when only the byte counter changes.
 */
internal class TransferCovers(private val activity: MainActivity) {
    val view = FrameLayout(activity)
    private data class Cover(val id: String, val icon: Int, val art: String, val audio: Boolean)
    private var top: Cover? = null
    private var back: Cover? = null

    private fun Transfer.cover() = if (privateDownload) Cover(id, R.drawable.lib_lock, "", false)
        else Cover(id, kindIcon, previewCover, format.audio)

    fun show(first: Transfer, second: Transfer?) {
        val head = first.cover()
        val next = second?.cover()
        if (top == head && back == next) return
        val animate = top != null && top?.id != head.id && view.isShown && ValueAnimator.areAnimatorsEnabled()
        top = head
        back = next
        for (index in 0 until view.childCount) view.getChildAt(index).animate().cancel()
        view.removeAllViews()
        if (next != null) view.place(tile(next, true), 72, 72, Gravity.TOP or Gravity.END)
        val front = tile(head, false)
        val width = if (next == null) 80 else 72
        view.place(front, width, width, Gravity.BOTTOM or Gravity.START)
        if (animate) {
            front.alpha = .3f
            front.scaleX = .9f
            front.scaleY = .9f
            front.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(300).start()
        }
    }

    private fun tile(cover: Cover, backgroundTile: Boolean): View = with(activity) {
        FrameLayout(this).apply {
            background = shape(if (backgroundTile) line else surface, 4, line)
            clipToOutline = true
            place(icon(cover.icon, soft), 32, 32)
            if (cover.art.isNotBlank()) place(ArtworkView(activity, cover.art).apply { disc = cover.audio })
            if (backgroundTile) alpha = .65f
        }
    }
}
