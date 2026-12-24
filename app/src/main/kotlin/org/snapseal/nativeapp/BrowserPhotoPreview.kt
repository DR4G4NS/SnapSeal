package org.snapseal.nativeapp

import android.graphics.Bitmap
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.viewpager.widget.PagerAdapter
import androidx.viewpager.widget.ViewPager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/** A photo can be saved directly or marked for the batch in the grid below. */
internal fun MainActivity.webPhotoPreview(
    photos: List<Clip>, first: Int,
    selected: MutableSet<Int> = mutableSetOf(),
    saved: MutableMap<Int, Transfer> = mutableMapOf(),
    refresh: () -> Unit = {},
    load: suspend (String, Int) -> Bitmap? = ::readWebPicture,
    publish: suspend (Clip) -> Transfer = { downloadCover(it) }
) {
    if (first !in photos.indices) return
    val frame = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
    val pager = ViewPager(this)
    val pages = mutableMapOf<Int, BrowserPhotoPage>()
    val top = row().apply { setBackgroundColor(0xbf000000.toInt()) }
    val bottom = column().apply { setBackgroundColor(0xbf000000.toInt()) }
    var index = first
    var saving: Int? = null
    var job: Job? = null
    var closed = false
    lateinit var render: () -> Unit

    fun showControls(show: Boolean) {
        top.isVisible = show
        bottom.isVisible = show
    }

    fun savePhoto(position: Int) {
        if (saving != null || position in saved) return
        saving = position
        val photo = photos[position]
        val title = photo.pictureName(position, photos.size)
        job = lifecycleScope.launch(start = CoroutineStart.LAZY) {
            try {
                val result = publish(photo.copy(title = title))
                ensureActive()
                saved[position] = result
                selected.remove(position)
                refresh()
                message("Foto guardada en Mis archivos")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (!closed) message(error.userMessage())
            } finally {
                saving = null
                job = null
                if (!closed) render()
            }
        }
        render()
        job?.start()
    }

    render = {
        val position = index
        val item = photos[position]
        val file = saved[position]
        val multiple = photos.size > 1
        val white = Color.WHITE
        top.removeAllViews()
        bottom.removeAllViews()
        top.put(buttonIcon(R.drawable.ic_back, "Atrás", white) { back() }, 46, 48)
        top.put(label("${position + 1} / ${photos.size}", 15, white, true), 0, full, 1f, left = 4)
        top.put(buttonIcon(R.drawable.web_zoom, "Ampliar o ajustar foto", white) {
            pages[index]?.toggleZoom()
        }, 44, 48)
        top.put(buttonIcon(R.drawable.ic_copy, "Copiar enlace", white) { copyBrowserUrl(item.pictureLink) }, 44, 48)
        top.put(buttonIcon(R.drawable.ic_share, if (file == null) "Compartir enlace" else "Compartir foto", white) {
            if (file == null) shareBrowserUrl(item.pictureLink) else shareLocal(listOf(file))
        }, 46, 48, right = 4)
        bottom.put(label(item.title, 15, white, true, 2), left = 16, right = 16, top = 10)
        bottom.put(label(item.author, 12, 0xffd0d0d0.toInt()), left = 16, right = 16, top = 3)
        bottom.put(row().apply {
            if (multiple) put(buttonIcon(R.drawable.ic_back, "Foto anterior", white) {
                pager.setCurrentItem((position - 1 + photos.size) % photos.size, position > 0)
            }, 44, 48)
            if (multiple && file == null) {
                val marked = position in selected
                put(buttonIcon(if (marked) R.drawable.ic_check else R.drawable.site_plus,
                    if (marked) "Desmarcar" else "Seleccionar", if (marked) blackInk else white) {
                    if (!selected.add(position)) selected.remove(position)
                    refresh()
                    render()
                }.apply {
                    background = shape(if (marked) yellow else 0xff393939.toInt(), 22)
                }, 44, 44, right = 6)
            }
            val caption = when {
                file != null -> "Ver foto"
                saving == position -> "Cancelar"
                else -> "Descargar foto"
            }
            put(pill(caption) {
                when {
                    file != null -> openLibraryGallery(file, saved.toSortedMap().values.toList())
                    saving == position -> job?.cancel()
                    else -> savePhoto(position)
                }
            }.apply {
                pad(5, 2)
                maxLines = 2
                isEnabled = file != null || saving == null || saving == position
                alpha = if (isEnabled) 1f else .5f
            }, 0, 46, 1f, left = 4, right = 4)
            if (multiple) put(buttonIcon(R.drawable.ic_forward, "Foto siguiente", white) {
                pager.setCurrentItem((position + 1) % photos.size, position < photos.lastIndex)
            }, 44, 48)
            if (!multiple) pad(12)
        }, full, 64, bottom = 4)
    }

    pager.adapter = object : PagerAdapter() {
        override fun getCount() = photos.size
        override fun isViewFromObject(view: View, item: Any) = view === item
        override fun instantiateItem(container: ViewGroup, position: Int): Any {
            val page = BrowserPhotoPage(this@webPhotoPreview, photos[position], load) {
                showControls(!top.isVisible)
            }
            pages[position] = page
            container.addView(page)
            return page
        }
        override fun destroyItem(container: ViewGroup, position: Int, item: Any) {
            pages.remove(position)
            container.removeView(item as View)
        }
    }
    pager.addOnPageChangeListener(object : ViewPager.SimpleOnPageChangeListener() {
        override fun onPageSelected(position: Int) {
            pages[index]?.resetZoom()
            index = position
            showControls(true)
            render()
        }
    })
    pager.setCurrentItem(first, false)
    frame.place(pager)
    frame.place(top, full, 52, Gravity.TOP)
    frame.place(bottom, full, wrap, Gravity.BOTTOM)
    render()
    push(frame, dispose = {
        closed = true
        job?.cancel()
        pager.adapter = null
        pages.clear()
    }, onBack = {
        when {
            pages[index]?.resetZoom() == true -> true
            !top.isVisible -> { showControls(true); true }
            else -> false
        }
    })
}
