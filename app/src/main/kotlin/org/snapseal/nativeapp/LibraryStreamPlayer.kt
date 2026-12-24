package org.snapseal.nativeapp

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.view.Gravity
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.core.content.ContextCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import java.nio.channels.SeekableByteChannel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A single local stream. Avoid MediaSession, public artwork, logs and playback
 * memory. Each replacement cancels pending channel creation as well as playback.
 */
internal class LibraryStreamPlayer(
    private val activity: MainActivity,
    private val video: Boolean,
    private val secure: Boolean,
    private val changed: () -> Unit,
    private val completed: () -> Unit = {},
    private val rateRejected: () -> Unit = {}
) : DefaultLifecycleObserver {
    val panel = FrameLayout(activity)
    private val display = if (video) SurfaceView(activity).apply { setSecure(secure) } else null
    private var stream: StreamSource? = null
    private var player: MediaPlayer? = null
    private var opening: Job? = null
    private var disposed = false
    private var autoplay = false
    private var listening = false
    private var ownsFocus = false
    private val audio = activity.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(if (video) AudioAttributes.CONTENT_TYPE_MOVIE else AudioAttributes.CONTENT_TYPE_MUSIC)
        .build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(attributes)
        .setOnAudioFocusChangeListener { if (it < 0) pause() }.build()
    private val noisy = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) pause()
        }
    }
    var playing = false
        private set
    var ready = false
        private set
    var failed = false
        private set
    var duration = 0
        private set
    var position = 0
        private set
    var videoWidth = 0
        private set
    var videoHeight = 0
        private set
    var gain = 1f
        set(value) {
            field = value.coerceIn(0f, 1f)
            if (ready) runCatching { player?.setVolume(field, field) }
        }
    private val rates = VaultRateSession { speed ->
        val media = player
        media != null && ready && playing && runCatching {
            media.playbackParams = PlaybackParams().allowDefaults().setPitch(1f).setSpeed(speed)
        }.isSuccess
    }
    val rate get() = rates.chosen

    fun chooseRate(value: VaultRate) {
        if (disposed || !ready) return
        if (!rates.choose(value, playing)) rateRejected()
        changed()
    }

    fun holdDoubleRate() = ready && rates.hold(playing)

    fun releaseRate() {
        if (!rates.release(playing)) {
            rateRejected()
            changed()
        }
    }

    var aspect = VaultAspect.FIT
        set(value) {
            field = value
            resize()
        }

    // The detail panel detaches while the private mini player is visible.
    private val clock = activity.window.decorView
    private val progress = object : Runnable {
        override fun run() {
            val active = player ?: return
            if (!ready || !playing || disposed) return
            position = runCatching { active.currentPosition }.getOrElse { fail(); return }
                .coerceIn(0, duration)
            changed()
            if (playing && active === player) clock.postDelayed(this, 300)
        }
    }

    init {
        if (secure) check(activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
        display?.let { screen ->
            screen.holder.addCallback(object : SurfaceHolder.Callback {
                override fun surfaceCreated(holder: SurfaceHolder) {
                    runCatching { player?.setDisplay(holder) }
                }
                override fun surfaceDestroyed(holder: SurfaceHolder) {
                    runCatching { player?.setDisplay(null) }
                }
                override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit
            })
            panel.place(screen)
            panel.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> resize() }
        }
        activity.lifecycle.addObserver(this)
    }

    private fun resize() {
        val output = display ?: return
        val (w, h) = aspect.size(panel.width, panel.height, videoWidth, videoHeight) ?: return
        if (output.layoutParams.width != w || output.layoutParams.height != h)
            output.layoutParams = FrameLayout.LayoutParams(w, h, Gravity.CENTER)
    }

    fun open(channel: () -> SeekableByteChannel) {
        if (disposed) return
        release()
        rates.newDecoder()
        autoplay = true
        failed = false
        duration = 0
        position = 0
        videoWidth = 0
        videoHeight = 0
        changed()
        opening = activity.lifecycleScope.launch {
            var pending: StreamSource? = null
            try {
                val source = withContext(Dispatchers.IO) { StreamSource(channel()).also { pending = it } }
                stream = source
                pending = null
                val media = MediaPlayer()
                player = media
                media.setAudioAttributes(attributes)
                media.setDataSource(source)
                display?.holder?.takeIf { it.surface.isValid }?.let(media::setDisplay)
                media.setOnVideoSizeChangedListener { current, w, h ->
                    if (player === current && w > 0 && h > 0) {
                        videoWidth = w
                        videoHeight = h
                        resize()
                    }
                }
                media.setOnPreparedListener {
                    if (player !== it) return@setOnPreparedListener
                    ready = true
                    duration = it.duration.coerceAtLeast(0)
                    if (video && it.videoWidth > 0 && it.videoHeight > 0) {
                        videoWidth = it.videoWidth
                        videoHeight = it.videoHeight
                        resize()
                    }
                    if (autoplay) play()
                    changed()
                }
                media.setOnSeekCompleteListener {
                    if (player !== it || !ready) return@setOnSeekCompleteListener
                    position = runCatching { it.currentPosition }.getOrDefault(position).coerceIn(0, duration)
                    changed()
                }
                media.setOnCompletionListener {
                    if (player !== it || !ready) return@setOnCompletionListener
                    val advance = playing && activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
                    stopListening()
                    position = duration
                    changed()
                    if (advance) completed()
                }
                media.setOnErrorListener { current, _, _ ->
                    if (player === current) fail()
                    true
                }
                media.prepareAsync()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                fail()
            } finally {
                runCatching { pending?.close() }
            }
        }
    }

    fun seek(millis: Int) {
        val media = player ?: return
        if (!ready || duration <= 0) return
        position = millis.coerceIn(0, duration)
        // Seeking to duration exactly may produce an immediate completion on
        // certain platform decoders.
        runCatching { media.seekTo(position.toLong(), MediaPlayer.SEEK_CLOSEST) }
            .onFailure { fail(); return }
        changed()
    }

    fun toggle() { if (playing) pause() else play() }

    private fun play() {
        val media = player ?: return
        if (!ready || playing || !activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        try {
            if (audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return
            ownsFocus = true
            ContextCompat.registerReceiver(activity, noisy, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
                ContextCompat.RECEIVER_NOT_EXPORTED)
            listening = true
            if (duration > 0 && position >= duration) {
                position = 0
                media.seekTo(0)
            }
            media.setVolume(gain, gain)
            media.start()
            panel.keepScreenOn = true
            playing = true
            if (!rates.onPlay()) rateRejected()
            clock.post(progress)
        } catch (_: Exception) {
            fail()
            return
        }
        changed()
    }

    fun pause() {
        autoplay = false
        if (!playing) return
        runCatching { player?.pause() }.onFailure { fail(); return }
        stopListening()
        changed()
    }

    private fun stopListening() {
        playing = false
        rates.release(playing = false)
        panel.keepScreenOn = false
        clock.removeCallbacks(progress)
        if (ownsFocus) runCatching { audio.abandonAudioFocusRequest(focus) }
        if (listening) runCatching { activity.unregisterReceiver(noisy) }
        ownsFocus = false
        listening = false
    }

    private fun fail() {
        release()
        failed = true
        changed()
    }

    private fun release() {
        opening?.cancel()
        opening = null
        stopListening()
        ready = false
        val old = player
        player = null
        runCatching { old?.release() }
        runCatching { stream?.close() }
        stream = null
    }

    override fun onPause(owner: LifecycleOwner) = pause()

    override fun onDestroy(owner: LifecycleOwner) = dispose()

    fun dispose() {
        if (disposed) return
        disposed = true
        activity.lifecycle.removeObserver(this)
        release()
    }
}
