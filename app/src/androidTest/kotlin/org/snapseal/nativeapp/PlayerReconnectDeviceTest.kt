package org.snapseal.nativeapp

import android.net.ConnectivityManager
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy.LoadErrorInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@androidx.annotation.OptIn(UnstableApi::class)
class PlayerReconnectDeviceTest {
    private val inst = InstrumentationRegistry.getInstrumentation()

    @Test fun observesTheDefaultRouteWithoutChangingIt(): Unit = runBlocking {
        val manager = inst.targetContext.getSystemService(ConnectivityManager::class.java)
        withTimeout(5_000) {
            repeat(3) { manager.defaultRouteSignals().first() }
        }
    }

    /** Only local synthetic tracks are loaded. The artificial network loss
     * happens inside a DataSource and never touches a socket or system setting. */
    @Test fun media3RetainsTheSeekPositionWhileWaitingForANetwork(): Unit = runBlocking {
        val bytes = listOf("init-0", "frag-0-1", "frag-0-2", "frag-0-3").fold(byteArrayOf()) { data, name ->
            data + inst.context.assets.open("segments/$name.m4s").use { it.readBytes() }
        }
        // These fragments align to the previous 10 fps frame, with ms rounding.
        checkRecovery(bytes, "mp4", expectedMs = 1_100L, frameMs = 101L)
    }

    @Test fun seekableAudioResumesAtTheRequestedSample(): Unit = runBlocking {
        checkRecovery(playerSilentWave(), "wav", expectedMs = 4_250L, frameMs = 2L)
    }

    private suspend fun checkRecovery(bytes: ByteArray, ext: String, expectedMs: Long, frameMs: Long) {
        val opens = AtomicInteger()
        val factory = DataSource.Factory {
            val memory = ByteArrayDataSource(bytes)
            object : DataSource by memory {
                override fun open(dataSpec: DataSpec): Long {
                    if (opens.incrementAndGet() == 1) throw DataSourceException(
                        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED
                    )
                    return memory.open(dataSpec)
                }
            }
        }
        val policy = object : DefaultLoadErrorHandlingPolicy(0) {
            override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorInfo) = C.TIME_UNSET
        }
        val source = ProgressiveMediaSource.Factory(factory).setLoadErrorHandlingPolicy(policy)
            .createMediaSource(MediaItem.fromUri("https://example.org/qa.$ext"))
        withContext(Dispatchers.Main.immediate) {
            val player = inst.targetContext.playerBuilder().build()
            val owner = PlayEntry(clip = Clip("https://example.org/qa", "Synthetic"))
            val signals = MutableSharedFlow<Unit>(replay = 1)
            var connection = NetworkReadiness.OFFLINE
            var resumes = 0
            val failure = CompletableDeferred<PlaybackException>()
            val ready = CompletableDeferred<Long>()
            val recovery = NetworkRecovery(this, { connection }, { signals }, {})
            try {
                player.volume = 0f
                player.addListener(object : Player.Listener {
                    override fun onPlayerError(error: PlaybackException) {
                        if (!failure.complete(error)) ready.completeExceptionally(error)
                    }
                    override fun onPlaybackStateChanged(playbackState: Int) {
                        if (playbackState == Player.STATE_READY) {
                            ready.complete(player.currentPosition)
                            player.pause()
                        }
                    }
                })
                player.setMediaSource(source, expectedMs)
                player.playWhenReady = true
                player.prepare()
                val error = withTimeout(8_000) { failure.await() }
                assertTrue("Media3 code ${error.errorCode}",
                    owner.canResumeNetwork(error.errorCode, null, player.playWhenReady))
                val position = player.currentPosition
                assertEquals(expectedMs, position)
                assertTrue(recovery.schedule(
                    allowed = { player.playerError === error && player.playWhenReady },
                    resume = { resumes++; player.prepare() }
                ))
                assertTrue(recovery.waiting)
                connection = NetworkReadiness.UNSUITABLE
                signals.emit(Unit)
                yield()
                assertEquals(1, opens.get())
                connection = NetworkReadiness.READY
                signals.emit(Unit)
                val resumedAt = withTimeout(8_000) { ready.await() }
                assertTrue("resumed at $resumedAt", resumedAt in position - frameMs..position + 100L)
                assertEquals(1, resumes)
                assertFalse(recovery.waiting)
            } finally {
                recovery.cancel()
                player.release()
            }
        }
    }
}
