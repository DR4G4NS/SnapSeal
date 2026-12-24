package org.snapseal.nativeapp

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.SweepGradient
import android.media.MediaMetadataRetriever
import android.util.AttributeSet
import android.widget.ImageView
import androidx.core.graphics.withClip
import java.io.InputStream
import java.nio.channels.SeekableByteChannel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

private val storedReader = Dispatchers.IO.limitedParallelism(2)
internal class StoredThumbnail(val image: Bitmap?, val duration: String)

internal suspend fun Trashed.thumbnail(pixels: Int) =
    task.storedThumbnail(pixels, { data.inputStream() }, { data.inputStream().channel })

/** Read only visible vault and trash entries. No public cache, filesystem
 * export, URI grants or playback session are involved. */
internal suspend fun Transfer.storedThumbnail(
    pixels: Int, input: () -> InputStream, channel: () -> SeekableByteChannel
): StoredThumbnail = withContext(storedReader) {
    val side = pixels.coerceIn(96, 384)
    if (image) return@withContext StoredThumbnail(loadPhoto(input, side), "")
    StreamSource(channel()).use { source ->
        val metadata = MediaMetadataRetriever()
        try {
            metadata.setDataSource(source)
            val millis = metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0
            ensureActive()
            val cover = if (format.audio) {
                val art = metadata.embeddedPicture
                if (art == null) null else try {
                    loadPhoto({ art.inputStream() }, side)
                } finally {
                    art.fill(0)
                }
            } else metadata.getScaledFrameAtTime(-1L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, side, side)
            StoredThumbnail(cover, durationText((millis / 1000L).toInt()))
        } finally { metadata.release() }
    }
}

/** One decoded image supplies both the background and the small centre label. */
internal open class LibraryArtwork @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : ImageView(context, attrs) {
    var disc = false
        set(value) {
            if (field != value) {
                field = value
                if (value) prepareRecord(width, height)
                invalidate()
            }
        }
    var privateView = false
    private class Record {
        val vinyl = Paint(Paint.ANTI_ALIAS_FLAG)
        val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = 0x30ffffff
        }
        val hole = Path()
        var edge = 0f
    }
    private var record: Record? = null

    init { scaleType = ScaleType.CENTER_CROP }

    private fun Record.prepare(cx: Float, cy: Float) {
        edge = minOf(cx, cy) * 2
        val dark = 0xff1a1a1c.toInt()
        val grey = 0xff4c4b4e.toInt()
        vinyl.shader = SweepGradient(cx, cy, intArrayOf(dark, dark, grey, dark, dark, dark, grey, dark, dark), null)
        ring.strokeWidth = (edge / 220f).coerceAtLeast(.5f)
        hole.reset()
        hole.addCircle(cx, cy, edge * .30f, Path.Direction.CW)
    }

    private fun prepareRecord(w: Int, h: Int) {
        if (!disc || w == 0 || h == 0) return
        val cd = record ?: Record().also { record = it }
        cd.prepare(w / 2f, h / 2f)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        prepareRecord(w, h)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!disc || drawable == null) return
        val cx = width / 2f
        val cy = height / 2f
        val cd = record ?: return
        val base = if (privateView) Color.BLACK else context.page
        canvas.drawColor((base and 0x00ffffff) or 0xbf000000.toInt())
        canvas.drawCircle(cx, cy, cd.edge * .45f, cd.vinyl)
        for (track in 1..5) canvas.drawCircle(cx, cy, cd.edge * (.30f + .025f * track), cd.ring)
        canvas.withClip(cd.hole) {
            scale(.6f, .6f, cx, cy)
            super.onDraw(this)
        }
    }
}
