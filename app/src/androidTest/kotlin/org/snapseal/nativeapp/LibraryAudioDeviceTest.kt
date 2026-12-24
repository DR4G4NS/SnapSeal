package org.snapseal.nativeapp

import android.media.AudioManager
import android.net.Uri
import android.view.WindowManager
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Synthetic silence in private cache only. No MediaStore, playlist,
 * document tree, downloads registry or global volume writes.
 */
@RunWith(AndroidJUnit4::class)
class LibraryAudioDeviceTest {
    @get:Rule val activity = ActivityScenarioRule(MainActivity::class.java)
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun silentSource(folder: File): Pair<File, Transfer> {
        val input = File(folder, "silent.wav")
        val bytes = 48000 * 2 * 5
        val pcm = ByteBuffer.allocate(bytes + 44).order(ByteOrder.LITTLE_ENDIAN)
            .put("RIFF".toByteArray()).putInt(bytes + 36).put("WAVEfmt ".toByteArray()).putInt(16)
            .putShort(1).putShort(1).putInt(48000).putInt(96000).putShort(2).putShort(16)
            .put("data".toByteArray()).putInt(bytes).array()
        input.writeBytes(pcm)
        val item = Transfer(UUID.randomUUID().toString(), "Silent test", "", Format("WAV", "", true),
            Stage.DONE, uri = Uri.fromFile(input).toString(), size = input.length(), extension = "wav")
        return input to item
    }

    @Test fun isolatedCutChecksProgressAndThreeEncoders(): Unit = runBlocking(Dispatchers.IO) {
        assumeTrue(context.app.engine.canConvert)
        activity.scenario.onActivity { it.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
        context.inScratch { root ->
            val (source, media) = silentSource(root)
            val before = source.readBytes()
            for (codec in listOf("mp3", "m4a", "opus")) {
                context.inScratch { folder ->
                    val updates = mutableListOf<AudioUpdate>()
                    val result = context.convertTemporary(media, folder, codec, 128,
                        Cut(700, 2700)) { updates.add(it) }
                    assertEquals(codec, result.extension)
                    assertEquals(AudioStep.READING, updates.first().step)
                    assertTrue("No copied bytes", updates.any { it.step == AudioStep.READING && it.position > 0L })
                    val timeline = updates.filter { it.step == AudioStep.CONVERTING }.map { it.position }
                    assertTrue("No FFmpeg timestamps for $codec", timeline.any { it > 0L })
                    assertEquals(timeline.sorted(), timeline)
                    assertEquals(AudioStep.CHECKING, updates.last().step)
                    assertFalse(File(folder, "input").exists())
                    assertTrue(checkConvertedAudio(result, 2000L) in 1900L..2200L)
                    assertTrue(runCatching { checkConvertedAudio(result, 4900L) }.isFailure)
                    assertTrue(result.isFile)
                }
                assertArrayEquals(before, source.readBytes())
            }
        }
    }

    @Test fun cancelledAndShortSourcesCannotReachTheEncoder(): Unit = runBlocking(Dispatchers.IO) {
        assumeTrue(context.app.engine.canConvert)
        context.inScratch { root ->
            val (source, media) = silentSource(root)
            val before = source.readBytes()
            context.inScratch { folder ->
                val error = runCatching {
                    context.convertTemporary(media, folder, "mp3", 128, Cut(0, 0)) {
                        if (it.step == AudioStep.READING && it.position > 0L) throw CancellationException()
                    }
                }.exceptionOrNull()
                assertTrue(error is CancellationException)
                assertFalse(File(folder, "audio.mp3").exists())
            }
            context.inScratch { folder ->
                val stages = mutableListOf<AudioStep>()
                val error = runCatching {
                    context.convertTemporary(media.copy(size = media.size + 1), folder, "mp3", 128,
                        Cut(0, 0)) { stages.add(it.step) }
                }.exceptionOrNull()
                assertTrue(error is IllegalStateException)
                assertFalse(AudioStep.CONVERTING in stages)
                assertFalse(File(folder, "audio.mp3").exists())
            }
            assertFalse(context.localAudioSource(media.copy(privateDownload = true)))
            assertFalse(context.localAudioSource(media.copy(uri = "https://example.org/audio.mp3")))
            assertArrayEquals(before, source.readBytes())
        }
    }

    @Test fun previewStopsAtSelectionAndDisposesWithoutPublishing(): Unit = runBlocking(Dispatchers.IO) {
        val audio = requireNotNull(context.getSystemService(AudioManager::class.java))
        assumeTrue(!audio.isMusicActive)
        var busy = true
        activity.scenario.onActivity { busy = PlaybackService.instance?.current != null }
        assumeTrue(!busy)
        context.inScratch { root ->
            val (source, media) = silentSource(root)
            val before = source.readBytes()
            val completed = CompletableDeferred<Unit>()
            val last = AtomicLong()
            var preview: LibraryAudioPreview? = null
            try {
                activity.scenario.onActivity { host ->
                    preview = LibraryAudioPreview(host, media, { active, position ->
                        if (active) last.set(position) else completed.complete(Unit)
                    }, { completed.completeExceptionally(AssertionError("Preview playback failed")) })
                    preview?.toggle(Cut(850L, 2350L))
                    assertTrue(preview?.active == true)
                }
                withTimeout(10000L) { completed.await() }
                assertTrue("Clipped playback position ${last.get()}", last.get() in 700L..1700L)
                activity.scenario.onActivity { host ->
                    assertFalse(preview?.active == true)
                    preview?.dispose()
                    preview?.toggle(Cut(0L, 2000L))
                    assertFalse(preview?.active == true)
                    host.mediaTools(media)
                    assertNotNull(host.controlNamed(host.uiText("Vista previa")))
                    host.pop()
                    host.convertSelection(listOf(media, media.copy(uri = Uri.fromFile(File(root, "second.wav")).toString())))
                    assertNotNull(host.controlNamed(host.uiText("Convertir a audio")))
                    host.pop()
                }
                assertArrayEquals(before, source.readBytes())
            } finally {
                activity.scenario.onActivity { preview?.dispose() }
            }
        }
    }
}
