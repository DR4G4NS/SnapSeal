package org.snapseal.nativeapp

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ImageDecoder
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.core.view.isVisible
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import kotlin.math.min

private val previewWorkers = Dispatchers.IO.limitedParallelism(2)
private const val MAX_PHOTO_BYTES = 16 * 1024 * 1024

/**
 * A full-size preview follows the image download limit. Decode just the displayed
 * resolution and never put private previews into the shared artwork cache.
 */
internal suspend fun readWebPicture(source: String, edge: Int): Bitmap? = withContext(previewWorkers) {
    val image = photoUrl(source, displayed = true) ?: return@withContext null
    ensureActive()
    val web = imageConnection(image)
    val bytes = try {
        if (web.contentLengthLong > MAX_PHOTO_BYTES) return@withContext null
        web.inputStream.use { stream ->
            val data = ByteArrayOutputStream(32 * 1024)
            val buffer = ByteArray(16 * 1024)
            while (true) {
                ensureActive()
                val count = stream.read(buffer)
                if (count < 0) break
                if (data.size() + count > MAX_PHOTO_BYTES) return@withContext null
                data.write(buffer, 0, count)
            }
            data.toByteArray()
        }
    } finally {
        web.disconnect()
    }
    ensureActive()
    ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
        require(info.mimeType in photoMime)
        val width = info.size.width
        val height = info.size.height
        val longest = maxOf(width, height)
        val side = edge.coerceIn(128, 2048)
        if (longest > side) decoder.setTargetSize(
            (width.toLong() * side / longest).toInt().coerceAtLeast(1),
            (height.toLong() * side / longest).toInt().coerceAtLeast(1)
        )
    }
}

internal data class PhotoTransform(val scale: Float = 1f, val x: Float = 0f, val y: Float = 0f) {
    /** Keep the focal point under the fingers and clamp movement to visible pixels. */
    fun move(
        width: Int, height: Int, imageWidth: Int, imageHeight: Int,
        zoom: Float = scale, focusX: Float = width / 2f, focusY: Float = height / 2f,
        dx: Float = 0f, dy: Float = 0f
    ): PhotoTransform {
        if (width < 1 || height < 1 || imageWidth < 1 || imageHeight < 1 || !zoom.isFinite()) return PhotoTransform()
        val target = zoom.coerceIn(1f, 5f)
        if (target == 1f) return PhotoTransform()
        val factor = min(width.toFloat() / imageWidth, height.toFloat() / imageHeight) * target
        val maxX = ((imageWidth * factor - width) / 2f).coerceAtLeast(0f)
        val maxY = ((imageHeight * factor - height) / 2f).coerceAtLeast(0f)
        val ratio = target / scale
        val tx = x * ratio + (focusX - width / 2f) * (1 - ratio) + dx
        val ty = y * ratio + (focusY - height / 2f) * (1 - ratio) + dy
        return PhotoTransform(target, tx.coerceIn(-maxX, maxX), ty.coerceIn(-maxY, maxY))
    }
}

@android.annotation.SuppressLint("ViewConstructor") // Created by the pager with a specific source and controls.
internal class BrowserPhotoPage(
    private val activity: MainActivity,
    private val photo: Clip,
    private val load: suspend (String, Int) -> Bitmap?,
    private val toggleControls: () -> Unit
) : FrameLayout(activity) {
    private var transform = PhotoTransform()
    private val spinner = activity.spinner()
    private val retry = activity.pill("Reintentar") { loadImage() }
    private lateinit var image: ImageView
    private var lastX = 0f
    private var lastY = 0f

    init {
        clipChildren = true
        contentDescription = activity.uiText("Mostrar u ocultar controles")
        isClickable = true
        isFocusable = true
        place(spinner, 36, 36)
        place(retry, wrap, 44, Gravity.CENTER)
        loadImage()
    }

    private fun loadImage() {
        if (::image.isInitialized) removeView(image)
        spinner.isVisible = true
        retry.isVisible = false
        image = ArtworkView(activity, photo.cover) { source, edge ->
            val result = try {
                load(source, maxOf(1536, edge * 2).coerceAtMost(2048))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            spinner.isVisible = false
            retry.isVisible = result == null
            result
        }.apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = photo.title
            setBackgroundColor(Color.TRANSPARENT)
        }
        addView(image, 0, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        render(PhotoTransform())
    }

    private fun render(frame: PhotoTransform) {
        transform = frame
        image.scaleX = frame.scale
        image.scaleY = frame.scale
        image.translationX = frame.x
        image.translationY = frame.y
    }

    fun resetZoom(): Boolean {
        if (transform.scale == 1f) return false
        render(PhotoTransform())
        return true
    }

    fun toggleZoom(x: Float = width / 2f, y: Float = height / 2f) {
        val picture = image.drawable ?: return
        if (!resetZoom()) render(transform.move(width, height, picture.intrinsicWidth, picture.intrinsicHeight,
            zoom = 2.5f, focusX = x, focusY = y))
    }

    private val scale = ScaleGestureDetector(activity, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            val picture = image.drawable ?: return false
            render(transform.move(width, height, picture.intrinsicWidth, picture.intrinsicHeight,
                zoom = transform.scale * detector.scaleFactor, focusX = detector.focusX, focusY = detector.focusY))
            return true
        }
    }).apply { isQuickScaleEnabled = false }

    private val gestures = GestureDetector(activity, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onSingleTapConfirmed(e: MotionEvent) = performClick()
        override fun onDoubleTap(e: MotionEvent): Boolean {
            toggleZoom(e.x, e.y)
            return true
        }
    })

    override fun performClick(): Boolean {
        super.performClick()
        toggleControls()
        return true
    }

    // GestureDetector handles the delayed click, including the accessibility action.
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN || event.actionMasked == MotionEvent.ACTION_POINTER_DOWN)
            parent?.requestDisallowInterceptTouchEvent(transform.scale > 1f || event.pointerCount > 1)
        scale.onTouchEvent(event)
        gestures.onTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_MOVE && !scale.isInProgress &&
            event.pointerCount == 1 && transform.scale > 1f) {
            image.drawable?.let {
                render(transform.move(width, height, it.intrinsicWidth, it.intrinsicHeight,
                    dx = event.x - lastX, dy = event.y - lastY))
            }
        }
        val next = if (event.actionMasked == MotionEvent.ACTION_POINTER_UP && event.actionIndex == 0) 1 else 0
        lastX = event.getX(next)
        lastY = event.getY(next)
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL)
            parent?.requestDisallowInterceptTouchEvent(false)
        return true
    }
}
