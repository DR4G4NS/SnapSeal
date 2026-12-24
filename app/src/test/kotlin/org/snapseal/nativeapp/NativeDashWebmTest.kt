package org.snapseal.nativeapp

import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Small synthetic EBML documents. Actual Opus packets are tested on Android. */
class NativeDashWebmTest {
    @get:Rule val files = TemporaryFolder()
    private val base = "https://media.example.org/dash/"
    private val source = Source(base + "index.mpd", emptyMap(), "dash")
    private val xml = """
        <MPD mediaPresentationDuration="PT4S"><Period>
          <AdaptationSet mimeType="video/webm" codecs="vp9" frameRate="30000/1001">
            <SegmentTemplate initialization="v.hdr" media="v-@Number@.chk" duration="2"/>
            <Representation id="v" width="640" height="360" bandwidth="600000"/>
          </AdaptationSet>
          <AdaptationSet mimeType="audio/webm" codecs="opus" lang="es" audioSamplingRate="48000">
            <AudioChannelConfiguration schemeIdUri="urn:mpeg:dash:23003:3:audio_channel_configuration:2011" value="2"/>
            <Representation id="a" bandwidth="96000"><SegmentList duration="2">
              <Initialization sourceURL="a.hdr"/><SegmentURL media="a-1.chk"/><SegmentURL media="a-2.chk"/>
            </SegmentList></Representation>
          </AdaptationSet>
        </Period></MPD>
    """.trimIndent().replace('@', '$')

    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }
    private fun box(id: Int, payload: ByteArray, open: Boolean = false): ByteArray {
        val key = bytes(id ushr 24, id ushr 16, id ushr 8, id).dropWhile { it == 0.toByte() }.toByteArray()
        val length = when {
            open -> bytes(0xff)
            payload.size <= 126 -> bytes(128 + payload.size)
            else -> bytes(64 + payload.size / 256, payload.size % 256)
        }
        return key + length + payload
    }

    private fun initialization(codec: String, extra: ByteArray = byteArrayOf(), type: String = "webm"): ByteArray {
        val header = box(0x1a45dfa3, box(0x4282, type.toByteArray()))
        val info = box(0x1549a966, box(0x2ad7b1, bytes(0x0f, 0x42, 0x40)))
        val track = box(0xd7, bytes(1)) + box(0x83, bytes(if (codec.startsWith("A_")) 2 else 1)) +
            box(0x86, codec.toByteArray()) + extra
        return header + box(0x18538067, info + box(0x1654ae6b, box(0xae, track)), open = true)
    }

    private fun cluster(sequence: Int, group: Boolean = false, open: Boolean = false, length: Int = 1): ByteArray {
        val data = bytes(0x81, 0, 0, 0x80) + ByteArray(length) { sequence.toByte() }
        val sample = if (group) box(0xa0, box(0xa1, data)) else box(0xa3, data)
        return box(0x1f43b675, box(0xe7, bytes(sequence)) + sample, open)
    }

    private val requests = mutableListOf<String>()

    private suspend fun receive(
        header: ByteArray, first: ByteArray = cluster(1), second: ByteArray = cluster(2),
        video: Boolean = false, dir: File = files.newFolder(), ext: String = "webm"
    ): File {
        val key = if (video) "v" else "a"
        val list = mapOf("$key.hdr" to header, "$key-1.chk" to first, "$key-2.chk" to second)
        val client = NativeHlsClient { url, _ ->
            val name = url.removePrefix(base)
            requests += name
            val content = list.getValue(name)
            object : HttpURLConnection(URL(url)) {
                override fun connect() = Unit
                override fun disconnect() = Unit
                override fun usingProxy() = false
                override fun getResponseCode() = 200
                override fun getContentLengthLong() = content.size.toLong()
                override fun getInputStream() = ByteArrayInputStream(content)
            }
        }
        val id = if (video) "dash-0-v" else "dash-1-a"
        val stream = NativeStream(id, source, ext, video = video, audio = !video)
        return NativeDash.downloadTrack(stream, NativeDash.parse(source, xml), dir, "main", 0, {}, client)
    }

    @Test fun readsTemplatesListsChannelsAndFrameRatesAndPairsWithinTheProgram() {
        val rows = NativeDash.parse(source, xml)
        assertEquals(2, rows.size)
        val (video, audio) = rows
        assertEquals("webm", video.format.text("ext"))
        assertEquals("webm", audio.format.text("ext"))
        assertEquals(30000.0 / 1001, video.format.getDouble("fps"), 1e-8)
        assertEquals(2, audio.format.getInt("audio_channels"))
        assertEquals(48000, audio.format.getInt("asr"))
        assertEquals(base + "v-2.chk", video.segments.last().url)
        assertEquals(base + "a-2.chk", audio.segments.last().url)
        val metadata = Metadata.read(JSONObject().put("formats", JSONArray(rows.map { it.format })), source.url, true)
        val plan = checkNotNull(metadata.nativePlan(metadata.formats.first(), true))
        assertEquals("dash-0-v+dash-1-a", plan.format.selector)
        assertEquals("webm", plan.primary.ext)
        assertEquals("webm", plan.second?.ext)
        assertEquals("es", metadata.tracks.single().language)
    }

    @Test fun progressiveWebmUsesItsOwnFileAndNeverChangesTheEmbeddedMpdPolicy() {
        val document = """<MPD><Period><AdaptationSet mimeType="audio/webm" codecs="opus">
            <Representation id="a"><BaseURL>sound.webm</BaseURL><SegmentBase indexRange="801-880">
            <Initialization range="0-800"/></SegmentBase></Representation></AdaptationSet></Period></MPD>"""
        val direct = NativeDash.parse(source, document).single()
        assertTrue(direct.segments.isEmpty())
        assertEquals("https", direct.format.text("protocol"))
        assertEquals(base + "sound.webm", direct.format.text("url"))
        assertEquals("webm", direct.format.text("ext"))
        assertThrows(IOException::class.java) { NativeDash.parse(source, document, embedded = true) }
        assertTrue(NativeDash.parse(source, document.replace("sound.webm", "other.m4a")).isEmpty())
        assertThrows(IOException::class.java) { NativeDash.parse(source, xml.replace("a.hdr", "a.m4s")) }
        assertThrows(ProtectedMedia::class.java) {
            NativeDash.parse(source, xml.replace("<Period>", "<Period><ContentProtection/>"))
        }
    }

    @Test fun readsSeparateAudioOrVideoWithLargerBlocksAndMultipleClusters(): Unit = runBlocking {
        for (codec in listOf("A_OPUS", "A_VORBIS", "V_VP8", "V_VP9", "V_AV1")) {
            val header = initialization(codec)
            val first = cluster(1, length = 9_111) + cluster(2, group = true)
            val second = cluster(3, open = true)
            val output = receive(header, first, second, video = codec.startsWith("V_"))
            assertEquals("webm", output.extension)
            assertArrayEquals(header + first + second, output.readBytes())
        }
    }

    @Test fun rejectedInitializationsDoNotOpenMediaRequests(): Unit = runBlocking {
        val clear = initialization("A_OPUS")
        for (init in listOf(initialization("V_VP9"), initialization("A_AAC"), initialization("A_OPUS", type = "matroska"),
                clear.copyOf(clear.size - 2), clear + clear, cluster(1), bytes(0, 0, 0))) {
            requests.clear()
            assertTrue(runCatching { receive(init) }.exceptionOrNull() is IOException)
            assertEquals(listOf("a.hdr"), requests)
        }
        requests.clear()
        val protected = initialization("A_OPUS", box(0x6d80, box(0x6240, box(0x5035, byteArrayOf()))))
        assertTrue(runCatching { receive(protected) }.exceptionOrNull() is ProtectedMedia)
        assertEquals(listOf("a.hdr"), requests)
    }

    @Test fun aMissingLastByteDoesNotAdvanceTheJournal(): Unit = runBlocking {
        val dir = files.newFolder()
        val header = initialization("A_OPUS")
        val first = cluster(0)
        val second = cluster(1, group = true)
        val broken = second.copyOf(second.size - 1)
        assertTrue(runCatching { receive(header, first, broken, dir = dir) }.exceptionOrNull() is IOException)
        assertArrayEquals(header + first, dir.resolve("main.hls.part").readBytes())
        requests.clear()
        val repaired = receive(header, first, second, dir = dir)
        assertEquals(listOf("a-2.chk"), requests)
        assertArrayEquals(header + first + second, repaired.readBytes())
    }

    @Test fun emptyClustersMissingTimestampsAndFormatChangesStayUnpublished(): Unit = runBlocking {
        val header = initialization("A_OPUS")
        val noTime = box(0x1f43b675, box(0xa3, bytes(0x81, 0, 0, 0x80, 99)))
        val noMedia = box(0x1f43b675, box(0xe7, bytes(0)))
        for (part in listOf(noTime, noMedia, header, cluster(0, length = 0), bytes(0x1f, 0x43, 0xb6, 0x75, 0))) {
            assertTrue(runCatching { receive(header, part) }.exceptionOrNull() is IOException)
        }
        requests.clear()
        assertTrue(runCatching { receive(header, ext = "m4a") }.exceptionOrNull() is IOException)
        assertTrue(requests.isEmpty())
    }
}
