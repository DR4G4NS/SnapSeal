package org.snapseal.nativeapp

import java.net.URI
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NativePeerTest {
    private val host = "framatube.org"
    private val id = "12345678-1234-4321-1234-0123456789ab"
    private val short = "AbCdEf1234567890abCdEf"
    private val url = "https://$host/videos/watch/$id"
    private val full = "https://cdn.example.org/bloom-720.mp4"
    private val low = "https://cdn.example.org/bloom-480.mp4"
    private val hls = "https://cdn.example.org/index.m3u8"

    private fun record(vararg files: JSONObject) = JSONObject().put("name", "Flor")
        .put("uuid", id).put("shortUUID", short).put("previewPath", "/images/flower.jpg")
        .put("downloadEnabled", true).put("privacy", JSONObject().put("id", 1))
        .put("files", JSONArray(files.toList()))
    private fun file(address: String, quality: Int = 720) = JSONObject()
        .put("fileUrl", address).put("resolution", JSONObject().put("id", quality))
        .put("size", 123456).put("hasVideo", true).put("hasAudio", true)
    private fun playlist(vararg files: JSONObject) = JSONObject().put("playlistUrl", hls)
        .put("files", JSONArray(files.toList()))

    @Test fun watchShortAndFrameLinksAllKeepTheVideoIdentity() = runBlocking {
        for ((link, key) in listOf(url to id, "https://$host/videos/embed/$id" to id,
            "https://$host/w/$short" to short, "https://$host/videos/watch/$short" to short)) {
            assertEquals("https://$host/videos/watch/$key", checkNotNull(embedTarget(link)).url)
            var count = 0
            val result = NativeProviders.publicFiles(link) { api, _, _, accepts ->
                count++
                assertEquals("https://$host/api/v1/videos/$key", api)
                assertTrue(accepts(api))
                assertFalse(accepts(api.replace(key, "other")))
                assertFalse(accepts(api.replace(host, "other.invalid")))
                assertFalse(accepts("https://$host/login"))
                record(file(full)).toString()
            }
            assertEquals(1, count)
            assertEquals("https://$host/images/flower.jpg", result?.text("thumbnail"))
            assertEquals("Flor", result?.text("title"))
        }
    }

    @Test fun profilesAndUnlistedThirdPartyFramesAreNotVideoCommands() = runBlocking {
        val other = "https://videos.example.org/videos/watch/$id"
        assertNull(embedTarget(other))
        val explicit = NativeProviders.publicFiles(other) { api, _, _, _ ->
            assertEquals("https://videos.example.org/api/v1/videos/$id", api)
            record(file(full)).toString()
        }
        assertNotNull(explicit)
        for (bad in listOf("https://$host/a/author", "https://$host/c/creator",
            "https://$host/w/short", "https://other.invalid/w/$short",
            "https://other.invalid/videos/watch/abcdefghijklmnopqrstuvwxyz0123456789",
            "$url?access_key=private", "https://$host:444/w/$short", "http://$host/videos/watch/$id")) {
            assertNull(bad, NativeProviders.publicFiles(bad) { _, _, _, _ -> error("Unexpected request") })
        }
        assertTrue(NativeProviders.skipGeneric(URI("https://$host/a/author")))
        assertTrue(NativeProviders.skipGeneric(URI("https://joinpeertube.org/browse")))
    }

    @Test fun progressiveFilesAvoidAManifestFetchAndPreserveTheirSelectorsOnRefresh() = runBlocking {
        suspend fun resolve(first: String): Media {
            val second = if (first == full) low else full
            fun item(address: String) = file(address, if (address == low) 480 else 720)
            val data = record(item(first)).put("streamingPlaylists", JSONArray().put(playlist(item(second), item(first))))
            val source = requireNotNull(NativeProviders.peer(host, id, data))
            assertEquals(2, source.getJSONArray("formats").length())
            assertTrue(source.getJSONArray("formats").items().all { it.text("protocol") == "https" })
            return checkNotNull(NativeResolver(false, false).normalize(url, source, "native-public", 0))
        }
        val before = resolve(full)
        val after = resolve(low)
        assertEquals(before.nativeStreams.keys, after.nativeStreams.keys)
        val hd = before.formats.single { it.label.startsWith("720p") }.forClip(before.clip)
        val plan = checkNotNull(after.nativePlan(hd, false))
        assertEquals(full, plan.primary.source.url)
        assertEquals(123456L, plan.primary.size)
    }

    @Test fun explicitDownloadOnlyFileAndUnambiguousHlsFallbackAreSupported() {
        val downloadable = file(full).apply {
            remove("fileUrl")
            put("fileDownloadUrl", full)
        }
        val direct = requireNotNull(NativeProviders.peer(host, id, record(downloadable)))
        assertEquals(full, direct.getJSONArray("formats").items().single().text("url"))
        val master = record().put("streamingPlaylists", JSONArray().put(playlist()))
        val result = requireNotNull(NativeProviders.peer(host, id, master)).getJSONArray("formats").items().single()
        assertEquals("m3u8_native", result.text("protocol"))
        assertEquals(hls, result.text("url"))
        master.getJSONArray("streamingPlaylists").put(playlist().put("playlistUrl", "https://cdn.example.org/different.m3u8"))
        assertNull(NativeProviders.peer(host, id, master))
    }

    @Test fun absentPermissionRestrictionAndOtherIdentitiesStopResolution() {
        assertNull(NativeProviders.peer(host, "other", record(file(full))))
        assertNull(NativeProviders.peer(host, id, record(file(full)).put("isLive", true)))
        for (denied in listOf(record(file(full)).put("downloadEnabled", false),
            record(file(full)).put("blacklisted", true),
            record(file(full)).put("privacy", JSONObject().put("id", 3)),
            record(file(full)).put("streamingPlaylists", JSONArray().put(playlist().put("has_drm", true))),
            record(file(full).put("downloadEnabled", false)))) {
            assertThrows(ProtectedMedia::class.java) { NativeProviders.peer(host, id, denied) }
        }
        for (address in listOf("http://other.invalid/clip.mp4", "https://example.org/private/movie.mp4",
            "$full?access_key=hidden", "https://example.org/download.apk", "https://localhost/clip.mp4")) {
            assertNull(address, NativeProviders.peer(host, id, record(file(address))))
        }
    }
}
