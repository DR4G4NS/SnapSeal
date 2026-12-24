package org.snapseal.nativeapp

import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.ContentDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.FileDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ClippingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource

/** The preview is local, clipped and audio-only. It has no media session,
 * history or download side effects. Closing the editor disposes its decoder.
 */
@OptIn(UnstableApi::class)
internal class LibraryAudioPreview(
    private val activity: MainActivity, private val source: Transfer,
    private val changed: (Boolean, Long) -> Unit, private val failed: () -> Unit
) : DefaultLifecycleObserver {
    private val clock = activity.window.decorView
    private var engine: ExoPlayer? = null
    private var disposed = false
    val active get() = engine != null
    private val tick = object : Runnable {
        override fun run() {
            val current = engine ?: return
            changed(true, current.currentPosition.coerceAtLeast(0L))
            if (engine === current) clock.postDelayed(this, 150)
        }
    }

    init { activity.lifecycle.addObserver(this) }

    fun toggle(cut: Cut) {
        if (active) return stop()
        if (disposed || !activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        try {
            require(cut.valid(0L) && activity.localAudioSource(source))
            val uri = source.uri.toUri()
            val factory = DataSource.Factory {
                if (uri.scheme == "content") ContentDataSource(activity) else FileDataSource()
            }
            val local = ProgressiveMediaSource.Factory(factory).createMediaSource(MediaItem.fromUri(uri))
            val clip = ClippingMediaSource.Builder(local).setStartPositionMs(cut.start).apply {
                if (cut.end != 0L) setEndPositionMs(cut.end)
            }.build()
            val player = activity.playerBuilder()
                .setAudioAttributes(AudioAttributes.DEFAULT, true)
                .setHandleAudioBecomingNoisy(true)
                .build()
            engine = player
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true)
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                .build()
            player.addListener(object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) {
                    if (engine !== player) return
                    stop()
                    failed()
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (engine !== player) return
                    if (playbackState == Player.STATE_ENDED) stop()
                    else if (playbackState == Player.STATE_READY &&
                        !player.currentTracks.isTypeSelected(C.TRACK_TYPE_AUDIO)) {
                        stop()
                        failed()
                    }
                }

                override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                    if (!playWhenReady && engine === player) stop()
                }
            })
            changed(true, 0)
            player.setMediaSource(clip)
            player.prepare()
            player.play()
            clock.post(tick)
        } catch (_: Exception) {
            stop()
            failed()
        }
    }

    fun stop() {
        val current = engine ?: return
        engine = null
        clock.removeCallbacks(tick)
        current.release()
        changed(false, 0L)
    }

    fun dispose() {
        if (disposed) return
        disposed = true
        activity.lifecycle.removeObserver(this)
        stop()
    }

    override fun onPause(owner: LifecycleOwner) = stop()
    override fun onDestroy(owner: LifecycleOwner) = dispose()
}
