package org.snapseal.nativeapp

import android.os.SystemClock
import android.view.WindowManager
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Repeatable local conversions. No playback or externally visible media. */
@RunWith(AndroidJUnit4::class)
class MediaToolsDeviceTest {
    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun signal(): ByteArray {
        val frames = 48_000 * 6
        val bytes = frames * 4
        val pcm = ByteBuffer.allocate(bytes + 44).order(ByteOrder.LITTLE_ENDIAN)
            .put("RIFF".toByteArray()).putInt(bytes + 36).put("WAVEfmt ".toByteArray()).putInt(16)
            .putShort(1).putShort(2).putInt(48_000).putInt(192_000).putShort(4).putShort(16)
            .put("data".toByteArray()).putInt(bytes)
        repeat(frames) { i ->
            val t = 2 * PI * i / 48_000
            pcm.putShort((9_500 * sin(440 * t) + 5_500 * sin(661 * t)).toInt().toShort())
            pcm.putShort((8_000 * sin(220 * t) + 6_500 * sin(440 * t)).toInt().toShort())
        }
        return pcm.array()
    }

    @Test fun conversionTimes() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("codecTiming") == "true")
        assumeTrue(ctx.app.engine.canConvert)
        val report = File(ctx.cacheDir, "codec-times.tsv")
        report.writeText("tools\tround\tcodec\telapsedMs\tbytes\tdurationMs\n")
        val paths = listOf("mp3", "m4a", "opus")
        val tools = if (BuildConfig.LOCAL_CODECS) "local" else "aar"
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { it.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
            runBlocking(Dispatchers.IO) {
                val wave = signal()
                ctx.inScratch { folder ->
                    val source = File(folder, "original.wav").apply { writeBytes(wave) }
                    for (round in 0..7) for (index in paths.indices) {
                        val codec = paths[(index + round) % paths.size]
                        val start = SystemClock.elapsedRealtimeNanos()
                        val output = ctx.app.engine.convert(source, folder, codec, 128, 500, 5500)
                        val elapsed = (SystemClock.elapsedRealtimeNanos() - start) / 1e6
                        val duration = checkConvertedAudio(output, 5000L)
                        assertTrue(duration in 4900L..5200L && output.length() > 16000)
                        val ms = String.format(Locale.ROOT, "%.3f", elapsed)
                        report.appendText("$tools\t$round\t$codec\t$ms\t${output.length()}\t$duration\n")
                        assertTrue(output.delete())
                    }
                    assertTrue(wave.contentEquals(source.readBytes()))
                }
            }
        }
    }
}
