package org.snapseal.nativeapp

import java.io.ByteArrayInputStream
import java.io.IOException
import java.net.URL
import java.nio.ByteBuffer
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** Generated structure only. No assets or service calls are involved. */
class NativeOpenMusicPreviewTest {
    private val song = checkNotNull(NativeOpenMusic.link("https://www.shazam.com/song/57/concert"))
    private val deezer = checkNotNull(NativeOpenMusic.link("https://www.deezer.com/track/57"))
    private fun box(type: String, body: ByteArray, wide: Boolean = false): ByteArray {
        val size = body.size + if (wide) 16 else 8
        return ByteBuffer.allocate(size).putInt(if (wide) 1 else size).put(type.toByteArray())
            .apply { if (wide) putLong(size.toLong()) }.put(body).array()
    }
    private val prefix = box("ftyp", "M4A 0000isommp42".toByteArray())
    private val media = box("mdat", ByteArray(512))
    private val extension = box("esds", ByteArray(4) + "description".toByteArray())
    private fun track(handler: String = "soun", config: ByteArray = extension,
                      name: String = "mp4a", count: Int = 1, version: Int = 0,
                      group: ByteArray = ByteArray(0)): ByteArray {
        val sample = box(name, ByteArray(28).apply { this[9] = version.toByte() } + config)
        val description = box("stsd", ByteBuffer.allocate(8).putInt(0).putInt(count).array() + sample)
        val info = box("minf", box("stbl", description + group))
        val hdlr = box("hdlr", ByteArray(8) + handler.toByteArray() + ByteArray(12))
        return box("trak", box("mdia", hdlr + info))
    }
    private val audio = box("moov", track())
    private class Response(
        val bytes: ByteArray, val type: String = "audio/mp4", val declared: Long = bytes.size.toLong(),
        val range: String? = null, val cancel: Boolean = false
    ) : HttpsURLConnection(URL("https://example.org/preview.m4a")) {
        var opened = 0
        var closed = 0
        override fun connect() = Unit
        override fun disconnect() { closed++ }
        override fun usingProxy() = false
        override fun getCipherSuite() = "fixture"
        override fun getLocalCertificates() = null
        override fun getServerCertificates() = null
        override fun getContentType() = type
        override fun getResponseCode() = if (range != null) 206 else 200
        override fun getHeaderField(name: String?) = if (name == "Content-Range") range else null
        override fun getContentLengthLong() = declared
        override fun getInputStream(): ByteArrayInputStream {
            opened++
            if (cancel) throw CancellationException()
            return ByteArrayInputStream(bytes)
        }
    }

    private fun refused(response: Response, origin: OpenMusicLink = song): Throwable {
        val result = runCatching { runBlocking { NativeOpenMusicPreview.read(origin, response) } }
        assertEquals(1, response.closed)
        return checkNotNull(result.exceptionOrNull())
    }

    @Test fun indexBeforeOrAfterPayloadWorksWithoutScanningAudioOrLabelsForBoxNames(): Unit = runBlocking {
        val title = box("udta", "A title mentioning pssh sinf M4P  enca encv".toByteArray())
        val sound = box("moov", track() + title, wide = true)
        val payload = box("mdat", "psshencasinf".toByteArray() + ByteArray(1_900_000))
        for (bytes in listOf(prefix + audio + media, prefix + payload + sound, prefix + sound + payload)) {
            val response = Response(bytes)
            assertArrayEquals(bytes, NativeOpenMusicPreview.read(song, response))
            assertEquals(1, response.opened)
            assertEquals(1, response.closed)
        }
    }

    @Test fun validPartialResponseCoveringTheWholeSampleAndUnknownLengthUseTheSameValidation(): Unit = runBlocking {
        val bytes = prefix + audio + media
        for (response in listOf(Response(bytes, "audio/x-m4a", -1),
            Response(bytes, "application/octet-stream", range = "bytes 0-${bytes.lastIndex}/${bytes.size}"))) {
            assertArrayEquals(bytes, NativeOpenMusicPreview.read(song, response))
            assertEquals(1, response.closed)
        }
    }

    @Test fun realProtectionBoxesInTheIndexSampleEntryOrBrandStopPlayback() {
        val inside = track(config = extension + box("sinf", box("schm", ByteArray(12))))
        val blocked = listOf(
            prefix + box("moov", inside) + media,
            prefix + box("moov", track(name = "enca")) + media,
            prefix + box("moov", track() + box("pssh", ByteArray(32))) + media,
            prefix + audio + media + box("pssh", ByteArray(32)),
            box("ftyp", "M4P 0000isom".toByteArray()) + audio + media,
            box("ftyp", "M4A 0000isomM4P ".toByteArray()) + audio + media
        )
        for (value in blocked) assertTrue(refused(Response(value)) is ProtectedMedia)
    }

    @Test fun audioRecoveryGroupsAreDistinctFromEncryptionAndFragmentedIndexes(): Unit = runBlocking {
        fun file(kind: String, name: String): ByteArray {
            val group = box(kind, ByteArray(4) + name.toByteArray() + ByteArray(4))
            return prefix + box("moov", track(group = group)) + media
        }
        for (kind in listOf("sgpd", "sbgp")) {
            val bytes = file(kind, "roll")
            assertArrayEquals(bytes, NativeOpenMusicPreview.read(song, Response(bytes)))
            assertTrue(refused(Response(file(kind, "seig"))) is ProtectedMedia)
            assertTrue(refused(Response(file(kind, "xxxx"))) is IOException)
        }
        for (kind in listOf("saiz", "saio")) assertTrue(refused(Response(file(kind, "test"))) is ProtectedMedia)
        assertTrue(refused(Response(prefix + box("moov", track() + box("mvex", ByteArray(16))) + media)) is IOException)
        assertTrue(refused(Response(box("ftyp", "xxxx0000mp42".toByteArray()) + audio + media)) is IOException)
    }

    @Test fun aDeclaredM4aNeedsOneAudioTrackAnUnambiguousDescriptionAndACompletePayload() {
        val invalid = listOf(
            prefix + audio, prefix + media, prefix + media + audio + audio,
            prefix + box("moov", track("vide")) + media,
            prefix + box("moov", track() + track("vide")) + media,
            prefix + box("moov", track(count = 2)) + media,
            prefix + box("moov", track(version = 1)) + media,
            prefix + box("moov", track(config = ByteArray(0))) + media,
            prefix + box("moov", track(config = extension + extension)) + media,
            prefix + box("moov", track(config = extension + box("xxxx", ByteArray(8)))) + media,
            prefix + box("moov", track() + box("free", ByteArray(512_000))) + media,
            prefix + audio + box("mdat", ByteArray(0)), prefix + audio + media.copyOf(30),
            prefix + audio + media + byteArrayOf(1, 2)
        )
        for (value in invalid) assertTrue(refused(Response(value)) is IOException)
    }

    @Test fun mimeMismatchPartialBodiesAndCancellationCloseExactlyOnce() {
        val bytes = prefix + audio + media
        val mp3 = Response(bytes, "audio/mpeg")
        assertTrue(refused(mp3) is IOException)
        assertEquals(0, mp3.opened)
        val m4a = Response(bytes)
        assertTrue(refused(m4a, deezer) is IOException)
        assertEquals(0, m4a.opened)
        for (response in listOf(Response(bytes, declared = bytes.size + 1L),
            Response(bytes, declared = bytes.size - 1L),
            Response(bytes, range = "bytes 0-${bytes.lastIndex}/${bytes.size + 1}"))) {
            assertTrue(refused(response) is IOException)
        }
        assertTrue(refused(Response(bytes, cancel = true)) is CancellationException)
        val album = checkNotNull(NativeOpenMusic.link("https://www.deezer.com/album/57"))
        val rejected = Response(bytes)
        assertTrue(refused(rejected, album) is ProtectedMedia)
        assertEquals(0, rejected.opened)
    }
}
