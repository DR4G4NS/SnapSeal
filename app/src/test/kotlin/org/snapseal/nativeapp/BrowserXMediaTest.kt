package org.snapseal.nativeapp

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class BrowserXMediaTest {
    private val page = "https://x.com/Author/status/123456"
    private val cdn = "https://video.twimg.com/ext_tw_video/123009/pu/"
    private val poster = "https://pbs.twimg.com/ext_tw_video_thumb/123009/pu/img/cover.jpg?name=small"
    private val direct = cdn + "vid/avc1/1280x720/movie.mp4?tag=12"
    private val playlist = cdn + "pl/player.m3u8?tag=12&container=fmp4"
    private fun player(url: String = page, posterUrl: String = poster) =
        JSONObject().put("url", url).put("title", "Clip del día").put("kind", "x-post")
            .put("playing", true).put("height", 720).put("poster", posterUrl).put("seconds", 35)
    private fun parse(vararg players: JSONObject, address: String = page) =
        parseBrowserSources(JSONObject().put("media", JSONArray(players.toList())).toString(), address)

    @Test fun blobPlayerShowsTheCurrentPostInsteadOfAPosterOrRecommendation() {
        val result = parse(player("$page?s=20").put("direct", JSONArray(listOf("blob:$page/abc"))),
            player(page.replace("123456", "999999")))
        val row = result.media.single()
        assertTrue(row.playing && row.embedded)
        assertEquals(page, row.item.url)
        assertEquals(poster, row.item.cover)
        assertEquals(720, row.height)
        assertEquals(35, row.item.seconds)
        assertNull(row.xVideo!!.document())
        assertTrue(result.pictures.isEmpty())
    }

    @Test fun onlyTheMatchingPlayersMasterAndProgressiveFileCanEnterTheEngine() {
        val urls = listOf(playlist, direct, direct, playlist.replace("123009", "123008"),
            direct.replace("123009", "123008"), playlist.replace("ext_tw_video", "amplify_video"),
            cdn + "pl/avc1/720x720/part.m3u8", cdn + "vid/avc1/640x360/init.mp4?token=other",
            cdn + "vid/avc1/640x360/part.m4s", cdn + "vid/avc1/640x360/part.mp4?sig=secret",
            cdn + "pl/master.m3u8?nonce=other", "https://video.twimg.com.example.org/playlist.m3u8")
        val item = parse(player().put("resources", JSONArray(urls))).media.single().xVideo!!
        assertEquals(listOf(playlist, direct), item.sources.map { it.url })
        assertTrue(item.sources.first().playlist)
        assertEquals(720, item.sources.last().height)
        assertEquals(1280, item.sources.last().width)
        assertEquals(2, item.document()!!.getJSONArray("formats").length())
    }

    private fun lateVideo() = XVisiblePost.single(
        parse(player().put("direct", JSONArray(listOf(direct)))).media.single().xVideo!!)

    @Test fun aTransientLookupFailureDoesNotBeatTheVideoArrivingInTheCurrentTab(): Unit = runBlocking {
        withTimeout(3_000) {
            val visible = lateVideo()
            val expected = checkNotNull(visible.resolve(true, false))
            for (problem in listOf(java.io.IOException(), NativeHttpError(503),
                IllegalStateException(NO_FORMATS), IllegalStateException(NOT_FOUND))) {
                val done = CompletableDeferred<Unit>()
                var checked = 0
                var requests = 0
                val media = pendingXMedia(
                    publicPost = { requests++; throw problem },
                    wake = { done.complete(Unit) },
                    awaitPlayer = { ready ->
                        assertFalse(ready(true))
                        done.await()
                        assertFalse(ready(true))
                        visible
                    },
                    confirm = { checked++ },
                    fromPlayer = { assertSame(visible, it); expected }
                )
                assertSame(expected, media)
                assertEquals(1, requests)
                assertEquals(1, checked)
            }
        }
    }

    @Test fun aPublicFailureIsReportedOnceWhenTheTabNeverGetsAVideo(): Unit = runBlocking {
        withTimeout(3_000) {
            val done = CompletableDeferred<Unit>()
            val failure = java.io.IOException()
            var count = 0
            val result = runCatching {
                pendingXMedia({ count++; throw failure }, { done.complete(Unit) }, { ready ->
                    ready(true)
                    done.await()
                    assertFalse(ready(false))
                    null
                }, {}, { error("Missing player") })
            }
            // Recovery of coroutine stack traces can copy IOException across a suspension.
            // The original exception must still be the root cause and have the same type.
            val propagated = requireNotNull(result.exceptionOrNull())
            assertEquals(failure.javaClass, propagated.javaClass)
            assertSame(failure, generateSequence(propagated) { it.cause }.last())
            assertEquals(1, count)
        }
    }

    @Test fun refusalProtectionAndBudgetLimitsStillStopAWaitingViewer(): Unit = runBlocking {
        withTimeout(3_000) {
            for (failure in listOf(ProtectedMedia(), NativeHttpError(403), NativeLimit(), XPostChanged())) {
                val result = runCatching {
                    pendingXMedia({ throw failure }, {}, { ready ->
                        ready(true)
                        awaitCancellation()
                    }, { error("No selection") }, { error("No player") })
                }
                assertEquals(failure.javaClass, result.exceptionOrNull()?.javaClass)
            }
        }
    }

    @Test fun switchingPostsCancelsBothAnUnfinishedRequestAndACompletedResult(): Unit = runBlocking {
        withTimeout(3_000) {
            val expected = checkNotNull(lateVideo().resolve(true, false))
            val started = CompletableDeferred<Unit>()
            var cancelled = false
            val left = runCatching {
                pendingXMedia({
                    started.complete(Unit)
                    try { awaitCancellation() } finally { cancelled = true }
                }, {}, { ready ->
                    ready(true)
                    started.await()
                    throw XPostChanged()
                }, {}, { error("Wrong player") })
            }
            assertTrue(left.exceptionOrNull() is XPostChanged)
            assertTrue(cancelled)
            val done = CompletableDeferred<Unit>()
            val stale = runCatching {
                pendingXMedia({ expected }, { done.complete(Unit) }, { ready ->
                    ready(true)
                    done.await()
                    assertTrue(ready(false))
                    null
                }, { throw XPostChanged() }, { error("Wrong player") })
            }
            assertTrue(stale.exceptionOrNull() is XPostChanged)
        }
    }

    @Test fun reopeningTheSamePostNeedsAnExactFreshAttachmentAndUnexpiredSelection(): Unit = runBlocking {
        fun selection(source: String = direct, row: JSONObject = player()) = XVisiblePost.single(
            parse(row.put("direct", JSONArray(listOf(source)))).media.single().xVideo!!)
        val original = selection()
        val media = original.resolve(true, false)!!
        val format = media.formats.first { !it.audio }
        var now = 1L
        val offers = NativeOffers(elapsed = { now }, wall = { 4L }, scope = null)
        fun lookup(post: XVisiblePost = selection()) = offers.recentVisible(post, false, "A")
        offers.remember(media, false, "A")
        assertNull(lookup())
        offers.remember(media, false, "A", original)
        assertSame(media, lookup())
        assertNull(offers.recentVisible(selection(), true, "A"))
        assertNull(offers.recentVisible(selection(), false, "B"))
        assertNull(lookup(selection(direct.replace("tag=12", "tag=13"))))
        assertNull(lookup(selection(row = player().put("title", "Nuevo vídeo"))))
        assertNull(lookup(selection(row = player().put("seconds", 36))))
        assertNull(lookup(selection(row = player("$page/video/2"))))
        assertSame(media, offers.take(page, format, false, "A"))
        assertNull(lookup())
        offers.remember(media, false, "A", original)
        now += 59_999
        assertSame(media, lookup())
        now++
        assertNull(lookup())
        offers.remember(media, false, "A", original)
        offers.clear()
        assertNull(lookup())
    }

    @Test fun directAttachmentKeepsTheExactIndexInTheNativePlanAndNoCdnUrlInTheJob() = runBlocking {
        val selected = "$page/video/2"
        val v = parse(player("$page/video/1"), player(selected).put("direct", JSONArray(listOf(direct))),
            address = "$selected?s=20").media.single().xVideo!!
        val media = NativeResolver(true, false).normalize(selected, v.document()!!, "native-social", 2)!!
        val choice = media.formats.first { !it.audio }
        assertEquals(2, choice.playlistIndex)
        assertEquals(2, media.clip.itemIndex)
        assertEquals(selected, media.clip.url)
        val plan = checkNotNull(media.nativePlan(choice, true))
        assertEquals(direct, plan.primary.source.url)
        val job = Transfer("local", media.clip.title, media.clip.url, choice).encode().toString()
        assertFalse(job.contains("twimg"))
        assertFalse(job.contains("tag=12"))
        assertFalse(job.contains("123009"))
    }

    @Test fun aMixedPostKeepsTheExplicitVideoSlotsAndTheSourceSelectedForEachOne(): Unit = runBlocking {
        val post = checkNotNull(xPermalink(page))
        val first = player("$page/video/1").put("direct", JSONArray(listOf(direct)))
        val thirdLink = direct.replace("123009", "123003").replace("1280x720", "640x360")
        val third = player("$page/video/3", "").put("direct", JSONArray(listOf(thirdLink)))
        val image = Clip(page, "Foto", cover = "https://pbs.twimg.com/media/LocalImage.jpg")
        val data = parse(third, first).copy(pictures = listOf(image, image.copy(url = page + "1")))
        val album = checkNotNull(XVisiblePost.from(post, data))
        val result = checkNotNull(album.resolve(true, false))
        assertEquals(listOf(1, 3), result.parts.map { it.clip.itemIndex })
        assertEquals(listOf(image), result.photos)
        val cache = NativeOffers(scope = null)
        cache.remember(result, false, visible = album)
        assertSame(result, cache.recent(page, 0, false, ""))
        assertSame(result, cache.recentVisible(XVisiblePost.from(post, data)!!, false, ""))
        val changed = XVisiblePost.from(post, data.copy(pictures = emptyList()))!!
        assertNull(cache.recentVisible(changed, false, ""))
        for (part in result.parts) {
            val choice = part.formats.first { !it.audio }
            assertEquals(page, part.clip.url)
            assertEquals(part.clip.itemIndex, choice.playlistIndex)
            assertEquals("native-social", choice.pageSource)
            assertSame(part, cache.take(page, choice, false))
            val expected = if (choice.playlistIndex == 1) direct else thirdLink
            assertEquals(expected, part.nativePlan(choice, true)?.primary?.source?.url)
        }
        assertNull(cache.recent(page, 0, false, ""))
        assertNull(cache.recentVisible(album, false, ""))
        val selected = checkNotNull(xPermalink("$page/video/3"))
        val exact = checkNotNull(XVisiblePost.from(selected, data)?.resolve(true, false))
        assertTrue(exact.parts.isEmpty() && exact.photos.isEmpty())
        assertEquals(3, exact.clip.itemIndex)
        assertEquals(selected.url, exact.clip.url)
        assertEquals(thirdLink, exact.nativePlan(exact.formats.first { !it.audio }, true)?.primary?.source?.url)
        assertNull(XVisiblePost.from(checkNotNull(xPermalink("$page/video/2")), data))
    }

    @Test fun firstAttachmentRedirectMustBeAStableSingleCanonicalPlayer() = runBlocking {
        val request = checkNotNull(xPermalink("$page/video/1"))
        fun capture(link: String = direct, sole: Boolean = true) =
            parse(player(posterUrl = "").put("direct", JSONArray().put(link)).put("sole", sole))
                .copy(renderedPage = page)
        val data = capture()
        val stable = XStableSelection(request)
        assertNull(stable.fromPage(data))
        val replacement = direct.replace("123009", "123008")
        assertNull(stable.fromPage(capture(replacement)))
        assertNull(stable.fromPage(data))
        val selected = checkNotNull(stable.fromPage(data))
        val media = checkNotNull(selected.resolve(true, false))
        assertEquals(1, media.clip.itemIndex)
        assertEquals(request.url, media.clip.url)
        assertEquals(direct, media.nativePlan(media.formats.first { !it.audio }, true)?.primary?.source?.url)

        val another = checkNotNull(xPermalink("$page/video/2"))
        val wrong = XStableSelection(another)
        repeat(3) { assertNull(wrong.fromPage(data)) }
        val blocked = listOf(data.copy(blocked = true), data.copy(renderedPage = null),
            data.copy(renderedPage = page.replace("123456", "909090")),
            data.copy(renderedPage = "$page/photo/1"), data.copy(renderedPage = "https://x.com/home"),
            data.copy(pictures = listOf(data.media.single().item)), data.copy(media = data.media + data.media),
            capture(sole = false), data.copy(renderedPage = "$page?access_token=invalid"))
        for (case in blocked) repeat(3) { assertNull(stable.fromPage(case)) }
        assertNull(stable.fromPage(data))
        assertNotNull(stable.fromPage(data))
    }

    @Test fun aReplayUnderVideoOneNeedsTheSamePlayerAndPlaylistTwice() {
        val request = checkNotNull(xPermalink("$page/video/1"))
        val master = "https://delivery-01.pscp.tv/Transcoding/v1/hls/example/master.m3u8?type=replay"
        fun observation(source: String = master, length: Int = 35, one: Boolean = true): BrowserSources =
            parse(player(posterUrl = "").put("width", 1280).put("sole", one)
                .put("broadcast", "example01").put("replay", source).put("seconds", length))
                .copy(renderedPage = page)

        val stable = XStableSelection(request)
        assertNull(stable.fromPage(observation()))
        assertNull(stable.fromPage(observation(master.replace("/example/", "/other/"))))
        assertNull(stable.fromPage(observation()))
        assertNull(stable.fromPage(observation(length = 55)))
        assertNull(stable.fromPage(observation(one = false)))
        assertNull(stable.fromPage(observation()))
        val video = checkNotNull(stable.fromPage(observation())).videos.single()
        assertEquals(request, video.post)
        assertEquals(request.url, video.clip.url)
        assertEquals(1, video.clip.itemIndex)
        assertEquals(master, video.replay?.master)
        assertEquals(master, video.sources.single().url)
        val wrong = XStableSelection(checkNotNull(xPermalink("$page/video/2")))
        repeat(3) {
            assertNull(wrong.fromPage(observation()))
            assertNull(stable.fromPage(observation(master.replace("type=replay", "type=live"))))
        }
    }

    @Test fun stableNumberedPlayersRequireTheSameMediaAndPositionsOnConsecutiveChecks() {
        val current = checkNotNull(xPermalink(page))
        fun numbered(link: String): XVisiblePost {
            val one = player("$page/video/1", "").put("direct", JSONArray().put(link))
            return checkNotNull(XVisiblePost.from(current, parse(one)))
        }
        val initial = numbered(direct)
        val replacement = numbered(direct.replace("123009", "321678"))
        val tracker = XStableSelection(current)
        assertNull(tracker.accept(initial))
        assertNull(tracker.accept(replacement))
        assertSame(replacement, tracker.accept(replacement))
        assertNull(tracker.accept(null))
        assertNull(tracker.accept(replacement))
        assertSame(replacement, tracker.accept(replacement))
        val chosen = XStableSelection(checkNotNull(xPermalink("$page/video/1")))
        assertSame(initial, chosen.accept(initial))
        val missing = XVisiblePost.single(parse(player()).media.single().xVideo!!)
        assertNull(tracker.accept(missing))
    }

    @Test fun timeoutOfTheAnonymousReaderDoesNotLabelTheSiteUnsupported() {
        assertEquals("El sitio tardó demasiado en responder.", XPageTimeout().userMessage())
    }

    @Test fun ambiguousPartialAndBlockedAlbumsFailClosed() {
        val post = checkNotNull(xPermalink(page))
        val first = player("$page/video/1").put("direct", JSONArray(listOf(direct)))
        val second = player("$page/video/2").put("direct", JSONArray(listOf(direct)))
        assertNull(XVisiblePost.from(post, parse(first, second)))
        assertNull(XVisiblePost.from(post, parse(first, player("$page/video/2"))))
        assertNull(XVisiblePost.from(post, parse(first, player().put("direct", JSONArray(listOf(direct))))))
        assertNull(XVisiblePost.from(post, parse(first).copy(blocked = true)))
        assertNull(XVisiblePost.from(post, parse(first).copy(renderedPage = "https://x.com/messages")))
        assertNull(XVisiblePost.from(post.copy(url = page + "?access_token=private"), parse(first)))
    }

    @Test fun unseenResourcesAndPrivateSurfacesNeverSupplyVideos() {
        val unbound = player(posterUrl = "").put("resources", JSONArray(listOf(playlist, direct)))
        assertTrue(parse(unbound).media.single().xVideo!!.sources.isEmpty())
        for (address in listOf("https://x.com/messages", "https://x.com/i/flow/login",
            "https://x.com/i/chat/555", "$page/photo/1", "$page?token=demo",
            "https://other.invalid/Author/status/123456")) assertTrue(parse(unbound, address = address).media.isEmpty())
        assertTrue(parse(player("$page/video/2"), address = "$page/video/1").media.isEmpty())
        assertTrue(parse(player().put("blocked", true)).media.isEmpty())
        assertTrue(parse(player().put("kind", "video").put("url", direct)).media.isEmpty())
        assertTrue(parse(player().put("direct",
            JSONArray(listOf(direct.replace("123009", "44444"))))).media.single().xVideo!!.sources.isEmpty())
    }

    @Test fun theCurrentSameOriginRouteWinsWhenWebViewStillReportsHome() {
        val data = JSONObject().put("xPath", "/Author/status/123456/video/2")
            .put("media", JSONArray().put(player("$page/video/2")).put(player("$page/video/1")))
        val visible = parseBrowserSources(data.toString(), "https://x.com/home")
        assertEquals("$page/video/2", visible.renderedPage)
        assertEquals(2, visible.media.single().xVideo!!.post.slot)
        for (path in listOf("//other.invalid/Author/status/123456", "/%2fexample.org/", "/i/chat/1",
            "/messages", "/notifications", "/login", "/Author/status/123456?access_token=x",
            "https://other.invalid/home", "/home#private", "/i/flow/login")) {
            val result = parseBrowserSources(data.put("xPath", path).toString(), "https://x.com/home")
            assertTrue(path, result.blocked)
            assertNull(result.renderedPage)
            assertTrue(result.media.isEmpty())
        }
    }

    @Test fun tweetGifsAndAmplifyUseTheirOwnResourceFamily() {
        for ((image, video) in listOf(
            "https://pbs.twimg.com/tweet_video_thumb/HelloWorld.jpg" to "https://video.twimg.com/tweet_video/HelloWorld.mp4",
            "https://pbs.twimg.com/amplify_video_thumb/88899/img/video.jpg" to
                "https://video.twimg.com/amplify_video/88899/vid/640x360/series.mp4?tag=15")) {
            val post = player(posterUrl = image).put("resources", JSONArray(listOf(direct, video)))
            assertEquals(video, parse(post).media.single().xVideo!!.sources.single().url)
        }
    }
}
