package org.snapseal.nativeapp

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

internal fun feedObject(vararg values: Pair<String, Any>) = JSONObject().apply {
    for ((name, value) in values) put(name, value)
}
internal fun feedArray(vararg rows: JSONObject) = JSONArray().apply { for (row in rows) put(row) }
internal fun feedHtml(initial: JSONObject) =
    """<script>var setup = {"INNERTUBE_CLIENT_VERSION":"2.2026.0"};</script>
        <script>window["ytInitialData"] = $initial;</script>"""
internal fun feedCommand(name: String, next: Boolean = false): JSONObject {
    val action = if (next) "next" else "browse"
    val type = if (next) "WATCH_NEXT" else "BROWSE"
    return feedObject("commandMetadata" to feedObject("webCommandMetadata" to
        feedObject("apiUrl" to "/youtubei/v1/$action")),
        "continuationCommand" to feedObject("token" to name, "request" to "CONTINUATION_REQUEST_TYPE_$type"))
}
internal fun feedCursor(name: String, next: Boolean = false) =
    feedObject("continuationItemRenderer" to feedObject("continuationEndpoint" to feedCommand(name, next)))
internal fun feedBatch(target: String, rows: JSONArray) =
    feedObject("appendContinuationItemsAction" to feedObject("targetId" to target, "continuationItems" to rows))

class NativeChannelTest {
    private val channel = "$YT_WEB/@sample"
    private val owner = "UC0123456789012345678901"
    private val playlist = "$YT_WEB/playlist?list=PLsample"
    private val first = "aaaaaaa1111"
    private val second = "bbbbbbb2222"
    private val third = "ccccccc3333"
    private val fourth = "ddddddd4444"

    private fun tab(type: String, content: JSONObject, safe: Boolean = true): JSONObject {
        val selected = feedObject("selected" to true, "content" to content,
            "endpoint" to feedObject("commandMetadata" to feedObject("webCommandMetadata" to
                feedObject("url" to "/@sample/$type"))))
        return feedObject("contents" to feedObject("twoColumnBrowseResultsRenderer" to
            feedObject("tabs" to feedArray(feedObject("tabRenderer" to selected)))),
            "metadata" to feedObject("channelMetadataRenderer" to feedObject(
                "title" to "Canal", "description" to "Información", "externalId" to owner, "isFamilySafe" to safe),
                "playlistMetadataRenderer" to feedObject("title" to "Lista", "description" to "Contenido")))
    }

    private fun grid(items: JSONArray) = feedObject("richGridRenderer" to
        feedObject("targetId" to "the-grid", "contents" to items))

    private fun classic(id: String) = feedObject("videoRenderer" to
        feedObject("videoId" to id, "title" to feedObject("simpleText" to id),
            "lengthText" to feedObject("simpleText" to "1:02:03"), "viewCountText" to "1,2 mil vistas"))

    private fun lockup(id: String, kind: String = "VIDEO", list: String = ""): JSONObject {
        val label = if (kind == "PLAYLIST") "42 vídeos" else "1:23"
        val badge = feedObject("thumbnailBadgeViewModel" to feedObject("text" to label))
        val bottom = feedObject("thumbnailBottomOverlayViewModel" to feedObject("badges" to feedArray(badge)))
        val pic = feedObject("image" to feedObject("sources" to feedArray(
            feedObject("url" to "https://i.ytimg.com/vi/$id/test.jpg"))), "overlays" to feedArray(bottom))
        val model = feedObject("contentId" to id, "contentType" to "LOCKUP_CONTENT_TYPE_$kind",
            "metadata" to feedObject("lockupMetadataViewModel" to feedObject("title" to feedObject("content" to id))),
            "contentImage" to feedObject("thumbnailViewModel" to pic))
        if (list.isNotBlank()) {
            val endpoint = feedObject("watchEndpoint" to feedObject("videoId" to id, "playlistId" to list))
            val command = feedObject("onTap" to feedObject("innertubeCommand" to endpoint))
            model.put("rendererContext", feedObject("commandContext" to command))
        }
        return feedObject("lockupViewModel" to model)
    }

    private fun section(id: String, rows: JSONArray) =
        feedObject("itemSectionRenderer" to feedObject("targetId" to id, "contents" to rows))

    @Test fun routesValidateEntrypointsAndRemoveReferrals() {
        assertEquals("$channel/videos", NativeChannelRoute.resolve("$channel?feature=shared")?.page)
        assertEquals(playlist, NativeChannelRoute.resolve(
            "https://music.youtube.com/watch?v=$first&list=PLsample&index=4")?.page)
        assertEquals("$YT_WEB/channel/$owner/streams",
            NativeChannelRoute.resolve("$YT_WEB/channel/$owner/streams/")?.page)
        assertEquals("$YT_WEB/@caf%C3%A9/shorts", NativeChannelRoute.resolve("$YT_WEB/@café/shorts")?.page)
        for (url in listOf("https://www.youtube.com.example/@sample", "http://www.youtube.com/@test",
            "https://u@youtube.com/@test", "$channel/other", "$channel/%2Fvideos", "$YT_WEB/@../videos",
            "$YT_WEB/playlist?list=PLsample&list=PLother", "$playlist&api_key=bad", "$YT_WEB/feed/home"))
            assertNull(url, NativeChannelRoute.resolve(url))
    }

    @Test fun selectionFiltersOutOtherTabsAndRestrictedChannels() = runBlocking {
        val body = grid(feedArray(classic(first)))
        for ((type, safe) in listOf("featured" to true, "videos" to false)) {
            val result = NativeChannel.load(channel, 1, 12, "en", true) { _, headers, payload ->
                assertEquals("Strict", headers["YouTube-Restrict"])
                assertNull(payload)
                feedHtml(tab(type, body, safe))
            }
            assertNull(result)
        }
        val mismatch = NativeChannel.load("$YT_WEB/channel/UC1111111111111111111111/videos",
            1, 12, "en", false) { _, _, _ -> feedHtml(tab("videos", body)) }
        assertNull(mismatch)
    }

    @Test fun pagesReuseOnlyUnconsumedCardsAndKeepRequestPolicy() = runBlocking {
        val visited = mutableListOf<String>()
        val firstPage = grid(feedArray(classic(first), lockup(second), lockup("PLsample", "PLAYLIST"),
            feedObject("adSlotRenderer" to classic(fourth)), feedCursor("page-two")))
        val fetch: NativeFeedFetch = { target, headers, payload ->
            assertEquals("Strict", headers["YouTube-Restrict"])
            assertEquals("pt", headers["Accept-Language"])
            assertFalse(headers.keys.any { it in setOf("Authorization", "Cookie") })
            visited.add(target)
            if (payload == null) {
                assertEquals("$channel/videos", target)
                feedHtml(tab("videos", firstPage))
            } else {
                assertEquals("$YT_WEB/youtubei/v1/browse?prettyPrint=false", target)
                assertEquals("page-two", payload.text("continuation"))
                assertEquals("pt", payload.ytAt("context", "client")?.text("hl"))
                feedObject("onResponseReceivedActions" to feedArray(
                    feedBatch("related", feedArray(classic(fourth))),
                    feedBatch("the-grid", feedArray(classic(third))))).toString()
            }
        }
        val a = NativeChannel.load(channel, 1, 1, "pt", true, fetch)!!
        assertEquals(3723, a.clips.single().seconds)
        assertEquals(1200L, a.clips.single().views)
        assertEquals(channel, a.clips.single().channelUrl)
        val b = NativeChannel.load(channel, 2, 2, "pt", true, fetch)!!
        assertEquals(listOf(second, third), b.clips.map { it.title })
        assertEquals(83, b.clips.first().seconds)
        assertEquals("Canal", b.author)
        assertEquals("Información", b.description)
        val c = NativeChannel.load(channel, 4, 2, "pt", true, fetch)!!
        assertTrue(c.clips.isEmpty())
        assertEquals(2, visited.size)
    }

    @Test fun modernPlaylistsIgnoreRecommendationsAndForeignTracks() = runBlocking {
        val next = feedObject("continuationItemViewModel" to feedObject("continuationCommand" to
            feedObject("innertubeCommand" to feedCommand("tracks-only"))))
        val content = feedObject("sectionListRenderer" to feedObject("contents" to feedArray(
            section("related", feedArray(lockup(fourth), feedCursor("suggestions"))),
            section("PLsample", feedArray(lockup(first, list = "PLsample"),
                lockup(fourth, list = "PLforeign"), next)), feedCursor("other"))))
        val page = tab("playlists", content).put("header", feedObject("playlistHeaderRenderer" to feedObject(
            "playlistId" to "PLsample", "numVideosText" to "3 videos", "ownerText" to "Autor")))
        var requests = 0
        val result = NativeChannel.load(playlist, 2, 5, "es", false) { _, _, payload ->
            requests++
            if (payload == null) feedHtml(page) else {
                assertEquals("tracks-only", payload.text("continuation"))
                feedObject("onResponseReceivedActions" to feedArray(
                    feedBatch("PLother", feedArray(lockup(fourth))),
                    feedBatch("PLsample", feedArray(lockup(second), lockup(third), next)))).toString()
            }
        }!!
        assertEquals(2, requests)
        assertEquals("Lista", result.title)
        assertEquals("Autor", result.author)
        assertEquals(3, result.count)
        assertEquals(2, result.received)
        assertEquals(listOf(second, third), result.clips.map { it.title })
    }

    @Test fun legacyPlaylistOmitsNonPlayableRowsAndSiblingSections() = runBlocking {
        fun track(id: String, playable: Boolean) = feedObject("playlistVideoRenderer" to feedObject(
            "videoId" to id, "isPlayable" to playable, "title" to id, "lengthSeconds" to "67"))
        val list = feedObject("playlistVideoListRenderer" to feedObject("playlistId" to "PLsample",
            "contents" to feedArray(track(first, false), track(second, true), classic(third))))
        val content = feedObject("sectionListRenderer" to feedObject("contents" to feedArray(
            section("selected", feedArray(list)), section("more", feedArray(track(fourth, true))))))
        val page = NativeChannel.load(playlist, 1, 10, "en", false) { _, _, _ -> feedHtml(tab("PL", content)) }!!
        assertEquals(second, page.clips.single().title)
        assertEquals(67, page.clips.single().seconds)
    }

    @Test fun specialTabsKeepTheirNavigationAndLiveBadges() = runBlocking {
        val short = feedObject("shortsLockupViewModel" to feedObject(
            "onTap" to feedObject("innertubeCommand" to feedObject("reelWatchEndpoint" to feedObject("videoId" to first))),
            "overlayMetadata" to feedObject("primaryText" to feedObject("content" to "Short"))))
        val stream = classic(third).also { card ->
            card.optJSONObject("videoRenderer")!!.put("badges", feedArray(
                feedObject("metadataBadgeRenderer" to feedObject("style" to "BADGE_STYLE_TYPE_LIVE_NOW"))))
        }
        for (type in listOf("shorts", "playlists", "streams")) {
            val data = tab(type, grid(feedArray(short, stream, lockup("PLsample", "PLAYLIST"))))
            val item = NativeChannel.load("$channel/$type", 1, 40, "es", false) { _, _, _ ->
                feedHtml(data)
            }!!.clips.single()
            when (type) {
                "shorts" -> assertEquals("$YT_WEB/shorts/$first", item.url)
                "playlists" -> {
                    assertEquals(playlist, item.url)
                    assertEquals(42, item.entryCount)
                    assertTrue(item.playlist)
                }
                else -> {
                    assertTrue(item.live)
                    assertEquals(0, item.seconds)
                }
            }
        }
    }

    @Test fun cursorActionsAreConstrainedToTheSelectedApi() {
        assertNull(NativeFeedAction.NEXT.token(feedCommand("track")))
        assertNull(NativeFeedAction.BROWSE.token(feedCommand("comment", next = true)))
        val invalid = feedCommand("abc")
        invalid.ytAt("commandMetadata", "webCommandMetadata")!!.put("apiUrl", "https://other.example")
        assertNull(NativeFeedAction.BROWSE.token(invalid))
        assertNull(NativeFeedAction.NEXT.token(feedCommand("x\ny", true)))
        assertNull(NativeFeedAction.NEXT.token(feedCommand("x".repeat(16385), true)))
    }
}
