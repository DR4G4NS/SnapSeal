package org.snapseal.nativeapp

import java.net.URI
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NativeDailyTest {
    private val id = "xabc123"
    private val url = "https://www.dailymotion.com/video/$id"
    private val geo = "https://geo.dailymotion.com/player.html?video=$id"
    private val cdn = "https://media.dmcdn.net"
    private val api = "https://www.dailymotion.com/player/metadata/video/$id"
    private val direct = "$cdn/movie-720.mp4"
    private val hls = "https://www.dailymotion.com/cdn/manifest/video/$id.m3u8"
    private val resolver = NativeResolver(true, false)
    private fun option(file: String = direct, mime: String = "video/mp4") =
        JSONObject().put("type", mime).put("url", file)
    private fun document(rows: JSONObject = JSONObject().put("720", JSONArray().put(option()))) =
        JSONObject().put("id", id).put("title", "Flower").put("duration", 125)
            .put("owner", JSONObject().put("screenname", "Museum")).put("qualities", rows)

    @Test fun publicLinksAndEmbeddedPlayersUseOnePublicationIdentity() = runBlocking {
        for (link in listOf(url, "https://dai.ly/$id", "https://m.dailymotion.com/video/${id}_flower",
            "https://dailymotion.com/embed/video/$id", "https://dailymotion.com/es/video/$id?autoplay=1",
            "https://www.dailymotion.com/pt-BR/video/$id", geo, "https://geo.dailymotion.com/player/abc.html?video=$id")) {
            val player = checkNotNull(embedTarget(link))
            assertEquals(EmbedService.DAILY, player.service)
            assertEquals(id, player.key)
            assertEquals(url, player.url)
            var called = 0
            val data = checkNotNull(NativeDaily.read(link) { endpoint, limit, headers, allowed ->
                called++
                assertEquals(api, endpoint)
                assertEquals(4_000_000, limit)
                assertEquals(mapOf("Accept" to "application/json"), headers)
                assertTrue(allowed(endpoint))
                assertFalse(allowed(endpoint.replace(id, "xsecond")))
                assertFalse(allowed("https://www.dailymotion.com/login"))
                assertFalse(allowed(endpoint.replace("www.dailymotion.com", "dailymotion.com.evil.invalid")))
                document().toString()
            })
            assertEquals(1, called)
            assertEquals(url, data.text("webpage_url"))
        }
    }

    @Test fun profilesSearchPrivateAndConflictingIdentifiersDoNotTriggerARequest() = runBlocking {
        for (link in listOf("https://www.dailymotion.com/", "https://dailymotion.com/search",
            "https://www.dailymotion.com/Museum", "https://m.dailymotion.com/channels",
            "https://dailymotion.com/playlist/$id", "https://dai.ly/playlist", "https://dai.ly/$id/extra",
            "https://unknown.dailymotion.com/video/$id", "https://dailymotion.com.other.invalid/video/$id",
            "https://dailymotion.com:444/video/$id", "http://dailymotion.com/video/$id",
            "$url?video=xother", "$geo&video=$id", "$geo&id=xother", "$url?ticket=private",
            "$url?private=true", "$url?password=private", "$url?access_key=private",
            "https://geo.dailymotion.com/user/player.html?video=$id")) {
            assertNull(link, embedTarget(link))
            assertNull(link, NativeDaily.read(link) { _, _, _, _ -> error("Unexpected request") })
        }
        assertTrue(NativeProviders.skipGeneric(URI("https://www.dailymotion.com/Museum")))
    }

    @Test fun publicVideoAndAudioUseSeparateDownloadRowsAndKeepTheExactByteCount() = runBlocking {
        val video = option().put("filesize", 6_300_000).put("width", 1280).put("bitrate", 1_000_000)
        val rows = JSONObject().put("720", JSONArray().put(video).put(video))
            .put("480", JSONArray().put(option("$cdn/movie-480.mp4", "video/mp4; codecs=avc1")))
            .put("audio", JSONArray().put(option("$cdn/sound.m4a", "audio/mp4").put("language", "pt")))
        val data = document(rows).put("stream_audio_url", "$cdn/sound.mp3")
        val media = checkNotNull(resolver.normalize(url, checkNotNull(NativeDaily.metadata(id, data)), "native-public", 0))
        assertEquals(4, media.nativeStreams.size)
        val hd = media.formats.first { it.label.startsWith("720p") }.forClip(media.clip)
        val plan = checkNotNull(media.nativePlan(hd, true))
        assertEquals(direct, plan.primary.source.url)
        assertEquals(6_300_000L, plan.primary.size)
        assertTrue(plan.primary.declaredLength)
        assertNull(plan.second)
        assertEquals(setOf("mp3", "m4a"), media.nativeStreams.values.filter { !it.video }.map { it.ext }.toSet())
        assertEquals("pt", media.tracks.single { it.source.url.endsWith(".m4a") }.language)
        assertEquals("Museum", media.clip.author)
        assertEquals(125, media.clip.seconds)
    }

    @Test fun renewalUsesStableIdentifiersIndependentOfOrderOrCdnParameters() = runBlocking {
        suspend fun resolve(revision: String, levels: List<Int>): Media {
            val rows = JSONObject()
            for (level in levels) rows.put("${level}p",
                JSONArray().put(option("$cdn/movie-$level.mp4?rev=$revision")))
            val data = checkNotNull(NativeDaily.metadata(id, document(rows)))
            return checkNotNull(resolver.normalize(url, data, "native-public", 0))
        }
        val initial = resolve("one", listOf(720, 480))
        val later = resolve("next", listOf(480, 720))
        assertEquals(initial.nativeStreams.keys, later.nativeStreams.keys)
        val saved = initial.formats.first { it.label.startsWith("720p") }.forClip(initial.clip)
        assertEquals("$direct?rev=next", later.nativePlan(saved, true)?.primary?.source?.url)
        assertNull(resolve("other", listOf(360)).nativePlan(saved, true))
    }

    @Test fun typedManifestsAndLiveSuppressionAreIndependentOfProgressiveFiles() {
        val rows = JSONObject().put("auto", JSONArray().put(option(hls, "application/x-mpegURL"))
            .put(option("$cdn/index.mpd", "application/dash+xml")))
            .put("720", JSONArray().put(option()))
        val data = document(rows)
        val normal = checkNotNull(NativeDaily.metadata(id, data)).optJSONArray("formats").items()
        assertEquals(setOf("m3u8_native", "dash", "https"), normal.map { it.text("protocol") }.toSet())
        val live = checkNotNull(NativeDaily.metadata(id, data.put("mode", "live")))
        assertTrue(live.optBoolean("is_live"))
        assertEquals(hls, live.optJSONArray("formats").items().single().text("url"))
        assertNull(NativeDaily.metadata(id, document().put("is_live", true)))
    }

    @Test fun publicWebVttAndPosterFallbackStayOnTheProviderCdn() = runBlocking {
        fun captions(name: String, vararg urls: String) = JSONObject().put("label", name)
            .put("urls", JSONArray(urls.toList()))
        val tracks = JSONObject().put("es", captions("Español", "$cdn/es.srt", "$cdn/es.vtt?rev=1"))
            .put("fr", captions("French", "https://other.invalid/fr.vtt"))
            .put("en", captions("English", "$cdn/en.xml"))
            .put("private", captions("Private", "$cdn/private/subtitle.vtt"))
        val doc = document().put("subtitles", JSONObject().put("data", tracks))
            .put("thumbnails", JSONObject().put("480", "https://unrelated.invalid/p.jpg"))
            .put("posters", JSONObject().put("720", "$cdn/large.webp").put("360", "$cdn/image.webp"))
        val media = checkNotNull(resolver.normalize(url, checkNotNull(NativeDaily.metadata(id, doc)), "native-public", 0))
        assertEquals("$cdn/image.webp", media.clip.cover)
        assertEquals("Español", media.subtitles.single().label)
        val choice = media.formats.first { !it.audio }.copy(subtitle = "es")
        assertEquals("$cdn/es.vtt?rev=1", media.nativePlan(choice, true)?.captions?.url)
    }

    @Test fun aRestrictedOrDisallowedSourceCannotFallBackToTheOtherQuality() {
        for (name in listOf("is_password_protected", "protected_delivery", "private", "is_premium",
            "requires_subscription", "is_geoblocked", "drm", "download_disabled")) {
            assertThrows(ProtectedMedia::class.java) { NativeDaily.metadata(id, document().put(name, true)) }
            val rows = JSONObject().put("720", JSONArray().put(option()))
                .put("480", JSONArray().put(option("$cdn/low.mp4").put(name, "1")))
            assertThrows(ProtectedMedia::class.java) { NativeDaily.metadata(id, document(rows)) }
        }
        assertThrows(ProtectedMedia::class.java) {
            NativeDaily.metadata(id, document().put("error", JSONObject().put("code", 403)))
        }
        assertThrows(ProtectedMedia::class.java) { NativeDaily.metadata(id, document().put("allow_download", false)) }
        assertNull(NativeDaily.metadata(id, document().put("error", JSONObject().put("code", 404))))
        assertNull(NativeDaily.metadata(id, document().put("id", "different")))
    }

    @Test fun unsupportedOrIncoherentMediaRowsAreOmitted() {
        val cases = listOf(option("https://dmcdn.net.unrelated.invalid/video.mp4"),
            option("http://cdn.dmcdn.net/video.mp4"), option("https://evil.invalid/movie.mp4"),
            option("$cdn/ads/promoted.mp4"), option("$cdn/private/video.mp4"), option("$direct?cookie=private"),
            option(direct, "text/html"), option().put("height", 480))
        for (row in cases) {
            val rows = JSONObject().put("720", JSONArray().put(row))
            assertNull(row.toString(), NativeDaily.metadata(id, document(rows)))
        }
    }
}
