package org.snapseal.nativeapp

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.SeekBar
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.DataOutputStream
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Entirely offline. A synthetic moving HLS window uses tiny silent MP3 frames
 * written to the app cache. No system audio settings, files or visits change. */
@RunWith(AndroidJUnit4::class)
class PlayerLiveTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext

    private fun View.childrenShown(): Sequence<View> = sequence {
        if (!isShown) return@sequence
        yield(this@childrenShown)
        if (this@childrenShown is ViewGroup) for (i in 0 until childCount)
            yieldAll(getChildAt(i).childrenShown())
    }

    private fun MainActivity.controls(): Sequence<View> =
        window.decorView.childrenShown().firstOrNull { isTop(it) }?.childrenShown() ?: emptySequence()

    private fun MainActivity.hasBadge() = controls().filterIsInstance<TextView>()
        .any { it.text.toString() == uiText("EN DIRECTO") }

    private fun ActivityScenario<MainActivity>.until(reason: String, check: MainActivity.() -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 12_000
        var state = ""
        while (SystemClock.elapsedRealtime() < deadline) {
            var done = false
            onActivity {
                done = it.check()
                val player = PlaybackService.instance?.player
                state = player?.playerError?.errorCodeName ?:
                    "estado ${player?.playbackState}, directo ${player?.isCurrentMediaItemLive}"
            }
            if (done) return
            SystemClock.sleep(90)
        }
        throw AssertionError("$reason ($state)")
    }

    private fun play(action: ActivityScenario<MainActivity>.() -> Unit) {
        var idle = false
        instrumentation.runOnMainSync { idle = PlaybackService.instance?.current == null }
        assumeTrue("Ya hay una reproducción en curso.", idle)
        val online = context.getSharedPreferences("community", Context.MODE_PRIVATE)
        val watched = online.getString("watched", null)
        val settings = context.prefs.all.toMap()
        val saved = context.musicRestore.all.toMap()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            try { scenario.action() } finally { scenario.onActivity { it.playback.stop() } }
        }
        assertTrue(watched == online.getString("watched", null))
        assertTrue(settings == context.prefs.all)
        assertTrue(saved == context.musicRestore.all)
    }

    @Test fun liveLinkFailureHasRetryButNoDownloadOrTimeline() = play {
        val clip = Clip("file:///snapseal-invalido", "Emisión de prueba", live = true)
        onActivity { it.playback.preview(clip) }
        until("No se mostró el estado del enlace fallido.") {
            PlaybackService.instance?.failure != null && hasBadge()
        }
        onActivity { activity ->
            assertFalse(activity.controls().any { it is SeekBar })
            assertFalse(activity.controls().filterIsInstance<TextView>().any {
                it.text.toString() == activity.uiText("Descargar")
            })
            val retry = activity.controls().filterIsInstance<TextView>()
                .first { it.text.toString() == activity.uiText("Reintentar") }
            assertTrue(retry.performClick())
        }
        until("Se perdió la marca de directo tras reintentar.") {
            PlaybackService.instance?.failure != null && hasBadge()
        }
        onActivity { activity ->
            activity.playback.openQueue()
            val label = activity.uiFormat("Descargar {0}", clip.title)
            assertFalse(activity.controls().any { it.contentDescription == label })
            activity.back()
        }
    }

    @Test fun hlsWindowStartsAtLiveEdgeAndResumesPausedWithoutASeekBar() {
        val manifest = File.createTempFile("live_", ".m3u8", context.cacheDir)
        val segments = mutableListOf<File>()
        try {
            val playlist = StringBuilder("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:2\n#EXT-X-MEDIA-SEQUENCE:210\n")
            repeat(8) { sequence ->
                val part = File.createTempFile("part_", ".mp3", context.cacheDir)
                segments += part
                silence(part, sequence)
                playlist.append("#EXTINF:2.016,\n${part.name}\n")
            }
            // No ENDLIST. The reference clock should begin near the latest
            // segment, not at the first position of the 16-second window.
            manifest.writeText(playlist.toString())
            val task = Transfer("hls", "Silencio", "", Format("HLS", "best", false), stage = Stage.DONE,
                uri = Uri.fromFile(manifest).toString())
            play {
                onActivity { it.playback.local(task) }
                until("No comenzó la ventana HLS de prueba.") {
                    val service = PlaybackService.instance ?: return@until false
                    service.player.isPlaying && service.player.isCurrentMediaItemLive &&
                        service.current?.live == true && hasBadge()
                }
                val service = checkNotNull(PlaybackService.instance)
                onActivity { activity ->
                    assertTrue("Se inició desde el comienzo de la ventana.", service.player.currentPosition > 2000)
                    assertFalse(activity.controls().any { it is SeekBar })
                    service.changeSource(audioOnly = true)
                }
                until("El cambio a audio perdió la emisión.") {
                    service.audioOnly && service.player.isPlaying && service.player.isCurrentMediaItemLive &&
                        controls().any { it is AudioCover } && hasBadge()
                }
                onActivity { activity ->
                    assertTrue(service.player.currentPosition > 2000)
                    assertFalse(activity.controls().any { it is SeekBar })
                    service.player.pause()
                }
                recreate()
                until("La actividad no recuperó la emisión pausada.") {
                    service === PlaybackService.instance && hasBadge() && !service.player.playWhenReady
                }
                onActivity { assertEquals(task, service.current?.local) }
            }
        } finally {
            manifest.delete()
            segments.forEach { it.delete() }
        }
    }

    private fun silence(file: File, index: Int) {
        // ID3v2.3 PRIV carries the 90 kHz transport timestamp for packed audio.
        val owner = "com.apple.streaming.transportStreamTimestamp"
        val length = owner.length + 1 + 8
        DataOutputStream(file.outputStream().buffered()).use { output ->
            output.writeBytes("ID3")
            output.write(byteArrayOf(3, 0, 0))
            output.writeInt(10 + length)
            output.writeBytes("PRIV")
            output.writeInt(length)
            output.writeShort(0)
            output.writeBytes(owner)
            output.writeByte(0)
            output.writeLong(index * 84L * 1152 * 90_000 / 48_000)
            // MPEG-1 Layer III, mono, 128 kb/s, 48 kHz, zero granules.
            val frame = ByteArray(384)
            frame[0] = 0xff.toByte()
            frame[1] = 0xfb.toByte()
            frame[2] = 0x94.toByte()
            frame[3] = 0xc0.toByte()
            repeat(84) { output.write(frame) }
        }
    }
}
