package org.snapseal.nativeapp

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NativeYouTubeRelatedTest {
    private val current = "abcdefghijk"
    private val url = "https://www.youtube.com/watch?v=$current"
    private fun id(i: Int) = "test" + i.toString().padStart(7, '0')
    private fun node(key: String, value: Any) = JSONObject().put(key, value)
    private fun video(i: Int, kind: String = "compactVideoRenderer", edit: JSONObject.() -> Unit = {}) =
        node(kind, node("videoId", id(i)).put("title", node("simpleText", "Video $i")).apply(edit))

    private fun group(name: String, videos: JSONArray) = node("itemSectionRenderer",
        node("sectionIdentifier", name).put("contents", videos))

    private fun desktop(rows: JSONArray) = node("contents", node("twoColumnWatchNextResults",
        node("secondaryResults", node("secondaryResults", node("results", rows)))))

    private fun mobile(rows: JSONArray) = node("contents", node("singleColumnWatchNextResults",
        node("results", node("results", node("contents", rows)))))

    private fun html(data: JSONObject): String {
        val player = node("videoDetails", node("videoId", current).put("title", "Sample"))
            .put("playabilityStatus", node("status", "OK"))
        return """<script>var ytInitialPlayerResponse=$player;</script><script>var ytInitialData=$data;</script>"""
    }

    @Test fun mobileKeepsOnlyTheRelatedItemsSectionAndSkipsSiblingCommands() {
        val videos = JSONArray().put(video(1, "videoWithContextRenderer") {
            remove("title")
            put("headline", node("runs", JSONArray().put(node("text", "Móvil"))))
            put("lengthText", node("simpleText", "2:15"))
            put("shortBylineText", node("simpleText", "Canal"))
        }).put(node("richItemRenderer", node("content", video(2, "videoRenderer"))))
            .put(node("continuationItemRenderer", node("continuationEndpoint", video(3))))
        val rows = JSONArray().put(video(4)).put(group("comment-item-section", JSONArray().put(video(5))))
            .put(group("", JSONArray().put(video(6)))).put(group("related-items", videos))
            .put(group("playlist", JSONArray().put(video(7))))
        val output = NativeYouTube.inspect(url, html(mobile(rows)))!!.getJSONArray("related_videos").items()
        assertEquals(listOf(id(1), id(2)), output.map { it.text("id") })
        assertEquals("Móvil", output.first().text("title"))
        assertEquals("Canal", output.first().text("channel"))
        assertEquals(135, output.first().getInt("duration"))
    }

    @Test fun oneWatchPageSuppliesMoreThanThirtyCardsWithoutCallingAnyCursor() = runBlocking {
        val rows = JSONArray().put(node("compactAutoplayRenderer", node("contents", JSONArray().put(video(0)))))
        val videos = JSONArray()
        repeat(60) { videos.put(video(it)) }
        videos.put(node("continuationItemRenderer", node("continuationEndpoint",
            node("continuationCommand", node("token", "cursor").put("request", "CONTINUATION_REQUEST_TYPE_WATCH_NEXT")))))
        rows.put(group("related-items", videos))
        var requests = 0
        val result = NativeYouTube.read(url, false) { address, _, _, _ ->
            requests++
            assertEquals(url, address)
            html(desktop(rows))
        }!!
        assertEquals(1, requests)
        assertEquals(List(60, ::id), result.getJSONArray("related_videos").items().map { it.text("id") })
    }

    @Test fun capsTheWatchPageAndDoesNotReadUnrelatedNestedVideoNodes() {
        val hidden = JSONArray().put(group("comment-item-section", JSONArray().put(video(200))))
            .put(node("shelfRenderer", node("contents", JSONArray().put(video(201)))))
            .put(node("adSlotRenderer", video(202))).put(node("menuRenderer", video(203)))
            .put(video(204, "playlistVideoRenderer"))
        repeat(180) { hidden.put(video(it)) }
        val related = youtubeRelated(desktop(hidden), current, false)
        assertEquals(List(120, ::id), related.items().map { it.text("id") })
    }

    @Test fun restrictedModeRejectsExplicitlyUnsafeVideosAndInconsistentIdentities() {
        val items = JSONArray().put(video(1) { put("isFamilySafe", false) })
            .put(video(2) { put("isPrivate", true) }).put(video(3) { put("isPlayable", false) })
            .put(video(4) { put("videoId", current) })
            .put(video(5) { put("navigationEndpoint", node("watchEndpoint", node("videoId", id(6)))) })
            .put(video(6) { put("videoId", "malformed") }).put(video(7)).put(video(7))
        assertEquals(listOf(id(1), id(7)), youtubeRelated(desktop(items), current, false).items().map { it.text("id") })
        assertEquals(listOf(id(7)), youtubeRelated(desktop(items), current, true).items().map { it.text("id") })
        val other = desktop(items).put("currentVideoEndpoint", node("watchEndpoint", node("videoId", id(9))))
        assertEquals(0, NativeYouTube.inspect(url, html(other))!!.getJSONArray("related_videos").length())
    }

    @Test fun liveBadgesAndOwnerSurviveTheMetadataConversion() {
        val owner = "UCabcdefghijklmnopqrstuv"
        val items = JSONArray().put(video(1) {
            put("badges", JSONArray().put(node("metadataBadgeRenderer", node("style", "BADGE_STYLE_TYPE_LIVE_NOW"))))
            put("shortBylineText", node("runs", JSONArray().put(node("text", "Canal")
                .put("navigationEndpoint", node("browseEndpoint", node("browseId", owner))))))
            put("channelThumbnail", node("thumbnails", JSONArray().put(node("url", "https://yt3.ggpht.com/avatar"))))
            put("thumbnail", node("thumbnails", JSONArray().put(node("url", "https://example.org/not-youtube"))))
        })
        val output = NativeYouTube.inspect(url, html(desktop(items)))!!
            .put("url", "https://cdn.example/video.mp4").put("ext", "mp4")
        val clip = Metadata.read(output, url, false).related.single()
        assertTrue(clip.live)
        assertEquals("https://www.youtube.com/channel/$owner", clip.channelUrl)
        assertEquals("https://yt3.ggpht.com/avatar", clip.avatar)
        assertEquals("", clip.cover)
    }
}
