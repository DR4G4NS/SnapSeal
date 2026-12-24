package org.snapseal.nativeapp

import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageView
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import java.io.InputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal class LocalPhoto(
    val task: Transfer, val read: () -> InputStream,
    val toggle: () -> Unit, val open: () -> Unit, val preview: (() -> Unit)? = null
)

internal fun GridView.refreshPhotoChecks(selected: Set<String>) {
    for (i in 0 until childCount) (getChildAt(i).tag as? PhotoCell)?.check(selected)
}

/** Only attached cells decode a photo. The public thumbnail cache never sees these streams. */
internal fun MainActivity.privatePhotos(
    photos: List<LocalPhoto>, selected: Set<String>, start: Int, picking: Boolean = false,
    remember: (Int) -> Unit
): GridView {
    val vault = picking || photos.firstOrNull()?.task?.privateDownload == true
    val side = if (vault) 117 else 112
    val edge = if (vault) Gravity.END else Gravity.START
    val rows = object : BaseAdapter() {
        override fun getCount() = photos.size
        override fun getItem(position: Int) = photos[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, recycle: View?, parent: ViewGroup): View {
            val cell = recycle?.tag as? PhotoCell ?: PhotoCell(this@privatePhotos, side, edge, vault, picking)
            cell.bind(photos[position], selected)
            return cell.view
        }
    }
    return GridView(this).apply {
        numColumns = 3
        horizontalSpacing = dp(4)
        verticalSpacing = dp(4)
        pad(8, 8)
        adapter = rows
        setRecyclerListener { (it.tag as? PhotoCell)?.reset() }
        setOnScrollListener(object : AbsListView.OnScrollListener {
            override fun onScroll(view: AbsListView, first: Int, visible: Int, total: Int) {
                if (visible > 0) remember(first)
            }
            override fun onScrollStateChanged(view: AbsListView, state: Int) = Unit
        })
        if (start > 0 && photos.isNotEmpty()) setSelection(start.coerceAtMost(photos.lastIndex))
    }
}

private class PhotoCell(
    private val activity: MainActivity, private val side: Int, edge: Int, private val vault: Boolean,
    private val picking: Boolean
) : View.OnAttachStateChangeListener {
    private var bound: LocalPhoto? = null
    private var loading: Job? = null
    private var selecting = false
    private val photo = ImageView(activity).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
    private val mark = FrameLayout(activity)
    val view = FrameLayout(activity).apply {
        tag = this@PhotoCell
        layoutParams = AbsListView.LayoutParams(full, activity.dp(side))
        background = activity.shape(if (vault) 0xff2b2b2b.toInt() else activity.surface, 4)
        clipToOutline = true
        place(activity.icon(R.drawable.lib_photo, if (vault) yellow else activity.soft), 28, 28)
        place(photo)
        place(mark, 40, 40, Gravity.TOP or edge)
        mark.action { bound?.toggle?.invoke() }
        if (!vault) place(activity.buttonIcon(R.drawable.player_fullscreen, "Vista previa", Color.WHITE) {
            bound?.preview?.invoke()
        }.apply { background = activity.shape(0x60000000, 20) }, 40, 40, Gravity.START or Gravity.BOTTOM)
        action { bound?.let { if (selecting) it.toggle() else it.open() } }
        setOnLongClickListener { bound?.toggle?.invoke(); true }
        addOnAttachStateChangeListener(this@PhotoCell)
    }

    fun bind(item: LocalPhoto, selected: Set<String>) {
        if (bound?.task != item.task) reset()
        bound = item
        view.contentDescription = item.task.title
        check(selected)
        if (view.isAttachedToWindow) load()
    }

    fun check(selected: Set<String>) {
        val item = bound ?: return
        selecting = picking || selected.isNotEmpty()
        view.isSelected = (if (picking) item.task.uri else item.task.id) in selected
        view.isActivated = view.isSelected
        mark.removeAllViews()
        mark.isVisible = !vault || selecting
        if (mark.isVisible) {
            mark.contentDescription = activity.uiText(if (view.isSelected) "Quitar selección" else "Seleccionar")
            mark.place(activity.checkmark(view.isSelected), 20, 20)
        }
    }

    private fun load() {
        if (loading != null) return
        val item = bound ?: return
        loading = activity.lifecycleScope.launch {
            try {
                val image = loadPhoto(item.read, activity.dp(side).coerceAtMost(448))
                if (bound?.task == item.task && view.isAttachedToWindow) photo.setImageBitmap(image)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                // Keep the placeholder and allow the user to retry in the full viewer.
            }
        }
    }

    override fun onViewAttachedToWindow(v: View) = load()
    override fun onViewDetachedFromWindow(v: View) {
        loading?.cancel()
        loading = null
        photo.setImageDrawable(null)
    }

    fun reset() {
        onViewDetachedFromWindow(view)
        bound = null
        view.contentDescription = null
    }
}
