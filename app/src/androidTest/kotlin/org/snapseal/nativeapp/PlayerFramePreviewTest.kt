package org.snapseal.nativeapp

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaMuxer
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlayerFramePreviewTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    // Index the synthetic three-second DASH fixture as one seekable local MP4.
    private fun fixture(input: File, output: File) {
        input.outputStream().use { sink ->
            val assets = instrumentation.context.assets
            for (name in listOf("init-0", "frag-0-1", "frag-0-2", "frag-0-3")) {
                assets.open("segments/$name.m4s").use { it.copyTo(sink) }
            }
        }
        val source = MediaExtractor()
        try {
            source.setDataSource(input.absolutePath)
            source.selectTrack(0)
            val muxer = MediaMuxer(output.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            try {
                val id = muxer.addTrack(source.getTrackFormat(0))
                muxer.start()
                val bytes = ByteBuffer.allocateDirect(32 * 1024)
                val info = MediaCodec.BufferInfo()
                while (source.sampleTrackIndex >= 0) {
                    bytes.clear()
                    val length = source.readSampleData(bytes, 0)
                    if (length < 0) break
                    val sync = source.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0
                    info.set(0, length, source.sampleTime, if (sync) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                    muxer.writeSampleData(id, bytes, info)
                    if (!source.advance()) break
                }
                muxer.stop()
            } finally {
                muxer.release()
            }
        } finally {
            source.release()
        }
    }

    @Test fun readTwoSmallFramesAndReopenAfterRelease() {
        val root = File(context.cacheDir, "sharing").apply { mkdirs() }
        val input = File.createTempFile("frame_source_", ".mp4", context.cacheDir)
        val output = File.createTempFile("frame_preview_", ".mp4", root)
        try {
            fixture(input, output)
            val uri = FileProvider.getUriForFile(context, context.packageName + ".apk", output)
            // Directly exercise the decoder with our own test descriptor. The
            // normal eligibility filter must still exclude this app provider.
            val task = Transfer("preview", "Preview", "", Format("MP4", "video", false), Stage.DONE,
                uri = uri.toString(), extension = "mp4")
            assertNull(PlayEntry(local = task).localFrameUri())
            repeat(2) {
                LocalFrameReader(context.contentResolver, uri, 64).use { reader ->
                    for (time in listOf(0L, 2_000_000L)) {
                        val frame = checkNotNull(reader.read(time))
                        assertTrue(frame.width in 1..64 && frame.height in 1..40)
                        assertTrue(frame.allocationByteCount in 1..384 * 1024)
                        frame.recycle()
                    }
                }
            }
        } finally {
            input.delete()
            output.delete()
        }
    }
}
