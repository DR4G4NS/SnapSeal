package org.snapseal.nativeapp

import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NativeManifestsTest {
    private val page = "https://example.org/watch"
    private val cdn = "https://media.example.org/"
    private val leaf = "#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXTINF:3,\n001.ts\n#EXT-X-ENDLIST\n"

    private fun entry(path: String, height: Int = 0) = JSONObject()
        .put("url", cdn + path).put("height", height)
        .put("protocol", if (path.contains(".mpd")) "dash" else "m3u8_native")

    private fun dash(src: Source): List<JSONObject> {
        val small = src.url.contains("low.")
        val height = if (small) 360 else 720
        val language = if (small) "es" else "en"
        val xml = """<MPD mediaPresentationDuration="PT3S"><Period>
          <AdaptationSet mimeType="video/mp4" codecs="avc1.4D401E">
           <Representation id="v" height="$height" bandwidth="500000">
            <SegmentList><Initialization sourceURL="vi"/><SegmentURL media="v1"/></SegmentList>
           </Representation>
          </AdaptationSet>
          <AdaptationSet mimeType="audio/mp4" lang="$language" codecs="mp4a.40.2">
           <Representation id="a" bandwidth="128000">
            <SegmentList><Initialization sourceURL="ai"/><SegmentURL media="a1"/></SegmentList>
           </Representation>
          </AdaptationSet>
        </Period></MPD>"""
        return NativeDash.parse(src, xml).map { it.format }
    }

    private suspend fun resolve(rows: List<JSONObject>, loader: suspend (Source) -> List<JSONObject>): Media =
        checkNotNull(NativeResolver(true, false, manifests = NativeManifests(loader)).normalize(
            page, JSONObject().put("formats", JSONArray(rows)), "native-embed", 0))

    @Test fun equalDashIdsKeepTheirOwnAudioEvenAfterRefresh(): Unit = runBlocking {
        val data = resolve(listOf(entry("low.mpd?t=first"), entry("high.mpd?t=first")), ::dash)
        val refreshed = resolve(listOf(entry("high.mpd?t=second"), entry("low.mpd?t=second")), ::dash)
        val formats = data.formats.filterNot { it.audio }
        assertEquals(2, formats.size)
        assertEquals(4, data.nativeStreams.size)
        assertEquals(data.nativeStreams.keys, refreshed.nativeStreams.keys)
        assertEquals("en", data.playableAudio(null).single().language)
        for ((i, video) in formats.withIndex()) {
            val language = if (i == 0) "en" else "es"
            val expected = cdn + if (i == 0) "high.mpd" else "low.mpd"
            val quality = data.variants[i]
            val track = data.playableAudio(quality).single()
            assertEquals(language, track.language)
            assertEquals(track.source, data.defaultAudio(quality))
            assertEquals(quality.program, manifestScope(video.selector))
            assertEquals("dash-0-v", originalTrackId(video.selector.substringBefore('+')))
            assertEquals("dash-1-a", originalTrackId(track.id))
            assertFalse(video.selector.contains("first"))
            val chosen = checkNotNull(video.withOptions(track, null))
            val selected = checkNotNull(refreshed.nativePlan(chosen, true))
            assertEquals("$expected?t=second", selected.primary.source.url)
            assertEquals(selected.primary.source.url, selected.second?.source?.url)
            val foreign = data.tracks.single { it != track }
            assertNull(video.withOptions(foreign, null))
            val mixed = video.copy(selector = video.selector.substringBefore('+') + "+" + foreign.id)
            assertNull(data.nativePlan(mixed, true))
        }
    }

    @Test fun oneDocumentPreservesExistingIdentifiersAndEachProgramRetainsMatchingLanguages(): Unit = runBlocking {
        val single = resolve(listOf(entry("high.mpd")), ::dash)
        assertEquals("dash-0-v+dash-1-a", single.formats.first().selector)
        val sameLanguage = resolve(listOf(entry("low.mpd"), entry("high.mpd"))) { src ->
            dash(src).onEach { if (it.text("vcodec") == "none") it.put("language", "es") }
        }
        assertEquals(2, sameLanguage.tracks.size)
        sameLanguage.variants.forEach { quality ->
            assertEquals("es", sameLanguage.playableAudio(quality).single().language)
        }
    }

    @Test fun leafHeightsOrderDuplicateRemovalAndBoundedParallelism(): Unit = runBlocking {
        val calls = AtomicInteger()
        val active = AtomicInteger()
        val max = AtomicInteger()
        val manifests = NativeManifests { src ->
            calls.incrementAndGet()
            max.updateAndGet { maxOf(it, active.incrementAndGet()) }
            try {
                delay(if ("1.m3u8" in src.url) 15L else 2L)
                parseNativeHls(leaf, src.url).formats(src.headers)
            } finally { active.decrementAndGet() }
        }
        val direct = JSONObject().put("url", cdn + "file.mp4").put("protocol", "https")
        val entries = listOf(entry("1.m3u8", 360), direct, entry("1.m3u8", 360),
            entry("2.m3u8", 480), entry("3.m3u8", 720))
        val expanded = manifests.expand(entries)
        assertEquals(3, calls.get())
        assertEquals(2, max.get())
        assertSame(direct, expanded[1])
        assertEquals(listOf(360, 0, 480, 720), expanded.map { it.optInt("height") })
        assertEquals(3, expanded.mapNotNull { manifestScope(it.text("format_id")) }.distinct().size)
    }

    @Test fun slowFirstManifestDoesNotHoldBackAnIdleReader(): Unit = runBlocking {
        val third = CompletableDeferred<Unit>()
        val sources = (1..4).map { entry("$it.m3u8", it * 240) }
        val completion = mutableListOf<Int>()
        val reader = NativeManifests { input ->
            val slot = input.url.removePrefix(cdn).substringBefore('.').toInt()
            if (slot == 1) third.await()
            if (slot == 3) third.complete(Unit)
            completion.add(slot)
            parseNativeHls(leaf, input.url).formats(input.headers)
        }
        val result = withTimeout(2_000) { reader.expand(sources) }
        assertTrue(completion.indexOf(3) < completion.indexOf(1))
        assertEquals(sources.map { it.text("url") }, result.map { it.text("url") })
        assertEquals(listOf(240, 480, 720, 960), result.map { it.optInt("height") })
    }

    @Test fun terminalResponseStopsBothReadersAndQueuedRequests(): Unit = runBlocking {
        val opened = mutableListOf<String>()
        var closed = false
        val firstStarted = CompletableDeferred<Unit>()
        val reader = NativeManifests { source ->
            opened.add(source.url)
            if ("one." in source.url) {
                firstStarted.complete(Unit)
                try { kotlinx.coroutines.awaitCancellation() } finally { closed = true }
            }
            firstStarted.await()
            throw NativeHttpError(403)
        }
        val options = listOf(entry("one.m3u8"), entry("two.m3u8"), entry("three.m3u8"))
        val error = runCatching { withTimeout(2_000) { reader.expand(options) } }.exceptionOrNull()
        assertEquals(403, (error as NativeHttpError).status)
        assertTrue(closed)
        assertEquals(2, opened.size)
    }

    @Test fun aFinishedVideoAndLiveAlternateDoNotChangeEachOthersTransferRules(): Unit = runBlocking {
        val live = entry("live.m3u8", 720)
        fun load(src: Source) = parseNativeHls(if ("live." in src.url) leaf.substringBefore("#EXT-X-ENDLIST")
            else leaf, src.url).formats(src.headers)
        val mixed = resolve(listOf(live, entry("finished.m3u8", 480)), ::load)
        assertFalse(mixed.clip.live)
        assertEquals(3, mixed.clip.seconds)
        assertEquals(480, mixed.nativePlan(mixed.formats.first(), true)?.primary?.height)
        val onlyLive = resolve(listOf(live), ::load)
        assertTrue(onlyLive.clip.live)
        assertNull(onlyLive.nativePlan(onlyLive.formats.first(), true))
    }

    @Test fun missingAlternateCanBeIgnoredButNoSilentEmptyResult(): Unit = runBlocking {
        val manifests = NativeManifests { src ->
            if ("lost." in src.url) throw NativeHttpError(404)
            parseNativeHls(leaf, src.url).formats(src.headers)
        }
        val bad = entry("lost.m3u8")
        val good = entry("ok.m3u8")
        assertEquals(good.text("url"), manifests.expand(listOf(bad, good)).single().text("url"))
        assertEquals(404, (runCatching { manifests.expand(listOf(bad)) }.exceptionOrNull() as NativeHttpError).status)
    }

    @Test fun terminalErrorsLimitsAndCancellationAreNeverSuppressed(): Unit = runBlocking {
        val entries = listOf(entry("one.m3u8"), entry("two.m3u8"))
        for (error in listOf(NativeLimit(), ProtectedMedia(), CancellationException()) +
                listOf(401, 403, 429, 451).map { NativeHttpError(it) }) {
            val result = runCatching {
                NativeManifests { src ->
                    if ("one." in src.url) throw error
                    parseNativeHls(leaf, src.url).formats(src.headers)
                }.expand(entries)
            }
            assertEquals(error.javaClass, result.exceptionOrNull()?.javaClass)
        }
        val excessive = (1..25).map { entry("$it.m3u8") }
        assertTrue(runCatching {
            NativeManifests { throw IOException("should not open") }.expand(excessive)
        }.exceptionOrNull() is NativeLimit)
    }
}
