package org.snapseal.nativeapp

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.extractor.text.CuesWithTiming
import androidx.media3.extractor.text.SubtitleParser.OutputOptions
import java.io.IOException
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PlayerSubripHostTest {
    private val body = "1\r\n00:00:01,000 --> 00:00:04,300\r\n<i>Niña</i>\r\nLínea dos\r\n\r\n" +
        "2\r\n00:00:04,400 --> 00:00:11,500\r\nÚltima\r\n\r\n"

    private fun cues(bytes: ByteArray, options: OutputOptions): List<CuesWithTiming> {
        val lines = mutableListOf<CuesWithTiming>()
        PlayerSubrip().parse(bytes, 0, bytes.size, options) { lines.add(it) }
        return lines.sortedBy { it.startTimeUs }
    }

    @Test fun activeLineIsAvailableAtResumeAndBeforeItWithTheSameStyledText() {
        val encodings = listOf(Charsets.UTF_8, Charsets.UTF_16LE, Charsets.UTF_16BE)
        for (charset in encodings) {
            val input = ("\uFEFF" + body).toByteArray(charset)
            val untouched = input.copyOf()
            val rows = cues(input, OutputOptions.cuesAfterThenRemainingCuesBefore(1_500_000))
            assertEquals(listOf(1_000_000L, 1_500_000L, 4_400_000L), rows.map { it.startTimeUs })
            assertEquals(listOf(1_500_000L, 4_300_000L, 11_500_000L), rows.map { it.endTimeUs })
            assertSame(rows[0].cues.single(), rows[1].cues.single())
            assertEquals("Niña\nLínea dos", rows[1].cues.single().text.toString())
            assertEquals("Última", rows.last().cues.single().text.toString())
            assertArrayEquals(untouched, input)
        }
    }

    @Test fun exactBoundariesAndGapsDoNotDuplicateOrResurrectExpiredText() {
        val bytes = body.toByteArray()
        assertEquals(2, cues(bytes, OutputOptions.allCues()).size)
        fun after(start: Long) = cues(bytes, OutputOptions.onlyCuesAfter(start)).map { it.startTimeUs }
        assertEquals(listOf(1_000_000L, 4_400_000L), after(1_000_000))
        assertEquals(listOf(2_000_000L, 4_400_000L), after(2_000_000))
        assertEquals(listOf(4_400_000L), after(4_300_000))
        assertEquals(listOf(4_400_000L), after(4_350_000))
        assertEquals(listOf(4_400_000L), after(4_400_000))
        assertTrue(after(11_500_000).isEmpty())
    }

    @Test fun fileLimitHandlesKnownAndUnknownLengthsWithoutTruncatingTheMainStream() {
        val max = 2 * 1024 * 1024
        val bytes = ByteArray(max + 1)
        val caption = Uri.parse("content://example/subtitle.srt")
        val other = Uri.parse("content://example/video.mp4")
        val spec = DataSpec(caption)
        val known = PlayerSubripSource(ByteArrayDataSource(bytes), caption)
        try { assertThrows(IOException::class.java) { known.open(spec) } } finally { known.close() }
        try { assertEquals(bytes.size.toLong(), known.open(DataSpec(other))) } finally { known.close() }
        val raw = ByteArrayDataSource(bytes)
        val pipe = object : DataSource by raw {
            override fun open(dataSpec: DataSpec): Long {
                raw.open(dataSpec)
                return C.LENGTH_UNSET.toLong()
            }
        }
        val stream = PlayerSubripSource(pipe, caption)
        try {
            val buffer = ByteArray(max)
            assertEquals(-1L, stream.open(spec))
            assertEquals(max, stream.read(buffer, 0, max))
            assertThrows(IOException::class.java) { stream.read(buffer, 0, 1) }
        } finally { stream.close() }
    }
}
