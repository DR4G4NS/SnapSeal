package org.snapseal.nativeapp

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import android.util.LruCache
import android.view.ViewTreeObserver
import android.widget.ImageView
import androidx.lifecycle.lifecycleScope
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val ART_LIMIT = 5_000_000
private val artwork = object : LruCache<Pair<String, Int>, Bitmap>(16 * 1024 * 1024) {
    override fun sizeOf(key: Pair<String, Int>, value: Bitmap) = value.allocationByteCount
}
private val imageThreads = Dispatchers.IO.limitedParallelism(4)
private val buckets = intArrayOf(128, 256, 384, 512, 768, 1024, 1280)
internal fun artBucket(width: Int, height: Int): Int = buckets.firstOrNull { it >= maxOf(width, height) }
    ?: buckets.last()

internal fun artSample(width: Int, height: Int, target: Int): Int {
    var sample = 1
    val longest = maxOf(width, height)
    // Decode to within a factor of 1.5 of the requested edge, up to 1280 px.
    val limit = (target.coerceIn(128, 1280) * 3 / 2).coerceAtMost(1280)
    while (longest / sample > limit) sample *= 2
    return sample
}

private suspend fun loadArtwork(source: String, edge: Int): Bitmap? {
    val key = source to edge
    artwork.get(key)?.let { return it }
    return withContext(imageThreads) {
        ensureActive()
        artwork.get(key)?.let { return@withContext it }
        val connection = imageConnection(source)
        try {
            if (connection.contentLengthLong > ART_LIMIT) return@withContext null
            val data = connection.inputStream.use { stream ->
                val bytes = ByteArrayOutputStream()
                val buf = ByteArray(16384)
                while (true) {
                    ensureActive()
                    val n = stream.read(buf)
                    if (n < 0) break
                    if (bytes.size() + n > ART_LIMIT) return@withContext null
                    bytes.write(buf, 0, n)
                }
                bytes.toByteArray()
            }
            ensureActive()
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(data, 0, data.size, opts)
            if (opts.outWidth < 1 || opts.outHeight < 1) return@withContext null
            opts.inJustDecodeBounds = false
            opts.inSampleSize = artSample(opts.outWidth, opts.outHeight, edge)
            BitmapFactory.decodeByteArray(data, 0, data.size, opts)?.also {
                ensureActive()
                artwork.put(key, it)
            }
        } finally {
            connection.disconnect()
        }
    }
}


/** Android can reuse a display list when scrolling, without calling ImageView.onDraw.
 * Coalesce movement of nested scrollers and pagers into one visibility pass per window. */
internal class ArtViewport(private val activity: MainActivity) : ViewTreeObserver.OnScrollChangedListener {
    private val children = mutableSetOf<ArtworkView>()
    private val root get() = activity.window.decorView
    private var scheduled = false
    private val refresh = Runnable {
        scheduled = false
        for (child in children) child.refresh()
    }

    fun attach(view: ArtworkView) {
        if (children.isEmpty()) root.viewTreeObserver.addOnScrollChangedListener(this)
        children += view
        schedule()
    }

    fun detach(view: ArtworkView) {
        children -= view
        if (children.isEmpty()) {
            root.removeCallbacks(refresh)
            if (root.viewTreeObserver.isAlive) root.viewTreeObserver.removeOnScrollChangedListener(this)
            scheduled = false
        }
    }

    fun schedule() {
        if (scheduled || children.isEmpty()) return
        scheduled = true
        root.postOnAnimationDelayed(refresh, 32)
    }

    override fun onScrollChanged() = schedule()
}

/** A long feed may hold hundreds of rows. Only visible covers own a job and a drawable. */
@android.annotation.SuppressLint("ViewConstructor") // Programmatic only. Requires a loader and URL.
internal class ArtworkView(
    private val activity: MainActivity,
    private var source: String,
    private val loader: suspend (String, Int) -> Bitmap? = ::loadArtwork
) : LibraryArtwork(activity) {
    private var job: Job? = null
    private var requested = 0
    private val visible = Rect()

    /** A recycled row must never display the previous clip, even for one frame. */
    fun bindImage(url: String) {
        if (url == source) return
        if (isAttachedToWindow && source.isNotBlank()) activity.artViewport.detach(this)
        release()
        source = url
        if (isAttachedToWindow && source.isNotBlank()) activity.artViewport.attach(this)
    }

    fun refresh() {
        if (!isAttachedToWindow || width == 0 || height == 0 || !isShown || !getLocalVisibleRect(visible)) {
            if (requested != 0) release()
            return
        }
        val edge = artBucket(width, height)
        if (edge == requested) return
        job?.cancel()
        requested = edge
        val target = source
        job = activity.lifecycleScope.launch {
            val image = try {
                loader(target, edge)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                null
            }
            ensureActive()
            if (image != null && target == source && isAttachedToWindow) setImageBitmap(image)
        }
    }

    private fun release() {
        job?.cancel()
        job = null
        requested = 0
        setImageDrawable(null)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (isAttachedToWindow) activity.artViewport.schedule()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isAttachedToWindow) activity.artViewport.schedule()
    }

    override fun onDetachedFromWindow() {
        if (source.isNotBlank()) activity.artViewport.detach(this)
        release()
        super.onDetachedFromWindow()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (source.isNotBlank()) activity.artViewport.attach(this)
    }
}

fun MainActivity.art(clip: Clip, radius: Int = 6): ImageView =
    ArtworkView(this, clip.cover).apply {
        background = shape(surface, radius)
        clipToOutline = true
    }
