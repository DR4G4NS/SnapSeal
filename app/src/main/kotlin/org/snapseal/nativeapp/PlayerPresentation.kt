package org.snapseal.nativeapp

import androidx.lifecycle.ViewModel
import androidx.media3.session.MediaController
import com.google.common.util.concurrent.ListenableFuture
import java.lang.ref.WeakReference

/**
 * Retained only through the activity's configuration change. No links, files,
 * artwork, comments or stream parameters go in saved state. The playing item
 * belongs to the service and must still be the same object when we reconnect.
 */
internal class PlayerPresentation : ViewModel() {
    var page: PlayerPage? = null
    var anchor = MusicAnchor()
    var played: WeakReference<PlayEntry>? = null
    var feed: FeedSnapshot? = null

    // Keep the binding across a recreation even for a paused player or an
    // unresolved link, when Android need not retain a foreground service.
    private var binding: ListenableFuture<MediaController>? = null

    fun keep(controller: ListenableFuture<MediaController>) {
        binding?.let { MediaController.releaseFuture(it) }
        binding = controller
    }

    fun reconnect() = binding.also { binding = null }

    override fun onCleared() {
        reconnect()?.let { MediaController.releaseFuture(it) }
    }

    fun take(): PlayerPage? = page.also { page = null }
}

internal class PlayerPage(
    entry: PlayEntry,
    val music: Boolean,
    val lyrics: Boolean,
    val fullscreen: Boolean,
    val automatic: Boolean,
    val previousOrientation: Int,
    val video: VideoPage?
) {
    private val owner = WeakReference(entry)
    fun matches(current: PlayEntry?, audioOnly: Boolean): Boolean =
        current != null && current === owner.get() && music == audioOnly
}

/** Wait for the stream dimensions before requesting landscape. Compare
 * display pixels, since anamorphic sources can have non-square samples. */
internal fun landscapeVideo(width: Int, height: Int, pixelRatio: Float) =
    width > 0 && height > 0 && pixelRatio.isFinite() && pixelRatio > 0f &&
        width.toDouble() * pixelRatio > height

internal data class VideoPage(
    val resizeMode: Int, val locked: Boolean, val controls: Boolean, val details: DetailsPage?
)

internal data class DetailsPage(val tab: String, val shown: Int, val offset: Int)
