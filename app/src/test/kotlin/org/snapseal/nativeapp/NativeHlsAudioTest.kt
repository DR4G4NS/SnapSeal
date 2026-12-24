package org.snapseal.nativeapp

import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Synthetic frame boundaries only. Real demuxing and muxing run in the Android tests. */
class NativeHlsAudioTest {
    @get:Rule val files = TemporaryFolder()
    private val source = Source("https://audio.example.org/program.m3u8", emptyMap(), "m3u8_native")
    private val tag = "ID3".toByteArray() + byteArrayOf(4, 0, 0, 0, 0, 0, 4, 1, 2, 3, 4)
    private fun frame(bytes: Int, vararg prefix: Int) =
        ByteArray(bytes) { if (it < prefix.size) prefix[it].toByte() else 0 }
    private val mp3 = frame(417, 0xff, 0xfb, 0x90, 0x44)
    private val ac3 = frame(128, 0x0b, 0x77, 0, 0, 0, 0x40)
    private val enhanced = frame(192, 0x0b, 0x77, 0, 95, 0x30, 0x80)

    private fun playlist(ext: String, count: Int) = buildString {
        appendLine("#EXTM3U")
        repeat(count) { appendLine("#EXTINF:1,\n$it.$ext") }
        appendLine("#EXT-X-ENDLIST")
    }

    private fun client(ext: String, packets: List<ByteArray>, calls: MutableList<Int> = mutableListOf()) =
        NativeHlsClient { address, _ ->
            val bytes = if (address == source.url) playlist(ext, packets.size).toByteArray() else {
                val index = address.substringAfterLast('/').substringBefore('.').toInt()
                calls += index
                packets[index]
            }
            object : HttpURLConnection(URL(address)) {
                override fun getResponseCode() = 200
                override fun getContentLengthLong() = bytes.size.toLong()
                override fun getInputStream() = object : ByteArrayInputStream(bytes) {
                    override fun read(dst: ByteArray, at: Int, len: Int) = super.read(dst, at, minOf(1, len))
                }
                override fun connect() = Unit
                override fun disconnect() = Unit
                override fun usingProxy() = false
            }
        }

    private suspend fun read(ext: String, bytes: ByteArray): File =
        client(ext, listOf(bytes)).download(source, files.newFolder(), "main", 0) {}

    @Test fun layerThreeSupportsPaddingVariableRatesAndLowSamplingRates(): Unit = runBlocking {
        val variable = mp3 + frame(523, 0xff, 0xfb, 0xa2, 0x44)
        val low = frame(208, 0xff, 0xf3, 0x80, 0x44)
        val lower = frame(208, 0xff, 0xe3, 0x40, 0x44)
        for (payload in listOf(variable, low, lower)) {
            val output = read("mp3", tag + payload)
            assertEquals("mp3", output.extension)
            assertArrayEquals(tag + payload, output.readBytes())
        }
    }

    @Test fun dolbyFramesUseBothWordSizesAt44100HzAndExplicitEnhancedLengths(): Unit = runBlocking {
        val f441 = frame(138, 0x0b, 0x77, 0, 0, 0x40, 0x40) + frame(140, 0x0b, 0x77, 0, 0, 0x41, 0x40)
        val f32 = frame(240, 0x0b, 0x77, 0, 0, 0x82, 0x40)
        val large = frame(1024, 0x0b, 0x77, 1, 255, 0x30, 0x80)
        for ((ext, payload) in listOf("ac3" to ac3, "ac3" to f441, "ac3" to f32, "ec3" to (enhanced + large))) {
            val output = read(ext, tag + payload)
            assertEquals(if (ext == "ec3") "eac3" else ext, output.extension)
            assertArrayEquals(tag + payload, output.readBytes())
        }
    }

    @Test fun rejectsTruncationReservedBitsAndCodecChangesWithinAPart(): Unit = runBlocking {
        val invalid = listOf(
            mp3.copyOf(416), ac3.copyOf(127), enhanced.copyOf(191), tag, mp3 + ac3, enhanced + ac3,
            mp3.clone().apply { this[1] = 0xeb.toByte() },
            mp3.clone().apply { this[2] = 0 },
            mp3.clone().apply { this[2] = 0x9c.toByte() },
            ac3.clone().apply { this[4] = 0x26 },
            ac3.clone().apply { this[5] = 0x48 },
            enhanced.clone().apply { this[4] = 0xf0.toByte() },
            enhanced.clone().apply { this[2] = 0xc0.toByte() }
        )
        for (part in invalid) {
            val error = runCatching { read("aac", part) }.exceptionOrNull()
            assertTrue("Expected a structural error for ${part.size} bytes", error is IOException)
        }
    }

    @Test fun aDifferentCodecCannotBeAppendedAfterAResume(): Unit = runBlocking {
        val dir = files.newFolder()
        val before = client("mp3", listOf(tag + mp3, tag + ac3))
        assertTrue(runCatching { before.download(source, dir, "main", 0) {} }.exceptionOrNull() is IOException)
        assertArrayEquals(tag + mp3, dir.resolve("main.hls.part").readBytes())
        val calls = mutableListOf<Int>()
        val repaired = client("mp3", listOf(tag + mp3, tag + mp3), calls)
        val output = repaired.download(source, dir, "main", 0) {}
        assertEquals(listOf(1), calls)
        assertArrayEquals(tag + mp3 + tag + mp3, output.readBytes())
    }

    @Test fun leafAndAudioGroupLabelsDescribeTheAudioContainer() {
        for ((suffix, codec) in listOf("ec3" to "ec-3", "eac3" to "ec-3", "ac3" to "ac-3", "mp3" to "mp3")) {
            val plan = parseNativeHls(playlist(suffix, 1), source.url)
            val row = plan.formats(emptyMap()).single()
            assertEquals("none", row.text("vcodec"))
            assertEquals(codec, row.text("acodec"))
            assertEquals(if (codec == "mp3") "mp3" else "m4a", row.text("ext"))
        }
        val rows = parseNativeHls("""
            #EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="main",NAME="Audio",URI="es.m3u8",LANGUAGE="es",DEFAULT=YES
            #EXT-X-STREAM-INF:BANDWIDTH=900000,CODECS="avc1.42c01e,mp3",AUDIO="main"
            video.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=128000,CODECS="mp3"
            sound.m3u8
        """.trimIndent(), source.url).formats(emptyMap())
        assertEquals(listOf("mp4", "mp3", "mp3"), rows.map { it.text("ext") })
        assertEquals("es", rows.last().text("language"))
    }

    @Test fun remuxUsesTheValidatedCodecAndExplicitConversionTakesPriority(): Unit = runBlocking {
        for ((suffix, data) in listOf("mp3" to mp3, "ac3" to ac3, "ec3" to enhanced)) {
            for (convert in listOf("", "m4a")) {
                val track = NativeStream("hls-a-1", source, "m4a", audio = true)
                val plan = NativePlan(Clip(source.url, "Audio"), Format("Audio", track.id, true),
                    track, null, null, convert)
                val stop = IOException("End of transport test")
                val transfer = NativeTransfer(0, false, { _, args, destination ->
                    assertArrayEquals(data, File(args[1]).readBytes())
                    val packedMp3 = convert.isBlank() && suffix == "mp3"
                    assertEquals(if (packedMp3) "mp3" else "m4a", destination.extension)
                    assertEquals(if (convert.isEmpty()) "copy" else "aac", args[args.indexOf("-c:a") + 1])
                    assertEquals(convert.isEmpty() && !packedMp3, args.windowed(2).contains(listOf("-f", "mp4")))
                    throw stop
                }, segments = client(suffix, listOf(tag + data)))
                val dir = files.newFolder()
                val failure = runCatching { transfer.save(plan, dir) {} }.exceptionOrNull()
                assertEquals(stop.message, (failure as IOException).message)
                assertTrue(dir.listFiles()!!.none { it.name.startsWith("packed-") })
            }
        }
    }

    @Test fun onlyLeadingTagsAtConfirmedBoundariesAreRemovedForMuxing(): Unit = runBlocking {
        val sample = ac3.clone().apply { tag.copyInto(this, 60) }
        val raw = listOf(sample, tag + tag + sample, sample, tag + sample)
        val dir = files.newFolder()
        val sourceFile = client("ac3", raw).download(source, dir, "main", 0) {}
        val clean = checkNotNull(sourceFile.packedMuxInput())
        assertArrayEquals(sample + sample + sample + sample, clean.readBytes())
        assertArrayEquals(raw.fold(byteArrayOf(), ByteArray::plus), sourceFile.readBytes())
        assertTrue(clean.delete())
        assertNull(read("ac3", sample).packedMuxInput())
        val resumed = client("ac3", raw).download(source, dir, "main", 0) {}
        assertArrayEquals(sourceFile.readBytes(), resumed.readBytes())
    }
}
