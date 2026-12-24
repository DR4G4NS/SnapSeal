package org.snapseal.nativeapp

import java.io.ByteArrayInputStream
import java.net.URL
import java.nio.ByteBuffer
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Local catalogue, synthetic box structure and a single in-memory HTTP reply. */
class NativeArchiveQualityTest {
    @get:Rule val folder = TemporaryFolder()
    private val id = "ReadingDemo"
    private val page = "https://archive.org/details/$id"
    private val resolver = NativeResolver(false, false)
    private fun record(name: String, kind: String, size: Int, original: String = "") =
        JSONObject().put("name", name).put("size", size.toString()).put("format", kind).apply {
            put("source", if (original.isBlank()) "original" else "derivative")
            if (original.isNotBlank()) put("original", original)
        }
    private fun original() = record("reading.mp3", "VBR MP3", 1_200_000)
    private fun small(name: String = "small.mp3") = record(name, "64Kbps MP3", 640_000, "reading.mp3")
    private fun book(size: Int = 210_000) = record("whole.m4b", "Audiobook", size)
    private fun data(vararg rows: JSONObject) = JSONObject().put("metadata", JSONObject()
        .put("identifier", id).put("mediatype", "audio").put("title", "A reading"))
        .put("files", JSONArray(rows.toList()))
    private fun read(raw: JSONObject) = checkNotNull(NativeArchive.read(id, raw))
    private suspend fun media(doc: JSONObject, choice: Format? = null): Media {
        val index = choice?.playlistIndex ?: 0
        val target = checkNotNull(doc.archiveSelection(choice?.pageSource.orEmpty(), index))
        return checkNotNull(resolver.normalize(page, target, "native-public", index))
    }

    @Test fun aDeclaredLowRateIsItsOwnDirectChoiceAndVbrIsNeverRelabelled(): Unit = runBlocking {
        val item = media(read(data(small().put("bitrate", "64"), original().put("length", "1:20.43"),
            record("copy.ogg", "Ogg Vorbis", 745_000, "reading.mp3"))))
        assertEquals(80, item.clip.seconds)
        assertEquals(listOf("MP3 · Original", "OGG · Original"), item.formats.map { it.label })
        val low = item.additional.single()
        assertEquals("MP3 · 64 kbps", low.label)
        assertEquals(640_000L, low.bytes)
        assertFalse(low.mp3)
        val plan = checkNotNull(item.nativePlan(low, false))
        assertTrue(plan.primary.audio && !plan.primary.video && plan.primary.direct)
        assertEquals("", plan.convertTo)
        assertEquals("https://archive.org/download/$id/small.mp3", plan.primary.source.url)
        assertEquals(1_200_000L, item.nativePlan(item.formats.first(), false)?.estimatedBytes)
    }

    @Test fun missingLengthAndInvalidRatesNeverInventQualitiesOrHideTheOriginal(): Unit = runBlocking {
        val item = media(read(data(small(), original())))
        assertEquals("MP3 · 64 kbps", item.formats.single().label)
        val source = item.additional.single()
        assertEquals("MP3 · Original", source.label)
        assertEquals("archive-" + manifestId("reading.mp3"), source.selector)
        assertEquals("reading.mp3", item.nativePlan(source, false)?.primary?.source?.url?.substringAfterLast('/'))
        for (field in listOf("32", "4000", "-1", "64.25", "n/a", "1e2", "+64", "64kbps")) {
            val doc = read(data(small().put("bitrate", field)))
            assertFalse(field, doc.getJSONArray("formats").getJSONObject(0).has("abr"))
        }
        val timed = data(original(), small().put("bitrate", 64))
        timed.getJSONObject("metadata").put("runtime", "1:20")
        val timedItem = media(read(timed))
        assertEquals(80, timedItem.clip.seconds)
        assertEquals("MP3 · Original", timedItem.formats.single().label)
        assertEquals("MP3 · 64 kbps", timedItem.additional.single().label)
    }

    @Test fun oldSingleEntryIdsSurviveANewBookButNotARenamedDerivative(): Unit = runBlocking {
        // Earlier builds used the Original label even for a 64 kbps derivative.
        val saved = Format("MP3 · Original", "archive-" + manifestId("small.mp3"), true,
            pageSource = "native-archive-" + manifestId(id, "reading.mp3"))
        val next = read(data(book(), original(), small()))
        val all = media(next)
        assertEquals(2, all.parts.size)
        assertNull(all.parts.first().nativePlan(saved, false))
        val restored = media(next, saved)
        assertEquals(0, restored.clip.itemIndex)
        assertEquals(saved.pageSource, restored.clip.pageSource)
        assertEquals("https://archive.org/download/$id/small.mp3",
            restored.nativePlan(saved, false)?.primary?.source?.url)
        val newChoice = restored.formats.single { it.label == "MP3 · 64 kbps" }
        val missing = media(read(data(original(), small("different.mp3"))), newChoice)
        assertNull(missing.nativePlan(newChoice, false))
        assertNull(missing.nativePlan(saved, false))
    }

    @Test fun aRestrictedParentBlocksIndirectCopiesRegardlessOfOrderOrContainer() {
        val explicit = small()
        val intermediate = record("reading.mp3", "MP3", 100, "pass.bin")
        val other = record("pass.bin", "Unrecognised", 100, "master.wav")
        for (root in listOf(
            record("master.wav", "Wave", 100).put("private", true),
            record("master.wav", "Wave", 100).put("collection", JSONArray().put(" LoggedIn ")),
            record("master.wav", "Wave", 100).put("no_download", 1)
        )) {
            val chain = arrayOf(explicit, intermediate, other, root)
            assertThrows(ProtectedMedia::class.java) { read(data(*chain)) }
            val available = read(data(*chain, book()))
            assertEquals("m4b", available.getJSONArray("formats").getJSONObject(0).text("ext"))
        }
        val entire = data(book())
        entire.getJSONObject("metadata").put("collection", " loggedin ")
        assertThrows(ProtectedMedia::class.java) { read(entire) }
    }

    @Test fun extensionAloneDoesNotAuthorizeAudiobooks() {
        assertNull(NativeArchive.read(id, data(book().put("format", "Text"))))
        val wrong = data(book())
        wrong.getJSONObject("metadata").put("mediatype", "texts")
        assertNull(NativeArchive.read(id, wrong))
        assertThrows(ProtectedMedia::class.java) { read(data(book().put("has_drm", true))) }
        assertNull(identifyMedia(box("ftyp", "M4P ".toByteArray()), "m4b"))
        assertNull(identifyMedia(box("ftyp", "heic".toByteArray()), "m4b"))
        assertEquals(NativeKind("m4a", true), identifyMedia(box("ftyp", "M4B ".toByteArray()), "m4a"))
        assertEquals(NativeKind("mp4", false), identifyMedia(box("ftyp", "isom".toByteArray()), "mp4"))
    }

    @Test fun aPublicCopyrightNoticeOnlyDescribesTheArchiveItemAndCannotGrantAccess() {
        val old = "http://creativecommons.org/licenses/publicdomain/"
        val zero = "https://creativecommons.org/publicdomain/zero/1.0/"
        fun catalog(url: Any) = data(book()).apply { getJSONObject("metadata").put("licenseurl", url) }
        for (notice in listOf(old, zero, "https://creativecommons.org/licenses/by-sa/4.0/",
            "https://creativecommons.org/publicdomain/mark/1.0/")) {
            val source = catalog(notice)
            assertEquals("m4b", read(source).getJSONArray("formats").getJSONObject(0).text("ext"))
            assertEquals(notice, source.getJSONObject("metadata").text("licenseurl"))
        }
        for (bad in listOf("https://media.example/license", zero.replace(".org", ".org.example"),
            zero.replace(".org", ".org@elsewhere.example"), zero + "extra", zero + "?redirect=other",
            zero + "#license", JSONArray().put(zero), JSONObject().put("url", old))) {
            assertThrows(ProtectedMedia::class.java) { read(catalog(bad)) }
        }
        for (key in listOf("license_url", "licenseUrl", "drm", "is_private", "access-restricted-item",
            "stream_only", "no_download", "is_encrypted", "login_required")) {
            val source = catalog(old)
            source.getJSONObject("metadata").put(key, true)
            assertThrows(ProtectedMedia::class.java) { read(source) }
        }
        assertThrows(ProtectedMedia::class.java) { read(catalog(zero).put("licenseurl", old)) }
        assertThrows(ProtectedMedia::class.java) { read(data(book().put("licenseurl", old))) }
    }

    private fun box(name: String, body: ByteArray): ByteArray = ByteBuffer.allocate(body.size + 8)
        .putInt(body.size + 8).put(name.toByteArray()).put(body).array()
    private fun oggPage(body: String): ByteArray {
        val data = body.toByteArray(Charsets.ISO_8859_1)
        return "OggS".toByteArray() + byteArrayOf(0, 2) + ByteArray(20) + byteArrayOf(1, data.size.toByte()) + data
    }

    @Test fun oggVideoKeepsItsOwnExtensionWhenAudioPacketsComeFirst(): Unit = runBlocking {
        val vorbis = oggPage("\u0001vorbis0")
        val opus = oggPage("OpusHead00000")
        val video = oggPage("\u0080theora00000")
        assertEquals(NativeKind("ogg", true), identifyMedia(vorbis, "ogg"))
        assertEquals(NativeKind("ogg", true), identifyMedia(oggPage("\u0001vorbisOpusHead"), "ogg"))
        assertEquals(NativeKind("opus", true), identifyMedia(opus, "opus"))
        assertEquals(NativeKind("ogv", false), identifyMedia(video, "ogv"))
        assertEquals(NativeKind("ogv", false), identifyMedia(opus + video, "ogv"))
        assertNull(identifyMedia(vorbis, "ogv", "video/ogg"))
        assertNull(identifyMedia(oggPage("\u0001vorbis\u0080theora"), "ogv"))
        assertNull(identifyMedia(video.copyOf(32), "ogv"))
        assertNull(identifyMedia(video.copyOf().apply { this[5] = 0 }, "ogv"))
        val bytes = vorbis + video
        val source = record("motion.ogv", "Ogg Video", bytes.size, "motion.mov").put("height", 304)
        val raw = data(source)
        raw.getJSONObject("metadata").put("mediatype", "movies")
        val item = media(read(raw))
        val option = item.formats.single()
        assertEquals("304p · OGV", option.label)
        val plan = checkNotNull(item.nativePlan(option, false))
        assertTrue(plan.primary.video && plan.primary.direct)
        assertEquals("ogv", plan.primary.ext)
        val worker = NativeTransfer(0, false, null, files = NativeFile { address, _ ->
            assertEquals("https://archive.org/download/$id/motion.ogv", address)
            Reply(address, bytes, "video/ogg")
        })
        val output = worker.save(plan, folder.newFolder()) {}
        assertEquals("ogv", output.extension)
        assertArrayEquals(bytes, output.readBytes())
    }

    private fun track(kind: String) = box("trak", box("mdia", box("hdlr", ByteArray(8) + kind.toByteArray())))
    @Test fun onlyAnIdentifiedTheoraPartialWithTheSameStrongValidatorCanResume(): Unit = runBlocking {
        val full = oggPage("\u0080theora00000") + ByteArray(800) { (it % 249).toByte() }
        val raw = data(record("motion.ogv", "Ogg Video", full.size))
        val item = media(read(raw))
        val track = checkNotNull(item.nativePlan(item.formats.single(), false)).primary
        assertTrue(track.declaredLength)
        val original = full.copyOf(512)
        val state = "${full.size}\n\"original\""
        suspend fun fetch(marker: String, prefix: ByteArray, resume: Boolean, changed: Boolean = false) {
            val dir = folder.newFolder()
            dir.resolve("main.ogg.part").writeBytes(prefix)
            dir.resolve("main.validator").writeText(marker)
            var calls = 0
            val client = NativeFile { address, headers ->
                if (++calls == 1 && resume) {
                    assertEquals("bytes=512-", headers["Range"])
                    assertEquals("\"original\"", headers["If-Range"])
                    Reply(address, full.copyOfRange(512, full.size), "video/ogg", 512,
                        if (changed) "\"another\"" else "\"original\"")
                } else {
                    assertNull(headers["Range"])
                    assertNull(headers["If-Range"])
                    Reply(address, full, "video/ogg")
                }
            }
            var reused = -1L
            val output = client.downloadTrack(track, dir, "main", 0, false) { reused = it.reusedBytes }
            assertArrayEquals(full, output.readBytes())
            assertEquals("main.ogv", output.name)
            assertEquals(if (resume && !changed) 512L else 0L, reused)
            assertEquals(if (changed) 2 else 1, calls)
            assertFalse(dir.resolve("main.validator").exists())
            assertFalse(dir.resolve("main.ogv.part").exists())
            if (resume) assertFalse(dir.resolve("main.ogg.part").exists())
        }
        fetch(state, original, true)
        fetch(state, original.clone().apply { this[128] = -1 }, true, changed = true)
        fetch(state, oggPage("\u0001vorbis").copyOf(512), false)
        fetch(state, original.copyOf(20), false)
        fetch("${full.size}\nW/\"weak\"", original, false)
        fetch("${full.size + 1}\n\"original\"", original, false)
        fetch("$state\nnot-a-redirect-marker", original, false)
    }

    private class Reply(address: String, private val bytes: ByteArray, private val mime: String = "audio/mp4",
                        private val offset: Int = 0, private val tag: String? = null) :
        HttpsURLConnection(URL(address)) {
        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun usingProxy() = false
        override fun getCipherSuite() = "test"
        override fun getLocalCertificates() = null
        override fun getServerCertificates() = null
        override fun getResponseCode() = if (offset > 0) 206 else 200
        override fun getContentType() = mime
        override fun getHeaderField(name: String?): String? = when (name) {
            "Content-Range" -> if (offset == 0) null else "bytes $offset-${offset + bytes.size - 1}/${offset + bytes.size}"
            "ETag" -> tag
            else -> null
        }
        override fun getContentLengthLong() = bytes.size.toLong()
        override fun getInputStream() = ByteArrayInputStream(bytes)
    }

    @Test fun directM4bPreservesAllChapterAndTagBytesWithMetadataEnabled(): Unit = runBlocking {
        for (brand in listOf("M4B ", "M4A ", "isom")) {
            val chapters = box("udta", box("chpl", "section one".toByteArray()) +
                box("meta", "author and cover".toByteArray()))
            val bytes = box("ftyp", brand.toByteArray() + ByteArray(8)) +
                box("moov", track("soun") + track("text") + chapters) + box("mdat", ByteArray(120))
            val item = media(read(data(book(bytes.size))))
            val option = item.formats.single()
            assertEquals("M4B · Original", option.label)
            val plan = checkNotNull(item.nativePlan(option, false))
            assertTrue(plan.primary.audio && !plan.primary.video && plan.primary.direct)
            assertEquals("", plan.convertTo)
            assertFalse(plan.split)
            var calls = 0
            val transfer = NativeTransfer(0, true, { _, _, _ -> error("Unexpected remux") },
                files = NativeFile { url, _ ->
                    assertEquals("https://archive.org/download/$id/whole.m4b", url)
                    calls++
                    Reply(url, bytes)
                })
            val result = transfer.save(plan, folder.newFolder()) {}
            assertEquals(1, calls)
            assertEquals("m4b", result.extension)
            assertArrayEquals(bytes, result.readBytes())
        }
    }
}
