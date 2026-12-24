package org.snapseal.nativeapp

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.snapseal.nativeapp.NativeYouTube.Purpose

class NativeYouTubePreviewTest {
    private val id = NativeYouTubeDocumentSamples.ID
    private val page = NativeYouTubeDocumentSamples.WATCH

    private fun audio(size: Long, rate: Long = 128_000, type: String = "mp4") = JSONObject()
        .put("mimeType", "audio/$type").put("averageBitrate", rate).put("contentLength", size.toString())

    private fun video(height: Int, size: Long, type: String = "mp4") = JSONObject()
        .put("mimeType", "video/$type").put("height", height).put("contentLength", size.toString())

    private fun table(vararg descriptors: JSONObject) =
        JSONObject().put("adaptiveFormats", JSONArray().apply { for (row in descriptors) put(row) })

    private fun response(streams: JSONObject, duration: Long = 15) = JSONObject()
        .put("videoDetails", JSONObject().put("videoId", id).put("lengthSeconds", duration.toString()))
        .put("playabilityStatus", JSONObject().put("status", "OK")).put("streamingData", streams)

    private suspend fun preview(
        payload: JSONObject, purpose: Purpose = Purpose.PLAYBACK, onPreview: (YouTubePreview) -> Unit
    ): JSONObject? {
        var requests = 0
        val result = NativeYouTube.read(page, true, purpose, onPreview) { url, _, headers, _ ->
            assertEquals(page, url)
            assertEquals("Strict", headers["YouTube-Restrict"])
            requests++
            "<script>var ytInitialPlayerResponse = $payload;</script>"
        }
        assertEquals(1, requests)
        return result
    }

    @Test fun absentLinksStillYieldOneNumericPreviewAndNoSource() = runBlocking {
        val audio = audio(235_000).put("approxDurationMs", 15100)
        val stream = table(audio, video(720, 400_000), video(360, 190_000))
            .put("serverAbrStreamingUrl", "https://example.org/sample")
        val hints = mutableListOf<YouTubePreview>()
        assertNull(preview(response(stream)) { hints.add(it) })
        assertEquals(YouTubePreview(235_000, 600_000, mapOf(360 to 425_000L, 720 to 635_000L)), hints.single())
    }

    @Test fun averageRateThenNominalRateThenMissingAreHandledWithoutOverflow() {
        val sound = audio(0, 120_000).put("bitrate", 180_000)
        val exactDuration = video(360, 0).put("bitrate", 800_000).put("approxDurationMs", "12500")
        val fallback = video(720, 0).put("bitrate", 1_200_000)
        val invalid = video(480, 0).put("bitrate", Long.MAX_VALUE).put("contentLength", Long.MAX_VALUE)
        val streams = table(sound, exactDuration, fallback, invalid, video(-1, 15), video(1080, 0))
        assertEquals(YouTubePreview(150_000, 400_000, mapOf(360 to 1_400_000L, 720 to 1_650_000L)),
            youtubePreview(streams, 10))
        assertNull(youtubePreview(table(invalid, video(720, 900)), Long.MAX_VALUE))
        assertNull(youtubePreview(table(audio(0, Long.MAX_VALUE)), Long.MAX_VALUE))
    }

    @Test fun muxedTracksCountOnceAndSeparateTracksNeedKnownAudioBytes() {
        val muxed = video(360, 920_000).put("audioChannels", 2)
        val separate = video(360, 300_000)
        val missingAudio = table(separate, video(720, 3_000_000)).put("formats", JSONArray().put(muxed))
        assertEquals(YouTubePreview(0, 600_000, mapOf(360 to 920_000L)), youtubePreview(missingAudio, 15))
        assertNull(youtubePreview(table(separate), 15))
        val streams = table(audio(120_000), separate).put("formats", JSONArray().put(muxed))
        assertEquals(920_000L, youtubePreview(streams, 15)?.videoBytes?.get(360))
    }

    @Test fun m4aFastAndPerContainerAudioFollowPickerPrecedence() {
        val streams = table(audio(256_000, 256_000), audio(128_000), audio(200_000, 200_000, "webm"),
            video(720, 710_000, "webm"), video(720, 700_000), video(1080, 910_000, "webm"))
        assertEquals(YouTubePreview(128_000, 320_000, mapOf(720 to 956_000L, 1080 to 1_110_000L)),
            youtubePreview(streams, 8))
    }

    @Test fun unknownDurationUsesAudioMillisecondsOnlyWhenAvailable() {
        assertEquals(YouTubePreview(16_000, 40_800, emptyMap()),
            youtubePreview(table(audio(16_000).put("approxDurationMs", "1020")), 0))
        assertEquals(YouTubePreview(16_000, 0, emptyMap()), youtubePreview(table(audio(16_000)), 0))
        assertNull(youtubePreview(table(audio(0)), 0))
    }

    @Test fun liveUnrelatedProtectedAndRestrictedPayloadsNeverNotify() = runBlocking {
        fun basic() = response(table(audio(10), video(720, 80)))
        val mixed = table(audio(10), video(720, 80), video(1080, 150).put("drmFamilies", JSONArray().put("test")))
        val cases = listOf(
            basic().apply { getJSONObject("videoDetails").put("isLive", true) },
            basic().apply { getJSONObject("videoDetails").put("isLiveContent", true) },
            basic().apply { getJSONObject("videoDetails").put("isPrivate", true) },
            basic().apply { getJSONObject("videoDetails").put("videoId", "22222222222") },
            basic().apply { remove("playabilityStatus") },
            basic().apply { getJSONObject("playabilityStatus").put("status", "LOGIN_REQUIRED") },
            basic().put("microformat", JSONObject().put("playerMicroformatRenderer", JSONObject().put("isFamilySafe", false))),
            basic().put("hasDrm", true), response(mixed))
        val hints = mutableListOf<YouTubePreview>()
        for (payload in cases) {
            val failure = runCatching { preview(payload) { hints.add(it) } }.exceptionOrNull()
            assertTrue(failure == null || failure is YouTubeAccessDenied || failure is ProtectedMedia)
        }
        preview(basic(), Purpose.CHECK_ACCESS) { hints.add(it) }
        preview(basic(), Purpose.DETAILS) { hints.add(it) }
        assertTrue(hints.isEmpty())
    }

    @Test fun previewDoesNotChangeAPublicDirectOffer() = runBlocking {
        val path = "https://file.googlevideo.com/movie.mp4?version=1%20a"
        val media = video(360, 420_000).put("audioChannels", 2).put("itag", 18).put("url", path)
        val streams = JSONObject().put("formats", JSONArray().put(media))
        val hints = mutableListOf<YouTubePreview>()
        val result = preview(response(streams)) { hints.add(it) }!!
        assertEquals(420_000L, hints.single().videoBytes[360])
        val offer = result.getJSONArray("formats").getJSONObject(0)
        assertEquals(path, offer.text("url"))
        assertEquals("18", offer.text("format_id"))
    }
}
