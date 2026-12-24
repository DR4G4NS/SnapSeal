package org.snapseal.nativeapp

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.snapseal.nativeapp.NativeYouTube.Purpose

class NativeYouTubeOfficialPlayerTest {
    private val id = NativeYouTubeDocumentSamples.ID
    private val page = NativeYouTubeDocumentSamples.WATCH
    private val track get() = JSONObject().put("itag", 18).put("mimeType", "video/mp4")
        .put("height", 360).put("contentLength", "123456")

    private fun player(
        row: JSONObject? = track, status: String = "OK", details: JSONObject = JSONObject()
    ): String {
        val data = JSONObject().put("playabilityStatus", JSONObject().put("status", status))
            .put("videoDetails", details.put("videoId", id).put("title", "Vídeo").put("lengthSeconds", "60"))
            .put("streamingData", JSONObject().put("formats", if (row == null) JSONArray() else JSONArray().put(row))
                .put("serverAbrStreamingUrl", "https://media.googlevideo.com/service"))
        return "<script>var ytInitialPlayerResponse=$data;</script>"
    }

    private fun select(html: String, purpose: Purpose = Purpose.SELECTOR) =
        NativeYouTube.parseDocument(checkNotNull(NativeYouTube.page(page)), html.reader(), false, purpose)

    @Test fun validatedDescriptorsExposeOneCanonicalPlayerAndNoTransfer() = runBlocking {
        val short = "https://www.youtube.com/shorts/$id"
        val embedded = "https://www.youtube-nocookie.com/embed/$id"
        for ((uri, expected) in listOf("https://youtu.be/$id?feature=share" to page, short to short, embedded to embedded)) {
            var calls = 0
            val sizes = mutableListOf<YouTubePreview>()
            val response = runCatching {
                NativeYouTube.read(uri, false, Purpose.SELECTOR, { sizes.add(it) }) { url, _, _, _ ->
                    calls++
                    assertEquals(expected, url)
                    player()
                }
            }.exceptionOrNull()
            assertEquals(1, calls)
            assertEquals(123456L, sizes.single().videoBytes[360])
            assertEquals(listOf(expected), (response as? PublicPlayers)?.links)
        }
        assertNull(select(player(), Purpose.PLAYBACK))
        assertNull(select(player(), Purpose.CHECK_ACCESS))
        assertEquals(0, select(player(), Purpose.DETAILS)!!.getJSONArray("formats").length())
    }

    @Test fun unavailableUnrelatedOrMalformedDataCannotAdvertiseAPlayer() {
        val upcoming = JSONObject().put("isUpcoming", true)
        for (html in listOf(
            player(null), player(track.put("itag", -1)), player(track.put("mimeType", "text/plain")),
            player(track.put("height", 0)), player(track.put("itag", "18.3")),
            player(status = "UNPLAYABLE"), player(status = "LIVE_STREAM_OFFLINE"),
            player().replace(id, "22222222222"), player(details = upcoming),
            player(track.put("url", "https://media.googlevideo.com/teaser.mp4"), details = upcoming)
        )) assertNull(select(html))
    }

    @Test fun accessDenialDrmAndRealFilesTakePriorityOverThePlayer() {
        assertThrows(YouTubeAccessDenied::class.java) { select(player(status = "LOGIN_REQUIRED")) }
        assertThrows(ProtectedMedia::class.java) { select(player(track.put("hasDrm", true))) }
        assertThrows(ProtectedMedia::class.java) { select(player(details = JSONObject().put("drmInfo", JSONObject()))) }
        val file = "https://media.googlevideo.com/video.mp4"
        val data = checkNotNull(select(player(track.put("url", file))))
        assertEquals(file, data.getJSONArray("formats").items().single().text("url"))
    }
}
