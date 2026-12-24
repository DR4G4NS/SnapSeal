package org.snapseal.nativeapp

import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.core.view.isVisible
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.AudioAttributes
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import androidx.viewpager.widget.PagerAdapter
import androidx.viewpager.widget.ViewPager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class StatusActions(
    val appName: String,
    val targetPackage: String,
    val saved: (Transfer) -> Boolean,
    val save: (Transfer, () -> Unit) -> Unit
)

/**
 * A status URI may disappear at any time. Keep the decoder local to this screen,
 * outside the playback service, recent plays, notification and public queue.
 */
@OptIn(UnstableApi::class)
internal fun MainActivity.openLibraryGallery(
    item: Transfer, items: List<Transfer>, status: StatusActions? = null
) {
    val pages = items.ifEmpty { listOf(item) }.filter {
        !it.privateDownload && it.uri.startsWith("content://") && (it.image || status != null)
    }
    val start = pages.indexOfFirst { it.uri == item.uri }
    if (start < 0) return message("No se pudo abrir el archivo.")
    val pager = ViewPager(this)
    val position = label("", 14, Color.WHITE).apply { gravity = Gravity.CENTER }
    val title = label("", 17, Color.WHITE, true)
    val controls = row()
    val toolbar = row()
    val arrows = row()
    val host = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
    fun showControls(visible: Boolean) {
        toolbar.isVisible = visible
        controls.isVisible = visible && status != null
        arrows.isVisible = visible && status == null && pages.size > 1
    }
    var current = start
    val lock = buttonIcon(R.drawable.lib_lock, "Bloquear", Color.WHITE) {
        val file = pages[current]
        pop()
        VaultScreen(files).show(listOf(file))
    }
    val trash = buttonIcon(R.drawable.ic_trash, "Eliminar", Color.WHITE) {
        val file = pages[current]
        pop()
        files.confirmTrash(listOf(file))
    }
    var player: ExoPlayer? = null
    var video: PlayerView? = null
    var active: FrameLayout? = null
    var decode: Job? = null
    var animated: AnimatedImageDrawable? = null

    fun pause() {
        player?.pause()
        animated?.stop()
    }

    fun detach() {
        decode?.cancel()
        decode = null
        animated?.stop()
        animated = null
        video?.player = null
        video = null
        player?.release()
        player = null
        active?.removeAllViews()
        active = null
    }

    fun refresh() {
        val value = pages[current]
        val count = getString(R.string.lib_photo_position, current + 1, pages.size)
        title.text = if (status == null) value.title else count
        position.text = count
        if (status == null) {
            val owned = files.storage.owned(value)
            val linked = files.storage.linked(value)
            lock.isVisible = owned || linked
            trash.isVisible = owned || linked
            trash.contentDescription = uiText(if (owned) "Mover a la Papelera" else "Desvincular")
            return
        }
        controls.removeAllViews()
        fun shortcut(iconId: Int, name: String, hint: String, run: () -> Unit) {
            controls.put(row().apply {
                gravity = Gravity.CENTER
                background = shape(0xff343434.toInt(), 22)
                contentDescription = hint
                put(icon(iconId, Color.WHITE), 22, 22, left = 4)
                put(uiLabel(name, 14, Color.WHITE, true), wrap, full, left = 5, right = 4)
                action(run)
            }, 0, 44, 1f, left = 6, right = 6)
        }
        shortcut(R.drawable.site_whats, "Reenviar", uiFormat("Reenviar a {0}", status.appName)) {
            pause()
            shareLocal(listOf(value), status.targetPackage)
        }
        val saved = status.saved(value)
        shortcut(if (saved) R.drawable.ic_check else R.drawable.ic_download,
            if (saved) "Descargado" else "Descargar",
            uiText(if (saved) "Estado guardado" else "Guardar estado")) {
            if (saved) message("Guardado en Mis archivos")
            else {
                pause()
                status.save(value) { if (host.isAttachedToWindow) refresh() }
            }
        }
    }

    fun showPhoto(page: FrameLayout, value: Transfer) {
        val image = LibraryZoom(this).apply {
            contentDescription = value.title
            setOnClickListener { showControls(!toolbar.isVisible) }
        }
        val loading = spinner()
        page.place(image)
        page.place(loading, 32, 32)
        decode = lifecycleScope.launch {
            try {
                val drawable = withContext(Dispatchers.IO) {
                    val source = ImageDecoder.createSource(contentResolver, value.uri.toUri())
                    ImageDecoder.decodeDrawable(source) { decoder, info, _ ->
                        val longest = maxOf(info.size.width, info.size.height)
                        if (longest > 2560) decoder.setTargetSampleSize((longest + 2559) / 2560)
                    }
                }
                image.setImageDrawable(drawable)
                image.fitImage()
                animated = drawable as? AnimatedImageDrawable
                if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) animated?.start()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                message("No se pudo abrir la imagen.")
            } finally {
                loading.isVisible = false
            }
        }
    }

    fun showVideo(page: FrameLayout, value: Transfer) {
        val view = layoutInflater.inflate(R.layout.lib_status_video, page, false) as PlayerView
        video = view
        page.place(view)
        view.setShowPreviousButton(false)
        view.setShowNextButton(false)
        view.setShowFastForwardButton(false)
        view.setShowRewindButton(false)
        val engine = playerBuilder()
            .setAudioAttributes(AudioAttributes.DEFAULT, true)
            .setHandleAudioBecomingNoisy(true)
            .build()
        player = engine
        view.player = engine
        engine.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                if (player === engine) message("No se pudo reproducir el estado.")
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                view.keepScreenOn = isPlaying
            }
        })
        engine.setMediaItem(MediaItem.fromUri(value.uri.toUri()))
        engine.repeatMode = Player.REPEAT_MODE_ONE
        engine.prepare()
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) engine.play()
    }

    // A pager keeps neighbours alive. Only its primary page owns a full-size
    // image or a player. Side pages have a cancellable, bounded thumbnail.
    val adapter = object : PagerAdapter() {
        private val loads = mutableMapOf<FrameLayout, Job>()
        override fun getCount() = pages.size
        override fun isViewFromObject(view: View, other: Any) = view === other
        private fun thumbnail(page: FrameLayout, index: Int) {
            val image = ImageView(this@openLibraryGallery).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
            page.place(image)
            loads[page] = loadArt(pages[index], image)
        }
        override fun instantiateItem(container: ViewGroup, position: Int): Any {
            val page = FrameLayout(this@openLibraryGallery)
            thumbnail(page, position)
            container.addView(page)
            return page
        }
        override fun setPrimaryItem(container: ViewGroup, position: Int, item: Any) {
            val page = item as FrameLayout
            if (page === active) return
            val old = active
            detach()
            if (old?.parent === container) thumbnail(old, current)
            loads.remove(page)?.cancel()
            page.removeAllViews()
            active = page
            current = position
            showControls(true)
            refresh()
            val value = pages[position]
            if (value.image) showPhoto(page, value) else showVideo(page, value)
        }
        override fun destroyItem(container: ViewGroup, position: Int, item: Any) {
            val page = item as FrameLayout
            if (page === active) detach()
            loads.remove(page)?.cancel()
            container.removeView(page)
        }
    }

    val lifecycleListener = object : DefaultLifecycleObserver {
        override fun onPause(owner: LifecycleOwner) = pause()
        override fun onResume(owner: LifecycleOwner) { animated?.start() }
    }
    pager.adapter = adapter
    pager.setCurrentItem(start, false)
    host.place(column().apply {
        put(toolbar.apply {
            put(buttonIcon(R.drawable.ic_back, "Atrás", Color.WHITE) { pop() }, 48, 48)
            put(title, 0, full, 1f)
            if (status == null) put(lock, 44, 48)
            put(buttonIcon(R.drawable.ic_share, "Compartir", Color.WHITE) {
                pause()
                shareLocal(listOf(pages[current]))
            }, 48, 48)
            if (status == null) put(trash, 44, 48)
        }, full, 54)
        put(pager, full, 0, 1f)
        if (status != null) put(controls, full, 62, left = 10, right = 10, bottom = 8)
        else if (pages.size > 1) put(arrows.apply {
            gravity = Gravity.CENTER
            put(buttonIcon(R.drawable.ic_back, "Imagen anterior", Color.WHITE) {
                pager.currentItem = (current + pages.size - 1) % pages.size
            }, 48, 48)
            put(position, 110, 48)
            put(buttonIcon(R.drawable.ic_forward, "Imagen siguiente", Color.WHITE) {
                pager.currentItem = (current + 1) % pages.size
            }, 48, 48)
        }, full, 58)
    })
    lifecycle.addObserver(lifecycleListener)
    push(host, {
        lifecycle.removeObserver(lifecycleListener)
        pager.adapter = null
        detach()
    })
}
