package org.snapseal.nativeapp

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class MediaTest {
    private val url = "https://video.example/watch?v=4"
    private val split = JSONObject("""
        {
          "title": "Clip", "duration": 50,
          "formats": [
            {"format_id":"video", "url":"https://cdn.example/v", "vcodec":"h264",
             "acodec":"none", "ext":"mp4", "height":1080, "filesize":200000},
            {"format_id":"audio", "url":"https://cdn.example/a", "vcodec":"none",
             "acodec":"aac", "ext":"m4a", "abr":128, "filesize":20000},
            {"format_id":"combo", "url":"https://cdn.example/c", "vcodec":"h264",
             "acodec":"aac", "ext":"mp4", "height":360, "filesize":50000},
            {"format_id":"secure", "url":"https://cdn.example/d", "vcodec":"h264",
             "acodec":"aac", "ext":"mp4", "height":2160, "has_drm":true},
            {"format_id":"story", "url":"https://cdn.example/s", "protocol":"mhtml"}
          ]
        }
    """)

    @Test fun extractsLinksFromSharedTextWithoutCredentials() {
        assertEquals(url, linkIn("Mira esto ($url)."))
        assertNull(linkIn("file:///sdcard/Download/private"))
        assertNull(linkIn("https://user:pass@host.example/video"))
        assertNull(linkIn("http://example.org/test"))
        assertNull(linkIn("javascript:alert(1)"))
        assertNull(linkIn("https:///no-host"))
        assertEquals("https://a.example/a_(b)", linkIn("https://a.example/a_(b)"))
    }

    @Test fun cleansTitlesAndDurations() {
        assertEquals("a b c", fileTitle("../a\\b/:c"))
        assertEquals("SnapSeal", fileTitle(".."))
        assertTrue(fileTitle("🌻".repeat(80)).toByteArray().size <= 212)
        assertEquals("1:02:03", durationText(3723))
        assertEquals("0:07", durationText(7))
        assertEquals("1.0 MB", bytesText(1048576))
    }

    @Test fun splitTracksAndAudioTranscode() {
        val media = Metadata.read(split, url, true)
        assertEquals(listOf("video+audio", "combo", "audio", "bestaudio/best"), media.formats.map { it.selector })
        assertEquals(220000L, media.formats.first().bytes)
        assertEquals(1200000L, media.formats.last().bytes)
        assertTrue(media.formats.last().mp3)
        assertEquals("https://cdn.example/c", media.streams.single().url)
    }

    @Test fun disablesMuxAndConversionWhenUnavailable() {
        val media = Metadata.read(split, url, false)
        assertEquals(listOf("combo", "audio"), media.formats.map { it.selector })
    }

    @Test fun supportsDirectAndAudioOnlySources() {
        val row = JSONObject().put("url", url).put("ext", "mp3")
        val item = Metadata.read(row, url, true)
        assertTrue(item.formats.single().audio)
        assertFalse(item.formats.single().mp3)
        val video = Metadata.read(row.put("ext", "mp4"), url, true)
        assertFalse(video.formats.first().audio)
    }

    @Test fun skipsRestrictedFormatsAndLiveBroadcasts() {
        val one = JSONObject().put("url", url).put("has_drm", true)
        assertThrows(IllegalStateException::class.java) { Metadata.read(one, url, true) }
        assertThrows(IllegalStateException::class.java) { Metadata.read(split.put("is_live", true), url, true) }
    }

    @Test fun deduplicatesResultsAndPreservesCoverQuery() {
        val cover = "https://i.example/hq.jpg?x=123==&y=abc"
        val entry = JSONObject("""{"title":"Example","url":"$url","thumbnails":[{"width":720,"url":"$cover"}]}""")
        val list = Metadata.results(JSONObject("""{"entries":[$entry,null,$entry,{"url":"file:///a"}]}"""))
        assertEquals(cover, list.single().cover)
    }

    @Test fun oneHostCannotMakeAnotherRowWithCredentialsOrAnInstallerValid() {
        val good = "https://cdn.example/scene.mp4?part=1&quality=high"
        val bad = listOf("https://user@cdn.example/scene.mp4", "https://cdn.example:0/scene.mp4",
            "https://cdn.example/scene.mp4?foo=123&password=private", "https://cdn.example/scene.mp4#id_token=private",
            "https://cdn.example/scene.mp4?api_key%3Dprivate", "https://cdn.example/movie%2eapk",
            "https://cdn.example/scene.mp4 extra", "https://cdn.example/scene.mp4\nhttps://cdn.example/other.mp4",
            "https://cdn.local/scene.mp4", "https://127.0.0.1/scene.mp4")
        val doc = JSONObject()
        val rows = org.json.JSONArray()
        for ((i, input) in (listOf(good) + bad).withIndex()) {
            rows.put(JSONObject().put("format_id", "q$i").put("height", (i + 1) * 100)
                .put("url", input).put("ext", "mp4").put("protocol", "https"))
        }
        val item = Metadata.read(doc.put("formats", rows), url, true)
        assertEquals(good, item.streams.single().url)
        assertEquals(listOf("q0"), item.nativeStreams.keys.toList())
        assertEquals(1, item.variants.size)
        assertSame(item.streams.single(), item.nativeStreams.values.single().source)
        assertEquals(good, item.nativePlan(item.formats.first(), true)?.primary?.source?.url)
    }

    @Test fun repeatedIdsCannotChangeTheChosenRendition() {
        val rows = split.getJSONArray("formats")
        rows.put(JSONObject(rows.getJSONObject(0).toString()).put("height", 144)
            .put("url", "https://cdn.example/other"))
        val media = Metadata.read(split, url, true)
        assertEquals(listOf("combo"), media.formats.filterNot { it.audio }.map { it.selector })
        assertEquals(listOf("combo"), media.variants.map { it.videoId })
        assertFalse("video" in media.nativeStreams)
        assertEquals(media.streams.first(), media.nativeStreams.getValue("combo").source)
    }

    @Test fun repeatedIdenticalRowsKeepOneSource() {
        val rows = split.getJSONArray("formats")
        rows.put(JSONObject(rows.getJSONObject(0).toString()))
        rows.put(rows.getJSONObject(1))
        val media = Metadata.read(split, url, true)
        assertEquals(listOf("video+audio", "combo"), media.formats.filterNot { it.audio }.map { it.selector })
        assertEquals(3, media.nativeStreams.size)
        assertEquals(media.variants.first().streams, listOf("video", "audio").map { media.nativeStreams.getValue(it).source })
    }

    @Test fun manifestScopesAreLowercaseFixedWidthAndAnchored() {
        val key = "01a34567" + "89abcde0"
        val scoped = "ssm.$key.dash-v2"
        assertEquals(key, manifestScope(scoped))
        assertEquals("dash-v2", originalTrackId(scoped))
        for (bad in listOf(scoped.uppercase(), "ssm.${key.uppercase()}.dash-v2", "x$scoped",
            "ssm.0$key.dash-v2", "ssm.$key", "ssm.${key.drop(1)}.dash-v2", "ssm.${key}xvideo")) {
            assertNull(manifestScope(bad))
            assertEquals(bad, originalTrackId(bad))
        }
    }

    @Test fun reloadsTransfersWithoutStartingBackgroundWork() {
        val job = Transfer(UUID.randomUUID().toString(), "A", url, Format("Audio","140",true),
            stage = Stage.RUNNING)
        assertEquals(job.copy(stage = Stage.PAUSED), Transfer.decode(job.encode()))
        val done = job.copy(stage = Stage.DONE, uri = "content://downloads/1", url = "")
        assertEquals(done, Transfer.decode(done.encode()))
    }
}
