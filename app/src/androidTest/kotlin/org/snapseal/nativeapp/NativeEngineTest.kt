package org.snapseal.nativeapp

import android.media.MediaExtractor
import android.media.MediaFormat
import android.view.WindowManager
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NativeEngineTest {
    private val inst get() = InstrumentationRegistry.getInstrumentation()
    private val ctx get() = inst.targetContext
    private val args get() = InstrumentationRegistry.getArguments()

    @Test fun standaloneDirectAndLocalCodecs(): Unit = runBlocking {
        assumeTrue(args.getString("directCore") == "true" && ctx.publicFixtureWifi())
        assumeTrue(ctx.app.queue.items.value.none { it.downloading })
        val report = File(ctx.cacheDir, "native-direct.tsv")
        report.writeText("kind\tbytes\tresult\n")
        ActivityScenario.launch(MainActivity::class.java).use { activity ->
            activity.onActivity { it.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
            val core = Engine(ctx, nativeOnly = true)
            assertFalse(core.compatibility)
            val url = "https://interactive-examples.mdn.mozilla.net/media/cc0-videos/flower.mp4"
            val data = core.inspect(url)
            assertEquals("native-file", data.clip.pageSource)
            assertEquals("flower", data.clip.title)
            val format = data.formats.single { !it.audio }
            ctx.inScratch { dir ->
                val progress = mutableListOf<TransferProgress>()
                val downloaded = withTimeout(90000) { core.save(url, format, dir) { progress.add(it) } }
                val digest = MessageDigest.getInstance("SHA-256").digest(downloaded.readBytes())
                    .joinToString("") { "%02x".format(it) }
                report.appendText("MP4\t${downloaded.length()}\t$digest\n")
                assertEquals("0cd83d944a6ca7822b4a8306cecc60a36e859b041f6702c6a1ad9ead78924451", digest)
                assertTrue(progress.last().finishing)
                assertTrue(progress.all { it.totalBytes == 1128375L })
                if (core.canConvert) {
                    val choices = data.formats + data.additional
                    for (name in listOf("mp3","m4a","opus")) {
                        val option = choices.first { if (name == "mp3") it.mp3 else it.conversion == name }
                        val plan = checkNotNull(data.nativePlan(option, true))
                        val output = withTimeout(90000) {
                            NativeTransfer(0, true, core::localFfmpeg).save(plan, dir) {}
                        }
                        val reader = MediaExtractor()
                        try {
                            reader.setDataSource(output.absolutePath)
                            val mime = reader.getTrackFormat(0).getString(MediaFormat.KEY_MIME).orEmpty()
                            report.appendText("$name\t${output.length()}\t$mime\n")
                            assertTrue(mime.startsWith("audio/"))
                            assertEquals(1, reader.trackCount)
                        } finally { reader.release() }
                    }
                }
            }
        }
    }
}
