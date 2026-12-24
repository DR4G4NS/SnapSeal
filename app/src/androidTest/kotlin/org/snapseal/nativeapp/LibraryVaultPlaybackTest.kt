package org.snapseal.nativeapp

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Bundle
import android.os.SystemClock
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.EditText
import android.widget.ListView
import android.widget.SeekBar
import android.widget.TextView
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyStore
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Real encrypted streams, silent synthetic media. No system library grants,
 * external storage, network, notification sessions or real vault credentials.
 */
@RunWith(AndroidJUnit4::class)
class LibraryVaultPlaybackTest {
    @get:Rule val activity = ActivityScenarioRule(MainActivity::class.java)
    private val secure = WindowManager.LayoutParams.FLAG_SECURE

    private fun silence(): ByteArray {
        val bytes = 16_000 * 22
        return ByteBuffer.allocate(44 + bytes).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()).putInt(36 + bytes).put("WAVEfmt ".toByteArray())
            putInt(16).putShort(1).putShort(1).putInt(8_000).putInt(16_000)
            putShort(2).putShort(16).put("data".toByteArray()).putInt(bytes)
        }.array()
    }

    /** A portrait AVC clip encoded by the device. No dependency on downloaded
     * fixtures or FFmpeg, and no change to the device's orientation setting. */
    private fun silentVideo(root: File): ByteArray {
        val width = 240
        val height = 320
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_FRAME_RATE, 10)
            setInteger(MediaFormat.KEY_BIT_RATE, 160_000)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        val frame = ByteArray(width * height * 3 / 2) { 128.toByte() }
        val path = File(root, "portrait.mp4")
        val mux = MediaMuxer(path.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        val info = MediaCodec.BufferInfo()
        var track = -1
        var sent = 0
        var ended = false
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            val deadline = SystemClock.elapsedRealtime() + 16_000
            while (!ended && SystemClock.elapsedRealtime() < deadline) {
                if (sent <= 150) {
                    val input = codec.dequeueInputBuffer(5_000)
                    if (input >= 0) {
                        val time = sent * 100_000L
                        if (sent == 150) codec.queueInputBuffer(input, 0, 0, time, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        else {
                            frame.fill((64 + sent / 3).toByte(), 0, width * height)
                            checkNotNull(codec.getInputBuffer(input)).put(frame)
                            codec.queueInputBuffer(input, 0, frame.size, time, 0)
                        }
                        sent++
                    }
                }
                val output = codec.dequeueOutputBuffer(info, 6_000)
                if (output == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    track = mux.addTrack(codec.outputFormat)
                    mux.start()
                } else if (output >= 0) {
                    if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                        mux.writeSampleData(track, checkNotNull(codec.getOutputBuffer(output)), info)
                    }
                    ended = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    codec.releaseOutputBuffer(output, false)
                }
            }
            assertTrue("AVC encoder did not finish", ended && track >= 0)
            mux.stop()
        } finally {
            codec.release()
            mux.release()
        }
        return path.readBytes()
    }

    private fun View.match(test: (View) -> Boolean): View? {
        if (visibility != View.VISIBLE ||
            importantForAccessibility == View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS) return null
        if (test(this)) return this
        if (this is ViewGroup) for (i in childCount - 1 downTo 0)
            getChildAt(i).match(test)?.let { return it }
        return null
    }

    private fun MainActivity.button(key: String): View? {
        val label = uiText(key)
        return window.decorView.match { it.contentDescription == label }
    }

    private fun MainActivity.caption(text: String) =
        window.decorView.match { it is TextView && it.text.toString() == text }

    private fun MainActivity.click(text: String) {
        var row = checkNotNull(caption(text))
        while (!row.isClickable) row = row.parent as View
        assertTrue(row.performClick())
    }

    private fun MainActivity.press(label: String) {
        val item = checkNotNull(button(label)) { "Missing control: $label" }
        assertTrue(item.isEnabled && item.performClick())
    }

    private fun waitFor(description: String, predicate: MainActivity.() -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 12_000
        var ready = false
        while (!ready && SystemClock.elapsedRealtime() < deadline) {
            activity.scenario.onActivity { screen -> ready = screen.predicate() }
            if (!ready) SystemClock.sleep(70)
        }
        assertTrue(description, ready)
    }

    private fun awaitPlayback(title: String) {
        waitFor("Private player did not start for $title") {
            val seek = button("Posición de reproducción") as? SeekBar
            caption(title) != null && button("Pausar") != null && seek != null && seek.isEnabled &&
                seek.max > 10_000 && seek.progress > 0
        }
        activity.scenario.onActivity {
            assertEquals(secure, it.window.attributes.flags and secure)
            assertTrue(it.button("Compartir") == null && it.button("Ventana flotante") == null)
            assertTrue(PlaybackService.instance?.current == null)
        }
    }

    private fun query(value: String, target: String) {
        activity.scenario.onActivity {
            val search = it.window.decorView.match { view -> view is EditText } as EditText
            search.setText(value)
        }
        waitFor("Failed to display private matches") { caption(target) != null }
    }

    @Test fun encryptedPlaybackIsScopedAndStopsOnExit() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val token = UUID.randomUUID().toString()
        val root = File(context.cacheDir, "vault-player-test-$token")
        val alias = "${context.packageName}.vault.player.test.$token"
        val prefs = "vault-player-test-tries-$token"
        val code = "384091"
        var busy = false
        var originalFlags = 0
        var originalOrientation = 0
        activity.scenario.onActivity {
            busy = PlaybackService.instance?.current != null
            originalFlags = it.window.attributes.flags and secure
            originalOrientation = it.requestedOrientation
        }
        assumeTrue("Keep existing playback untouched", !busy)
        check(root.canonicalFile.parentFile == context.cacheDir.canonicalFile && root.mkdir())
        try {
            val storage = VaultStorage(File(root, "locked"), alias)
            val session = storage.create(code.toCharArray())
            val audio = silence()
            val video = silentVideo(root)
            val movie = "Serie Cine"
            val excluded = "Otra pista"
            runBlocking {
                for (title in listOf(movie, "Serie A", "Serie B", excluded)) {
                    val bytes = if (title == movie) video else audio
                    val extension = if (title == movie) "mp4" else "wav"
                    val task = Transfer(UUID.randomUUID().toString(), title, "",
                        Format(extension.uppercase(), "fixture", title != movie),
                        size = bytes.size.toLong(), extension = extension)
                    storage.save(task, session) { bytes.inputStream() }
                }
            }
            val order = storage.list(session).entries.map { it.task }
                .filter { it.format.audio && it.title.startsWith("Serie") }.map { it.title }
            assertEquals(2, order.size)
            val settings = context.getSharedPreferences(prefs, Context.MODE_PRIVATE)
            activity.scenario.onActivity { screen ->
                VaultScreen(screen.files, storage, settings).show()
                for (digit in code) screen.click(digit.toString())
            }
            waitFor("Test vault did not unlock") { button("Buscar archivos") != null }
            activity.scenario.onActivity { it.press("Buscar archivos") }
            query("Série", order.first())
            activity.scenario.onActivity { host ->
                val list = host.window.decorView.match { it is ListView } as ListView
                val adapter = list.adapter
                val values = (0 until adapter.count).map { adapter.getItem(it) }
                assertEquals(listOf("Música", "Vídeo"), values.filterIsInstance<LibraryHeading>().map { it.name })
                assertEquals(order + movie, values.filterIsInstance<VaultEntry>().map { it.task.title })
                for (row in values.indices) if (values[row] is LibraryHeading) assertFalse(adapter.isEnabled(row))
                host.click(order.first())
            }
            awaitPlayback(order.first())
            activity.scenario.onActivity { screen ->
                screen.press("Pausar")
                val seek = screen.button("Posición de reproducción") as SeekBar
                val target = Bundle().apply {
                    putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, 5_000f)
                }
                assertTrue(seek.performAccessibilityAction(
                    AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id, target))
            }
            waitFor("Seek while paused did not land at five seconds") {
                val seek = button("Posición de reproducción") as? SeekBar
                button("Reproducir") != null && seek != null && seek.progress in 4_800..5_200
            }
            activity.scenario.onActivity {
                it.press("Reproducir")
                it.press("Siguiente")
            }
            awaitPlayback(order.last())
            activity.scenario.onActivity {
                assertFalse(checkNotNull(it.button("Siguiente")).isEnabled)
                it.press("Anterior")
            }
            awaitPlayback(order.first())
            activity.scenario.onActivity { it.press("Cola privada") }
            waitFor("Private queue did not show both matching songs") {
                val list = window.decorView.match { it is ListView } as? ListView
                list?.count == 2 && caption(order.last()) != null
            }
            activity.scenario.onActivity { screen ->
                assertTrue(screen.caption(movie) == null && screen.caption(excluded) == null)
                screen.click(order.last())
            }
            awaitPlayback(order.last())
            activity.scenario.onActivity {
                it.press("Cola privada")
                it.click(it.uiText("Reproducir todo"))
            }
            awaitPlayback(order.first())
            activity.scenario.onActivity { screen ->
                screen.press("Minimizar")
                assertTrue(screen.button("Cola privada") == null)
                assertEquals(secure, screen.window.attributes.flags and secure)
                screen.press("Pausar")
                screen.press("Reproducir")
                screen.press("Siguiente")
            }
            waitFor("The secure audio bar did not advance") {
                button("Volver al reproductor") != null && button("Pausar") != null &&
                    button("Siguiente")?.isEnabled == false
            }
            activity.scenario.onActivity { it.press("Volver al reproductor") }
            awaitPlayback(order.last())
            activity.scenario.onActivity { screen ->
                screen.back()
                assertNotNull(screen.button("Volver al reproductor"))
                screen.press("Cerrar reproductor")
                assertTrue(screen.button("Volver al reproductor") == null)
                assertTrue(PlaybackService.instance?.current == null)
            }
            query(movie, movie)
            activity.scenario.onActivity { it.click(movie) }
            awaitPlayback(movie)
            activity.scenario.onActivity { screen ->
                val surface = screen.window.decorView.match { it is SurfaceView } as SurfaceView
                assertTrue(surface.holder.surface.isValid)
                assertFalse(checkNotNull(screen.button("Siguiente")).isEnabled)
                screen.press("Pausar")
                screen.press("Velocidad")
                assertEquals(secure, screen.window.attributes.flags and secure)
                assertTrue(screen.button("Cola privada") == null)
                val rate = VaultRate.ONE_AND_QUARTER.label(screen.uiLanguage)
                screen.click(rate)
                assertEquals(rate, (screen.button("Velocidad") as TextView).text.toString())
                assertNotNull(screen.button("Reproducir"))
                val input = checkNotNull(screen.button("Reproducir o pausar"))
                assertTrue(input.isFocusable)
                assertTrue(input.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null))
            }
            waitFor("Forward seek changed the paused state") {
                val seek = button("Posición de reproducción") as? SeekBar
                button("Reproducir") != null && seek != null && seek.progress >= 9_500
            }
            activity.scenario.onActivity { screen ->
                val input = checkNotNull(screen.button("Reproducir o pausar"))
                assertTrue(input.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD, null))
                screen.press("Reproducir")
            }
            awaitPlayback(movie)
            activity.scenario.onActivity { screen ->
                screen.press("Tamaño del vídeo")
                screen.press("Pantalla completa")
                assertNotNull(screen.button("Salir de pantalla completa"))
                assertTrue(screen.button("Cola privada") == null)
                screen.press("Velocidad")
                screen.click(screen.uiText("Normal"))
                assertEquals("1×", (screen.button("Velocidad") as TextView).text.toString())
                screen.back()
                screen.press("Cola privada")
                screen.click(screen.uiText("Escuchar"))
                assertTrue(screen.window.decorView.match { it is SurfaceView } == null)
                screen.press("Volver al vídeo")
                screen.press("Reproducir como audio")
                screen.press("Volver al vídeo")
                screen.press("Pantalla completa")
                screen.press("Velocidad")
                assertNotNull(screen.caption(screen.uiText("Velocidad de reproducción")))
            }
            activity.scenario.moveToState(Lifecycle.State.CREATED)
            activity.scenario.moveToState(Lifecycle.State.RESUMED)
            activity.scenario.onActivity { screen ->
                assertTrue(screen.caption(movie) == null)
                assertTrue(screen.caption(screen.uiText("Velocidad de reproducción")) == null)
                assertTrue(screen.button("Cola privada") == null)
                assertEquals(originalFlags, screen.window.attributes.flags and secure)
                assertEquals(originalOrientation, screen.requestedOrientation)
                assertTrue(PlaybackService.instance?.current == null)
            }
            assertEquals(4, storage.list(session).entries.size)
            assertTrue(settings.all.isEmpty())
        } finally {
            root.deleteRecursively()
            context.deleteSharedPreferences(prefs)
            KeyStore.getInstance("AndroidKeyStore").apply {
                load(null)
                if (containsAlias(alias)) deleteEntry(alias)
            }
        }
    }
}
