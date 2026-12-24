package org.snapseal.nativeapp

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class XReplayTest {
    private val post = checkNotNull(xPermalink("https://x.com/Original/status/786540"))
    private val origin = "https://delivery-01.pscp.tv/Transcoding/v1/hls/sample/"
    private val master = origin + "master_dynamic.m3u8?type=replay"
    private val leaf = origin + "720p/playlist.m3u8?type=replay"
    private val source = Source(master, emptyMap(), "m3u8_native")
    private fun row() = JSONObject().put("broadcast", "1example123").put("replay", master)
        .put("height", 720).put("width", 1280).put("seconds", 10)
    private val replay get() = XReplay.parse(row(), post, post)!!
    private fun top(path: String = leaf) =
        "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=580000,RESOLUTION=1280x720,CODECS=\"avc1.42001e,mp4a.40.2\"\n$path\n"
    private fun media(seconds: Int, ended: Boolean = true) =
        "#EXTM3U\n#EXT-X-TARGETDURATION:20\n#EXTINF:$seconds,\nclip.ts\n" +
            if (ended) "#EXT-X-ENDLIST\n" else ""

    @Test fun reusingThePlayerRequiresTheSameEvidenceAsExpansion() {
        fun observed(raw: JSONObject, url: String) =
            XReplay.parse(raw.put("renditions", org.json.JSONArray().put(url)), post, post)!!
        assertTrue(replay.samePlayer(observed(row(), leaf)))
        for (changed in listOf(row().put("broadcast", "2example123"), row().put("seconds", 11),
            row().put("width", 1920), row().put("height", 480),
            row().put("replay", master.replace("/sample/", "/different/"))))
            assertFalse(replay.samePlayer(XReplay.parse(changed, post, post)))
        val raw = row().put("width", 0).put("height", 0)
        val beforeFrame = observed(raw, leaf)
        assertFalse(replay.samePlayer(beforeFrame))
        assertTrue(beforeFrame.samePlayer(observed(raw, leaf)))
        assertFalse(beforeFrame.samePlayer(observed(raw, leaf.replace("720p", "480p"))))
    }

    @Test fun aReplayNeverUsesASignedUrlOrAnUnrelatedPost() {
        for (url in listOf(master.replace("replay", "live"), master.substringBefore('?'),
            master.replace(".pscp.tv", ".pscp.tv.invalid"), master.replace("/sample/", "/../"),
            master + "&token=test", master + "#fragment", master.replace("master", "playlist"),
            master.replace("https", "http"), master.replace("/v1/", "/%2fv1/")))
            assertNull(url, XReplay.parse(row().put("replay", url), post, post))
        assertNull(XReplay.parse(row(), null, post))
        assertNull(XReplay.parse(row(), post.copy(id = "999999"), post))
        assertNull(XReplay.parse(row(), post, post.copy(slot = 2)))
        assertNull(XReplay.parse(row().put("seconds", 0), post, post))
        assertNull(XReplay.parse(row().put("broadcast", "X"), post, post))
    }

    @Test fun verifyTheSelectedPlayerAgainstItsFinishedRendition() = runBlocking {
        val requests = mutableListOf<String>()
        val result = replay.expand(source) { url ->
            requests += url
            when (url) { master -> top(); leaf -> media(10); else -> error("unexpected URL") }
        }
        assertEquals(listOf(master, leaf), requests)
        assertEquals(720, result.single().getInt("height"))
        assertEquals(leaf, result.single().getString("url"))
    }

    @Test fun anUnrenderedFrameNeedsAnExactObservedRenditionAndMatchingDuration() = runBlocking {
        val raw = row().put("width", 0).put("height", 0)
        assertNull(XReplay.parse(raw, post, post))
        fun observed(value: String) = XReplay.parse(raw.put("renditions", org.json.JSONArray().put(value)), post, post)
        assertNull(observed(leaf + "&auth=none"))
        assertNull(observed(leaf.replace("delivery-01", "other")))
        val different = observed(leaf.replace("720p", "480p"))!!
        assertTrue(different.expand(source) { assertEquals(master, it); top() }.isEmpty())
        val player = observed(leaf)!!
        assertTrue(player.expand(source) { if (it == master) top() else media(18) }.isEmpty())
        val result = player.expand(source) { if (it == master) top() else media(10) }
        assertEquals(leaf, result.single().getString("url"))
    }

    @Test fun mismatchLiveAndUntrustedPlaylistsAreRejectedWithoutProbingOtherHosts() = runBlocking {
        for (manifest in listOf(top().replace("1280x720", "640x360"), top(leaf.replace("delivery-01", "other")),
            top(leaf.replace("replay", "live")), top("https://example.org/a.m3u8"))) {
            assertTrue(replay.expand(source) { url -> assertEquals(master, url); manifest }.isEmpty())
        }
        for (details in listOf(media(15), media(10, false)))
            assertTrue(replay.expand(source) { url -> if (url == master) top() else details }.isEmpty())
        assertTrue(replay.expand(source.copy(headers = mapOf("Referer" to post.url))) { error("unexpected") }.isEmpty())
    }

    @Test fun missingPlayerMetadataCanUseOnlyTheDeclaredXVideoPlaylist() = runBlocking {
        val root = "https://video.twimg.com/ext_tw_video/12345/pu/pl/"
        val masterUrl = root + "top.m3u8"
        val variant = root + "avc1/1280x720/test.m3u8"
        val source = Source(masterUrl, emptyMap(), "m3u8_native")
        for (live in listOf(false, true)) {
            val rows = xPlaylistWithDuration(source) {
                when (it.url) {
                    masterUrl -> parseNativeHls(top(variant), masterUrl)
                    variant -> parseNativeHls(media(10, !live), variant)
                    else -> error("unexpected")
                }.formats(emptyMap())
            }
            assertEquals(live, rows.single().optBoolean("is_live"))
            assertEquals(if (live) 0 else 10, rows.single().optInt("duration"))
        }
        for (unexpected in listOf("https://other.example.org/movie.m3u8", "$variant?token=aa", masterUrl)) {
            val rows = xPlaylistWithDuration(source) {
                assertEquals(masterUrl, it.url)
                parseNativeHls(top(unexpected), masterUrl).formats(emptyMap())
            }
            assertEquals(0, rows.single().optInt("duration"))
        }
    }
}
