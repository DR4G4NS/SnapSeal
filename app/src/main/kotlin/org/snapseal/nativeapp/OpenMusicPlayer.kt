package org.snapseal.nativeapp

import androidx.annotation.OptIn
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ClippingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@OptIn(UnstableApi::class)
internal fun openMusicSample(page: OpenMusicPage, bytes: ByteArray): ClippingMediaSource {
    val factory = DataSource.Factory { ByteArrayDataSource(bytes) }
    val ext = if (page.origin.service == OpenMusicService.SHAZAM) "m4a" else "mp3"
    val source = ProgressiveMediaSource.Factory(factory)
        .createMediaSource(MediaItem.fromUri("memory:///preview.$ext"))
    return ClippingMediaSource.Builder(source).setEndPositionMs(30_000).build()
}

/** An ephemeral foreground player. No media session, queue, cache, transfer or history. */
@OptIn(UnstableApi::class)
internal class OpenMusicPlayer(
    private val owner: MainActivity, private val page: OpenMusicPage,
    private val display: (String) -> Unit, private val failed: () -> Unit
) : DefaultLifecycleObserver {
    private var pending: Job? = null
    private var playing: ExoPlayer? = null
    private var disposed = false

    init { owner.lifecycle.addObserver(this) }

    fun toggle() {
        if (pending != null || playing != null) return stop()
        if (disposed || !owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        display("Cancelar avance")
        pending = owner.lifecycleScope.launch(start = CoroutineStart.LAZY) {
            try {
                val bytes = NativeOpenMusicPreview.bytes(page)
                if (!disposed && owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
                    play(bytes)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                stop()
                failed()
            } finally {
                if (pending === coroutineContext[Job]) pending = null
            }
        }
        pending?.start()
    }

    private fun play(bytes: ByteArray) {
        val sample = openMusicSample(page, bytes)
        val player = owner.playerBuilder()
            .setAudioAttributes(AudioAttributes.DEFAULT, true)
            .setHandleAudioBecomingNoisy(true)
            .build()
        playing = player
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playing !== player) return
                if (playbackState == Player.STATE_ENDED) stop()
                else if (playbackState == Player.STATE_READY) {
                    if (player.currentTracks.isTypeSelected(C.TRACK_TYPE_AUDIO)) display("Detener avance")
                    else {
                        stop()
                        failed()
                    }
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                if (playing !== player) return
                stop()
                failed()
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (playing === player && !playWhenReady) stop()
            }
        })
        player.setMediaSource(sample)
        player.prepare()
        player.play()
    }

    private fun stop() {
        pending?.cancel()
        pending = null
        val old = playing
        playing = null
        old?.release()
        if (!disposed) display("Escuchar avance")
    }

    fun dispose() {
        disposed = true
        owner.lifecycle.removeObserver(this)
        stop()
    }

    override fun onPause(owner: LifecycleOwner) = stop()
    override fun onDestroy(owner: LifecycleOwner) = dispose()
}
