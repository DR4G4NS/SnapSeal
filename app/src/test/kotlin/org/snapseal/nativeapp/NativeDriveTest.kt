package org.snapseal.nativeapp

import java.io.ByteArrayInputStream
import java.net.URI
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

/** Discovers only links in the fixture and verifies response handling using an in-memory socket. */
class NativeDriveTest {
    private val id = "sample-file-ID_123456789"
    private val viewer = "https://drive.google.com/file/d/$id/view"
    private val file = "https://drive.usercontent.google.com/uc?id=$id&export=download"
    private val finalUrl = "https://drive.usercontent.google.com/download?export=download&id=$id"
    private val form = """<form id="download-form" action="/download">
        <input type="hidden" name="confirm" value="not-a-real-code"><button>Continue</button></form>"""
    private val demo = ByteArray(128).apply { "ftypisom".toByteArray().copyInto(this, 4) }

    private fun descriptor(target: String = file, mime: String = "video/mp4", declared: String = id): String {
        val row = JSONArray().put(1, "Flower").put(11, mime).put(18, target)
            .put(34, JSONArray().put(2, JSONArray().put(declared)))
        return """<html><head><meta property="og:url" content="$viewer"></head>
            <body><script>var viewerData = {"itemJson":$row};</script></body></html>"""
    }

    private class MemoryReply(mime: String, bytes: ByteArray) :
        HttpsURLConnection(URI("https://example.org/unused").toURL()) {
        private val kind = mime
        private val payload = ByteArrayInputStream(bytes)
        private val length = bytes.size.toLong()
        var closed = false
        override fun connect() = error("Only the in-memory response is expected")
        override fun disconnect() { closed = true }
        override fun getCipherSuite() = "test"
        override fun getLocalCertificates() = null
        override fun getServerCertificates() = null
        override fun usingProxy() = false
        override fun getResponseCode() = 200
        override fun getContentType() = kind
        override fun getContentLengthLong() = length
        override fun getHeaderField(name: String?) = null
        override fun getInputStream() = payload
    }

    @Test fun viewPreviewAndOpenLinksAreBoundToOnePublicFile() {
        val input = checkNotNull(NativeDrive.address(viewer))
        for (value in listOf(viewer, "$viewer?usp=sharing", viewer.replace("view", "preview"),
            "https://docs.google.com/file/d/$id/view", "https://drive.google.com/open?id=$id"))
            assertTrue(value, NativeDrive.accepts(input, value))
        for (value in listOf("https://drive.google.com/", viewer.replace(id, "other-file-ID_123456789"),
            "$viewer?id=wrong", "$viewer?resourcekey=private", "$viewer?authuser=1",
            "https://drive.google.com/drive/folders/$id", viewer.replace("https://", "http://"),
            viewer.replace("google.com/", "google.com.invalid/"), "$viewer?token=test", file))
            assertFalse(value, NativeDrive.accepts(input, value))
        val target = checkNotNull(NativeDrive.address(file))
        assertTrue(NativeDrive.accepts(target, finalUrl))
        assertFalse(NativeDrive.accepts(target, "$file&id=$id"))
        assertFalse(NativeDrive.accepts(target, "$file&signature=demo"))
        assertFalse(NativeDrive.accepts(target, finalUrl.replace(id, "another-item-1234")))
        assertTrue(runCatching { NativeDrive.accepts(target, "$file&confirm=demo") }
            .exceptionOrNull() is NativeDriveConfirmation)
        assertTrue(runCatching { NativeDrive.accepts(target, "https://accounts.google.com/") }
            .exceptionOrNull() is ProtectedMedia)
    }

    @Test fun publicViewerDeclaresMediaAndTheProbeConfirmsItsBytes() = runBlocking {
        val reply = MemoryReply("video/mp4", demo)
        var reads = 0
        val result = NativeDrive.read(viewer, { descriptor() }) { item ->
            NativeDrive.identify(item) { url, headers, allow ->
                reads++
                assertEquals(file, url)
                assertEquals(mapOf("Range" to "bytes=0-4095"), headers)
                assertTrue(allow(file))
                assertTrue(allow(finalUrl))
                reply
            }
        }
        assertEquals(1, reads)
        assertTrue(reply.closed)
        val doc = checkNotNull(result)
        val format = doc.getJSONArray("formats").items().single()
        assertEquals("Flower", doc.getString("title"))
        assertEquals(128L, format.getLong("filesize"))
        assertEquals("mp4", format.getString("ext"))
        assertFalse(format.has("http_headers"))
        assertEquals(file, Metadata.post(doc, viewer, false).streams.single().url)
    }

    @Test fun ordinaryDownloadLinksAndExplicitAudioWorkWithoutInventingAUrl() = runBlocking {
        val markup = """<a href="$file" download type="audio/mpeg">Listen</a>"""
        val data = checkNotNull(NativeDrive.read(viewer, { markup }) { info ->
            assertEquals(file, info.link.url)
            NativeProbe(NativeKind("mp3", true), 8192)
        })
        assertEquals("none", data.getJSONArray("formats").getJSONObject(0).getString("vcodec"))
        assertNotNull(NativeDrive.read(file, { error("A direct URL never requests a viewer") }) {
            NativeProbe(NativeKind("mp4", false), 1000)
        })
        assertNull(NativeDrive.read(viewer, { descriptor() }) { NativeProbe(NativeKind("mp3", true), 800) })
        assertNull(NativeDrive.read(viewer, { "<html><title>Only a preview</title></html>" }) {
            error("No public URL was provided")
        })
    }

    @Test fun aWarningStopsTheBinaryProbeWithoutSubmittingOrRetrying() = runBlocking {
        val reply = MemoryReply("text/html; charset=UTF-8", form.toByteArray())
        var calls = 0
        val error = runCatching {
            NativeDrive.read(viewer, { descriptor() }) { info ->
                NativeDrive.identify(info) { _, _, _ -> calls++; reply }
            }
        }.exceptionOrNull()
        assertTrue(error is NativeDriveConfirmation)
        assertEquals("Google Drive necesita tu confirmación en el navegador.", error?.message)
        assertTrue(reply.closed)
        assertEquals(1, calls)
        val gate = runCatching {
            NativeDrive.read(viewer, { form + descriptor() }) { error("Unexpected probe") }
        }.exceptionOrNull()
        assertTrue(gate is NativeDriveConfirmation)
    }

    @Test fun restrictionsAndMismatchedDocumentsCannotTriggerAFileProbe() = runBlocking {
        for (tag in listOf("""<form action="https://accounts.google.com/"></form>""",
            """<input type="password">""", """<h1>You need access</h1>""",
            """<video controlslist="nodownload"></video>""", """<script>{"canDownload":false}</script>""",
            """<script>{"downloadDisabled":true}</script>""")) {
            val thrown = runCatching {
                NativeDrive.read(viewer, { tag + descriptor() }) { error("No probe on a locked file") }
            }.exceptionOrNull()
            assertTrue(tag, thrown is ProtectedMedia)
        }
        val other = "unrelatedFile00000"
        for (html in listOf(descriptor(file.replace(id, other)), descriptor(declared = other),
            descriptor(mime = "application/zip"), descriptor("$file&confirm=demo"),
            descriptor("$file&resourcekey=demo"), descriptor().replace(viewer, viewer.replace(id, other)),
            descriptor(file.replace("drive.usercontent.google.com", "unrelated.invalid")),
            """<script>fetch("$file")</script>""")) {
            assertNull(NativeDrive.read(viewer, { html }) { error("A mismatched file was probed") })
        }
        val input = runCatching {
            NativeDrive.read("$viewer?resourcekey=demo", { error("Unexpected page") }) { error("Unexpected file") }
        }.exceptionOrNull()
        assertTrue(input is ProtectedMedia)
    }
}
