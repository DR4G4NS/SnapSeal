package org.snapseal.nativeapp

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ProgressBar
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI

private val photoExtension = Regex("""(?i)\.(?:jpe?g|png|webp|avif|gif)$""")
internal val photoMime = setOf("image/jpeg", "image/png", "image/webp", "image/avif", "image/gif")
private val otherFile = Regex("""(?i)\.(?:html?|svgz?|ico|zip|pdf|docx?|xlsx?|js|xml|json|css|ttf|woff2?)$""")

internal fun photoUrl(raw: String?, mime: String = "", displayed: Boolean = false): String? {
    val url = publicAsset(raw)?.substringBefore('#') ?: return null
    val type = mime.substringBefore(';').lowercase()
    if (type.isNotBlank() && type !in photoMime && type != "application/octet-stream") return null
    val path = URI(url).path.orEmpty()
    if (otherFile.containsMatchIn(path) || mediaUrl(url) != null || linkIn(url) != url) return null
    return url.takeIf { displayed || type in photoMime || photoExtension.containsMatchIn(path) }
}

fun MainActivity.openWebPhoto(url: String): Boolean {
    val image = photoUrl(url) ?: return false
    val title = URI(image).path.orEmpty().substringAfterLast('/').substringBeforeLast('.').ifBlank { "Foto" }
    webPhotoGallery(listOf(Clip(image, browserTitle(title, image), browserHost(image), image)))
    return true
}

internal fun pagePictures(json: String?, page: String): List<Clip> {
    if (json == null || json.length > 300_000) return emptyList()
    val rows = runCatching { JSONArray(json) }.getOrNull() ?: return emptyList()
    return pagePictureRows(rows.items(), page)
}

internal fun pagePictureRows(rows: List<JSONObject>, page: String): List<Clip> {
    if (!screenPageAllowed(page)) return emptyList()
    return rows.take(60).mapNotNull { row ->
        val kind = row.text("kind")
        if (kind !in setOf("link", "image", "poster", "background")) return@mapNotNull null
        if ((kind == "image" || kind == "background") && (minOf(row.optInt("width"), row.optInt("height")) < 160 ||
            maxOf(row.optInt("width"), row.optInt("height")) < 300)) return@mapNotNull null
        val cover = photoUrl(screenAsset(row.text("url")), displayed = kind != "link") ?: return@mapNotNull null
        val name = browserTitle(row.text("title"), cover)
        Clip(page, name, browserHost(cover), cover)
    }.distinctBy { it.cover }
}

private class PictureCell(context: Context) : FrameLayout(context) {
    val badge = FrameLayout(context)
    var cover = ""
    val picture = FrameLayout(context)
    init {
        place(picture)
        place(badge, 24, 24, Gravity.END or Gravity.TOP, 7, 7)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val side = MeasureSpec.getSize(widthMeasureSpec)
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(side, MeasureSpec.EXACTLY))
    }
}

internal val Clip.pictureLink get() = if (itemIndex > 0) url else cover
internal fun Clip.pictureName(position: Int, total: Int) =
    if (itemIndex == 0 && total == 1) title else "${title.take(58)} - ${itemIndex.takeIf { it > 0 } ?: position + 1}"

internal fun MainActivity.webPhotoGallery(photos: List<Clip>, privateSession: Boolean = false) {
    val items = photos.distinctBy { it.cover }.take(60)
    if (items.isEmpty()) return message("No se encontraron fotos públicas en la página.")
    if (items.size == 1) return webPhotoPreview(items, 0)
    val selected = mutableSetOf<Int>()
    val savedFiles = mutableMapOf<Int, Transfer>()
    val panel = column()
    val count = label("", 18, ink, true)
    val toggle = label("", 14, ink, true)
    val button = pill("Descargar") {}
    val grid = GridView(this).apply {
        numColumns = (resources.configuration.screenWidthDp / 110).coerceIn(2, 6)
        verticalSpacing = dp(4)
        horizontalSpacing = dp(4)
        stretchMode = GridView.STRETCH_COLUMN_WIDTH
        pad(6, 6)
    }
    val progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
        visibility = View.GONE
    }
    lateinit var adapter: BaseAdapter
    var saving: Job? = null
    fun refresh() {
        val busy = saving != null
        count.text = getString(R.string.site_selected_photos, selected.size, items.size)
        val remaining = items.size - savedFiles.size
        toggle.text = uiText(if (remaining == selected.size) "Desmarcar todo" else "Seleccionar todo")
        toggle.isEnabled = !busy
        toggle.visibility = if (remaining == 0) View.GONE else View.VISIBLE
        button.text = when {
            busy -> uiText("Cancelar")
            remaining == 0 -> uiText("Cerrar")
            selected.isEmpty() -> uiText("Descargar")
            else -> uiFormat("Descargar ({0})", selected.size.toString())
        }
        button.isEnabled = busy || selected.isNotEmpty() || remaining == 0
        button.alpha = if (button.isEnabled) 1f else .5f
        progress.visibility = if (busy) View.VISIBLE else View.GONE
        adapter.notifyDataSetChanged()
    }
    fun togglePicture(index: Int) {
        if (saving != null || index in savedFiles) return
        if (!selected.add(index)) selected.remove(index)
        refresh()
    }
    fun preview(index: Int) {
        if (saving != null) return
        webPhotoPreview(items, index, selected, savedFiles, ::refresh)
    }
    adapter = object : BaseAdapter() {
        override fun getCount() = items.size
        override fun getItem(position: Int) = items[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val item = items[position]
            val cell = convertView as? PictureCell ?: PictureCell(this@webPhotoGallery)
            if (cell.cover != item.cover) {
                cell.cover = item.cover
                cell.picture.removeAllViews()
                val thumb = if (privateSession) ArtworkView(this@webPhotoGallery, item.cover, ::readWebPicture)
                    else art(item)
                cell.picture.place(thumb)
            }
            cell.isSelected = position in selected
            cell.contentDescription = uiFormat("Foto {0} · {1}", (item.itemIndex.takeIf { it > 0 } ?: position + 1).toString(), item.title)
            cell.badge.removeAllViews()
            if (position in savedFiles) {
                cell.badge.place(icon(R.drawable.ic_check, blackInk).apply {
                    background = shape(yellow, 12)
                    pad(4, 4)
                })
                cell.contentDescription = "${cell.contentDescription} · ${uiText("Foto guardada en Mis archivos")}"
            } else cell.badge.place(checkmark(cell.isSelected))
            cell.action { if (position in savedFiles) preview(position) else togglePicture(position) }
            cell.setOnLongClickListener {
                preview(position)
                true
            }
            return cell
        }
    }
    grid.adapter = adapter
    toggle.action {
        if (items.size - savedFiles.size == selected.size) selected.clear()
        else selected.addAll(items.indices.filterNot(savedFiles::containsKey))
        refresh()
    }
    button.action {
        if (saving != null) {
            saving?.cancel()
            return@action
        }
        if (items.size == savedFiles.size) {
            pop()
            return@action
        }
        val indices = selected.sorted()
        if (indices.isEmpty()) return@action
        progress.max = indices.size
        progress.progress = 0
        saving = lifecycleScope.launch(start = CoroutineStart.LAZY) {
            var saved = 0
            try {
                for ((step,index) in indices.withIndex()) {
                    ensureActive()
                    val item = items[index]
                    val name = item.pictureName(index, items.size)
                    try {
                        savedFiles[index] = downloadCover(item.copy(title = name))
                        saved++
                        selected.remove(index)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // Keep failed pictures selected for the next attempt.
                    }
                    progress.progress = step + 1
                    refresh()
                }
                if (selected.isEmpty()) {
                    message("Fotos guardadas en Mis archivos · $saved")
                    if (isTop(panel)) pop()
                } else message("Guardadas $saved de ${indices.size}. Puedes reintentar las demás.")
            } finally {
                saving = null
                if (panel.isAttachedToWindow) refresh()
            }
        }
        refresh()
        saving?.start()
    }
    panel.put(row().apply {
        put(buttonIcon(R.drawable.ic_close, "Cerrar fotos") { pop() }, 48, 48)
        put(count, 0, full, 1f)
        put(toggle, wrap, full, right = 16)
    }, full, 56)
    panel.put(row().apply {
        put(uiLabel("Mantén pulsada una foto para verla.", 13, soft, lines = 2), 0, wrap, 1f, left = 16)
        put(uiLabel("Ver foto", 14, ink, true).apply {
            pad(16)
            action { preview(selected.minOrNull() ?: grid.firstVisiblePosition.coerceAtLeast(0)) }
        }, wrap, 44)
    }, full, wrap, bottom = 4)
    panel.put(grid, full, 0, 1f)
    panel.put(progress, full, 4)
    panel.put(button, full, 44, left = 16, right = 16, top = 12, bottom = 16)
    refresh()
    push(panel, dispose = { saving?.cancel() })
}
