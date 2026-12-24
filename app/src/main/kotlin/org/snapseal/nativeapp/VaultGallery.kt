package org.snapseal.nativeapp

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.viewpager.widget.PagerAdapter
import androidx.viewpager.widget.ViewPager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** All pages stay inside VaultScreen's secure root. Adjacent pages load only a
 * sampled image. No player service, public URI or persistent thumbnail is created.
 */
internal class VaultGallery(
    private val owner: MainActivity,
    private val photos: List<VaultEntry>,
    initial: VaultEntry,
    private val leave: () -> Unit,
    private val unlock: (VaultEntry) -> Unit,
    private val delete: (VaultEntry) -> Unit
) {
    private val pager = ViewPager(owner)
    private val heading = owner.label(initial.task.title, 16, Color.WHITE, true)
    private val positionLabel = owner.label("", 12, Color.WHITE)
    private val toolbar = owner.column()
    private val pages = mutableSetOf<PhotoPage>()
    private var current = photos.indexOf(initial).also { require(it >= 0) }
    private var active: PhotoPage? = null
    private var settled = true
    val view = FrameLayout(owner)

    private inner class PhotoPage(val entry: VaultEntry) {
        val canvas = FrameLayout(owner)
        private val image = LibraryZoom(owner).apply {
            contentDescription = entry.task.title
            setOnClickListener { toolbar.isVisible = !toolbar.isVisible }
        }
        private val loading = owner.spinner()
        private val error = owner.uiLabel("No se pudo abrir la imagen.", 14, Color.WHITE).apply {
            isVisible = false
            gravity = Gravity.CENTER
        }
        private var job: Job? = null

        init {
            canvas.place(image)
            canvas.place(loading, 32, 32)
            canvas.place(error, full, 56)
        }

        fun load(primary: Boolean) {
            clear()
            if (!pages.contains(this)) return
            canvas.importantForAccessibility = if (primary) View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
                else View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            loading.isVisible = primary
            error.isVisible = false
            job = owner.lifecycleScope.launch {
                try {
                    val bitmap = loadPhoto(entry::open, if (primary) 2560 else 384)
                    image.setImageBitmap(bitmap)
                    image.fitImage()
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    error.isVisible = true
                } finally {
                    loading.isVisible = false
                }
            }
        }

        fun clear() {
            job?.cancel()
            job = null
            image.setImageDrawable(null)
        }
    }

    init {
        require(photos.all { it.task.privateDownload && it.task.image })
        view.setBackgroundColor(Color.BLACK)
        view.place(pager)
        pager.addOnPageChangeListener(object : ViewPager.SimpleOnPageChangeListener() {
            override fun onPageScrollStateChanged(state: Int) {
                settled = state == ViewPager.SCROLL_STATE_IDLE
            }
        })
        toolbar.background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(0xbb000000.toInt(), 0x88000000.toInt(), Color.TRANSPARENT))
        toolbar.put(owner.row().apply {
            put(owner.buttonIcon(R.drawable.ic_back, "Atrás", Color.WHITE, leave), 48, 48)
            put(owner.column().apply {
                gravity = Gravity.CENTER_VERTICAL
                put(heading)
                if (photos.size > 1) put(positionLabel)
            }, 0, full, 1f, left = 4, right = 8)
            put(owner.buttonIcon(R.drawable.lib_unlock, "Desbloquear", Color.WHITE) {
                if (settled && pager.currentItem == current) unlock(photos[current])
            }, 48, 48)
            put(owner.buttonIcon(R.drawable.ic_trash, "Eliminar", Color.WHITE) {
                if (settled && pager.currentItem == current) delete(photos[current])
            }, 48, 48, right = 4)
        }, full, 56)
        view.place(toolbar, full, 120, Gravity.TOP)
        pager.adapter = object : PagerAdapter() {
            override fun getCount() = photos.size
            override fun isViewFromObject(view: View, other: Any) = view === (other as PhotoPage).canvas

            override fun instantiateItem(container: ViewGroup, position: Int): Any {
                val page = PhotoPage(photos[position])
                pages.add(page)
                container.addView(page.canvas)
                if (position != current) page.load(false)
                return page
            }

            override fun setPrimaryItem(container: ViewGroup, position: Int, item: Any) {
                val page = item as PhotoPage
                if (active === page) return
                active?.load(false)
                active = page
                current = position
                heading.text = photos[position].task.title
                positionLabel.text = owner.getString(R.string.lib_photo_position, position + 1, photos.size)
                toolbar.isVisible = true
                page.load(true)
            }

            override fun destroyItem(container: ViewGroup, position: Int, item: Any) {
                val page = item as PhotoPage
                if (page === active) active = null
                pages.remove(page)
                page.clear()
                container.removeView(page.canvas)
            }
        }
        pager.setCurrentItem(current, false)
    }

    fun dispose() {
        pager.adapter = null
        pages.forEach { it.clear() }
        pages.clear()
        active = null
        heading.text = ""
    }
}
