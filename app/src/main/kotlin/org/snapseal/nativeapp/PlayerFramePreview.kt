package org.snapseal.nativeapp

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.core.net.toUri
import androidx.core.view.isVisible
import kotlinx.coroutines.Dispatchers

private val frameWorker = Dispatchers.IO.limitedParallelism(1)

internal class LocalFrameReader(
    private val resolver: ContentResolver, private val uri: Uri, private val width: Int
) : SeekFrameReader<Bitmap> {
    private var retriever: MediaMetadataRetriever? = null

    private fun open(): MediaMetadataRetriever {
        val decoder = MediaMetadataRetriever()
        retriever = decoder
        // Use an already granted descriptor, never a URL or a path.
        checkNotNull(resolver.openAssetFileDescriptor(uri, "r")).use { asset ->
            if (asset.declaredLength >= 0) {
                decoder.setDataSource(asset.fileDescriptor, asset.startOffset, asset.declaredLength)
            } else {
                check(asset.startOffset == 0L)
                decoder.setDataSource(asset.fileDescriptor)
            }
        }
        return decoder
    }

    override fun read(timeUs: Long): Bitmap? {
        val decoder = retriever ?: open()
        val result = decoder.getScaledFrameAtTime(
            timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, width, width * 5 / 8
        ) ?: return null
        // Some codecs return wider formats even when asked for a small frame.
        if (result.allocationByteCount <= 384 * 1024) return result
        result.recycle()
        return null
    }

    override fun close() {
        retriever?.release()
        retriever = null
    }
}

/** The mask also serves the vault, where this optional component is absent. */
internal class PlayerFramePreview(
    screen: PlayerScreen, source: String, private val allowed: () -> Boolean
) {
    private val activity = screen.activity
    private val resolver = activity.applicationContext.contentResolver
    private val uri = source.toUri()
    private val pixels = activity.dp(120).coerceIn(120, 320)
    val view = ImageView(activity).apply {
        background = activity.shape(Color.BLACK, 5)
        foreground = activity.shape(Color.TRANSPARENT, 5, Color.WHITE)
        scaleType = ImageView.ScaleType.CENTER_CROP
        clipToOutline = true
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        visibility = View.GONE
    }
    private val frames = PlayerSeekFrames(
        screen.scope, frameWorker, { LocalFrameReader(resolver, uri, pixels) },
        { frame ->
            val visible = frame?.takeIf { view.isAttachedToWindow && allowed() }
            view.setImageBitmap(visible)
            view.isVisible = visible != null
        }
    )

    fun seek(position: Long, duration: Long, availableHeight: Int): Boolean {
        if (!allowed() || availableHeight < activity.dp(36)) {
            stop()
            return false
        }
        val height = minOf(activity.dp(75), availableHeight)
        val size = view.layoutParams as LinearLayout.LayoutParams
        if (size.height != height) {
            size.height = height
            size.width = height * 8 / 5
            view.layoutParams = size
        }
        frames.seek(position, duration)
        return true
    }

    fun stop() = frames.stop()
}
