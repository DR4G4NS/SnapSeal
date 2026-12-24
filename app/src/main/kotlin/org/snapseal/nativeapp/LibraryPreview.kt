package org.snapseal.nativeapp

import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.MediaDataSource
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.SeekBar
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.channels.SeekableByteChannel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val photoDecoder = Dispatchers.IO.limitedParallelism(2)

internal suspend fun loadPhoto(open: () -> InputStream, longestSide: Int = 2560): Bitmap = withContext(photoDecoder) {
    require(longestSide > 0)
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    open().use { BitmapFactory.decodeStream(it, null, options) }
    check(options.outHeight > 0 && options.outWidth > 0)
    options.inJustDecodeBounds = false
    options.inSampleSize = 1
    while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize > longestSide)
        options.inSampleSize *= 2
    ensureActive()
    open().use { BitmapFactory.decodeStream(it, null, options) } ?: error("Imagen no compatible")
}

internal fun MainActivity.showLibraryImage(item: Transfer, items: List<Transfer>) {
    openLibraryGallery(item, items)
}

internal class StreamSource(private val stream: SeekableByteChannel) : MediaDataSource() {
    @Synchronized override fun getSize(): Long = stream.size()
    @Synchronized override fun close() = stream.close()
    @Synchronized override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (size == 0) return 0
        if (position < 0 || position >= stream.size()) return -1
        if (stream.position() != position) stream.position(position)
        return stream.read(ByteBuffer.wrap(buffer, offset, size))
    }
}

// The Recycle Bin owns its preview. Use the same local decoder and lifecycle
// as the vault, without putting an unregistered file in the public queue.
internal class LibraryPreview(
    private val activity: MainActivity, private val item: Transfer,
    private val restore: (LibraryPreview) -> Unit, private val delete: (LibraryPreview) -> Unit
) {
    private val image = LibraryZoom(activity)
    private val canvas = object : FrameLayout(activity) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val width = MeasureSpec.getSize(widthMeasureSpec)
            val h = if (item.image || item.format.audio) minOf(width, activity.dp(328)) else width * 9 / 16
            super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
        }
    }.apply {
        background = activity.shape(Color.BLACK, 8)
        clipToOutline = true
    }
    private val status = activity.uiLabel("Abriendo…", 14, Color.WHITE, lines = 3).apply {
        gravity = Gravity.CENTER
    }
    private val elapsed = activity.label("0:00", 10, activity.soft)
    private val duration = activity.label("0:00", 10, activity.soft)
    private val seek = SeekBar(activity).apply {
        contentDescription = activity.uiText("Posición de reproducción")
        progressTintList = ColorStateList.valueOf(yellow)
        thumbTintList = ColorStateList.valueOf(yellow)
        progressBackgroundTintList = ColorStateList.valueOf(activity.line)
        isEnabled = false
    }
    private var scrubbing = false
    private var job: Job? = null
    private var player: LibraryStreamPlayer? = null
    private val toggle = activity.buttonIcon(R.drawable.ic_play, "Reproducir", Color.WHITE) {
        player?.toggle()
    }.apply {
        pad(17, 17)
        background = activity.shape(0x55000000, 33)
        isVisible = false
    }
    val view = with(activity) {
        column().apply {
            put(buttonIcon(R.drawable.ic_back, "Atrás") { pop() }, 48, 48, left = 4)
            val content = column().apply {
                canvas.place(status)
                put(canvas, full, wrap, left = 16, top = 8, right = 16)
                put(label(item.title, 16, ink).apply {
                    minimumHeight = dp(24)
                    gravity = Gravity.CENTER
                    marquee()
                }, left = 32, top = 32, right = 32)
                if (!item.image) {
                    put(seek, full, 32, left = 4, top = 20, right = 4)
                    put(row().apply {
                        put(elapsed, wrap)
                        put(View(activity), 0, 1, 1f)
                        put(duration, wrap)
                    }, left = 16, right = 16)
                }
                put(row().apply {
                    background = shape(page, 12, line)
                    put(icon(item.kindIcon, soft), 24, 24, left = 16)
                    put(label(listOf(item.extension.uppercase(), bytesText(item.size))
                        .filter(String::isNotBlank).joinToString("  ·  "), 14, ink), 0, full, 1f, left = 12)
                    val path = if (item.destination.isBlank()) "Descargas/SnapSeal" else "Carpeta original"
                    put(uiLabel(path, 12, soft, lines = 2).apply { gravity = Gravity.END or Gravity.CENTER_VERTICAL },
                        0, full, 1f, right = 16)
                }, full, 68, left = 16, top = 24, right = 16, bottom = 8)
            }
            put(scroll(content), full, 0, 1f)
            put(row().apply {
                put(pill("Eliminar", false) { confirm(delete) }, 0, 44, 1f, left = 16, right = 4)
                put(pill("Restaurar") { confirm(restore) }, 0, 44, 1f, left = 4, right = 16)
            }, full, 76)
        }
    }

    private fun confirm(action: (LibraryPreview) -> Unit) {
        if (!activity.isTop(view)) return
        // Cancel also leaves a pending decoder paused. The user can return
        // to the same position without any automatic playback.
        player?.pause()
        action(this)
    }

    fun closeForCommit(): Boolean {
        if (!activity.isTop(view)) return false
        activity.pop()
        return true
    }

    fun start(input: () -> InputStream, channel: () -> SeekableByteChannel) {
        if (item.image) {
            canvas.place(image)
            job = activity.lifecycleScope.launch {
                try {
                    image.setImageBitmap(loadPhoto(input))
                    image.fitImage()
                    status.isVisible = false
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    status.setText(R.string.lib_open_failed)
                }
            }
            return
        }
        activity.playback.stop()
        val current = LibraryStreamPlayer(activity, !item.format.audio, item.privateDownload, ::update)
        player = current
        canvas.place(current.panel)
        if (item.format.audio) {
            current.panel.place(activity.icon(R.drawable.ic_music, yellow), 120, 120)
            val artwork = LibraryArtwork(activity)
            current.panel.place(artwork)
            job = activity.lifecycleScope.launch {
                try {
                    val cover = item.storedThumbnail(activity.dp(328), input, channel)
                    if (current === player) artwork.setImageBitmap(cover.image)
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    // Missing artwork never prevents playback or restoration.
                }
            }
        }
        status.setBackgroundColor(Color.BLACK)
        status.bringToFront()
        canvas.place(toggle, 66, 66)
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onStartTrackingTouch(bar: SeekBar) { scrubbing = true }
            override fun onStopTrackingTouch(bar: SeekBar) {
                scrubbing = false
                current.seek(bar.progress)
            }
            override fun onProgressChanged(bar: SeekBar, value: Int, user: Boolean) {
                if (user) {
                    position(value, current.duration)
                    if (!scrubbing) current.seek(value)
                }
            }
        })
        current.open(channel)
    }

    private fun position(now: Int, total: Int) {
        elapsed.text = durationText(now / 1000).ifBlank { "0:00" }
        duration.text = durationText(total / 1000).ifBlank { "0:00" }
    }

    private fun update() {
        val current = player ?: return
        status.isVisible = !current.ready
        if (current.failed) status.setText(R.string.lib_open_failed)
        toggle.isVisible = current.ready
        toggle.setImageResource(if (current.playing) R.drawable.ic_pause else R.drawable.ic_play)
        toggle.contentDescription = activity.uiText(if (current.playing) "Pausar" else "Reproducir")
        seek.isEnabled = current.ready && current.duration > 0
        if (!scrubbing) {
            seek.max = current.duration.coerceAtLeast(1)
            seek.progress = current.position
            position(current.position, current.duration)
        }
    }

    fun dispose() {
        job?.cancel()
        player?.dispose()
        player = null
        image.setImageDrawable(null)
    }
}
