package org.snapseal.nativeapp

import java.io.ByteArrayInputStream
import java.io.EOFException
import java.io.IOException
import java.net.URL
import java.nio.ByteBuffer
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Synthetic MP4 metadata only. No media data or network access is needed. */
class NativeEmbedPreviewTest {
    private val studio = "https://funnyordie.com/studio/digital/open-film/"
    private val file = "https://videos.files.wordpress.com/Sample42/open-film-sizzle_mp4_hd.mp4"
    private val block = """<div class="wp-block-nk-awb"><div class="nk-awb-wrap" data-awb-type="video"
        data-awb-video="mp4:$file" data-awb-video-muted="true"></div></div>"""

    private fun story(inner: String = block): EmbeddedPage {
        val html = """<link rel="canonical" href="$studio"><title>Open Film</title>
            <article><div class="entry-content">$inner</div></article>"""
        return checkNotNull(NativeEmbed.inspect(studio, html))
    }

    private fun atom(kind: String, bytes: ByteArray, wide: Boolean = false): ByteArray {
        val size = bytes.size + if (wide) 16 else 8
        val box = ByteBuffer.allocate(size).putInt(if (wide) 1 else size).put(kind.toByteArray())
        if (wide) box.putLong(size.toLong())
        return box.put(bytes).array()
    }

    private val fileType = atom("ftyp", "isom0000".toByteArray())
    private fun handler(type: String) = atom("hdlr", ByteArray(8) + type.toByteArray() + ByteArray(12))
    private fun track(type: String, other: ByteArray = byteArrayOf()) =
        atom("trak", atom("mdia", handler(type) + other))
    private fun movie(vararg tracks: ByteArray) = fileType + atom("moov",
        atom("mvhd", ByteArray(100)) + tracks.fold(byteArrayOf()) { result, track -> result + track })

    private inner class Reply(
        val data: ByteArray, val range: String? = "bytes 0-${data.size - 1}/7905649",
        url: String = file, val mime: String = "video/mp4", val size: Long = data.size.toLong()
    ) : HttpsURLConnection(URL(url)) {
        val input = ByteArrayInputStream(data)
        var closed = 0
        override fun connect() = Unit
        override fun disconnect() { closed++ }
        override fun getCipherSuite() = "test"
        override fun getLocalCertificates() = null
        override fun getServerCertificates() = null
        override fun usingProxy() = false
        override fun getHeaderField(key: String?) = if (key.equals("Content-Range", true)) range else null
        override fun getContentType() = mime
        override fun getResponseCode() = if (range == null) 200 else 206
        override fun getContentLengthLong() = size
        override fun getInputStream() = input
    }

    private suspend fun inspect(reply: Reply, doc: EmbeddedPage = story()): JSONObject? {
        var requests = 0
        val result = doc.checkedStudioPreview(checkNotNull(doc.direct)) { address, headers, allowed ->
            requests++
            assertEquals(file, address)
            assertEquals(mapOf("Accept" to "video/mp4", "Range" to "bytes=0-16383"), headers)
            assertTrue(allowed(file))
            assertFalse(allowed("$file?download"))
            assertFalse(allowed(file.replace("Sample42", "Sample24")))
            reply
        }
        assertEquals(1, requests)
        assertEquals(1, reply.closed)
        return result
    }

    private fun format(result: JSONObject) = result.getJSONArray("formats").getJSONObject(0)

    @Test fun aVideoOnlyMovieDropsAudioConversionsAndPreservesTheOriginalPlan() = runBlocking {
        val movie = movie(track("vide"), atom("mvex", atom("trex", ByteArray(24))),
            atom("udta", "soun".toByteArray()))
        val reply = Reply(movie + atom("moof", ByteArray(128)) + atom("mdat", ByteArray(512)))
        val source = story()
        val id = checkNotNull(source.direct).manualEmbedId()
        val result = checkNotNull(inspect(reply, source))
        assertEquals(movie.size, reply.data.size - reply.input.available())
        assertEquals("none", format(result).text("acodec"))
        assertEquals(7905649L, format(result).getLong("filesize"))
        assertEquals(id, result.manualEmbedId())
        for (convert in listOf(false, true)) {
            val media = checkNotNull(NativeResolver(convert, false).normalize(studio, result, "native-embed", 0))
            assertEquals(id, media.clip.pageSource)
            assertNull(media.audioStream)
            assertTrue(media.tracks.isEmpty())
            assertFalse((media.formats + media.additional).any { it.audio || it.mp3 || it.conversion.isNotEmpty() })
            val video = media.formats.single()
            assertTrue(video.label.contains("Sin audio"))
            val plan = checkNotNull(media.nativePlan(video, convert))
            assertEquals(file, plan.primary.source.url)
            assertTrue(plan.primary.video)
            assertFalse(plan.primary.audio)
            assertEquals(7905649L, plan.estimatedBytes)
            assertNull(media.nativePlan(Format("MP3", "bestaudio/best", true, mp3 = true), convert))
        }
    }

    @Test fun aMutedPreviewWithARealSoundTrackRetainsItsAudioChoices() = runBlocking {
        val header = fileType + atom("free", ByteArray(12)) +
            atom("moov", track("vide") + track("subt") + track("soun"), wide = true)
        val reply = Reply(header + ByteArray(40_000), range = null)
        val data = checkNotNull(inspect(reply))
        assertEquals(header.size, reply.data.size - reply.input.available())
        assertNotEquals("none", format(data).text("acodec"))
        val media = checkNotNull(NativeResolver(true, false).normalize(studio, data, "native-embed", 0))
        val option = media.formats.first { it.mp3 }
        val plan = checkNotNull(media.nativePlan(option, true))
        assertEquals("mp3", plan.convertTo)
        assertTrue(plan.primary.audio)
        assertTrue(plan.primary.video)
    }

    @Test fun partialAmbiguousAndOpaqueLayoutsCannotProveTheAbsenceOfAudio() = runBlocking {
        val both = movie(track("vide"), track("soun"))
        val tooLarge = atom("moov", track("vide") + atom("free", ByteArray(20_000)) + track("soun"))
        val nested = atom("trak", atom("mdia", handler("vide") + handler("soun")))
        for (header in listOf(both.copyOf(both.size - 1), movie(track("vide"), nested),
                movie(track("vide"), atom("trak", atom("mdia", byteArrayOf()))),
                movie(track("vide"), track("xxxx")), movie(track("vide"), ByteArray(7)),
                fileType + atom("mdat", both), fileType + tooLarge, fileType + ByteArray(12),
                fileType + ByteBuffer.allocate(16).putInt(1).put("moov".toByteArray()).putLong(-1L).array())) {
            val response = Reply(header, range = null)
            val row = format(checkNotNull(inspect(response)))
            assertFalse(row.has("acodec"))
            assertTrue(response.data.size - response.input.available() <= 16_384)
        }
        assertNull(inspect(Reply(movie(track("soun")))))
    }

    @Test fun protectedMovieAndSampleEntryStopTheAttempt() = runBlocking {
        val sample = atom("stsd", ByteArray(8) + atom("encv", ByteArray(8)))
        val encrypted = atom("minf", atom("stbl", sample))
        for (bytes in listOf(movie(track("vide"), atom("pssh", ByteArray(16))),
                movie(track("vide", encrypted)))) {
            val reply = Reply(bytes)
            assertTrue(runCatching { inspect(reply) }.exceptionOrNull() is ProtectedMedia)
            assertEquals(1, reply.closed)
        }
    }

    @Test fun incorrectRangesRedirectsAndTextBodiesCannotSupplyMetadata() = runBlocking {
        val header = movie(track("vide"))
        assertNull(inspect(Reply(header, "bytes 1-${header.size}/99999")))
        assertNull(inspect(Reply(header, "bytes 0-9/99999")))
        assertNull(inspect(Reply(header, url = file.replace("Sample42", "Sample24"))))
        val bad = Reply(header, mime = "text/html")
        assertTrue(runCatching { inspect(bad) }.exceptionOrNull() is IllegalStateException)
        assertEquals(1, bad.closed)
        val short = Reply(header.copyOf(20), "bytes 0-511/7905649", size = 512L)
        assertTrue(runCatching { inspect(short) }.exceptionOrNull() is EOFException)
        assertEquals(1, short.closed)
    }

    @Test fun denialNotFoundCancellationAndIoFailuresAreNeverRetried() = runBlocking {
        for (issue in listOf(401, 403, 404, 410, 429, 451, 500).map { NativeHttpError(it) } +
                listOf(CancellationException(), IOException())) {
            val entry = story()
            var calls = 0
            val result = runCatching {
                entry.checkedStudioPreview(checkNotNull(entry.direct)) { _, _, _ -> calls++; throw issue }
            }
            assertEquals(1, calls)
            when ((issue as? NativeHttpError)?.status) {
                401, 403, 451 -> assertTrue(result.exceptionOrNull() is ProtectedMedia)
                404, 410 -> assertNull(result.getOrThrow())
                else -> {
                    // Coroutine stack recovery can copy an exception across
                    // Dispatchers.IO while retaining the original as its cause.
                    val error = checkNotNull(result.exceptionOrNull())
                    assertEquals(issue.javaClass, error.javaClass)
                    assertTrue(error === issue || error.cause === issue)
                }
            }
        }
    }

    @Test fun ordinaryMutedPlayersAndChangedPreviewIdentitiesAreNeverProbed() = runBlocking {
        val ordinary = story("""<video muted src="https://media.example.org/open.mp4"></video>""")
        val data = checkNotNull(ordinary.direct)
        assertSame(data, ordinary.checkedStudioPreview(data) { _, _, _ -> error("Ordinary video") })
        assertFalse(format(data).has("acodec"))
        for (item in listOf(story(), story().copy(page = ordinary.page.copy(key = "/studio/film/other")))) {
            val changed = checkNotNull(item.direct)
            format(changed).put("url", file.replace("Sample42", "Sample24"))
            assertNull(item.checkedStudioPreview(changed) { _, _, _ -> error("Wrong resource") })
        }
    }
}
