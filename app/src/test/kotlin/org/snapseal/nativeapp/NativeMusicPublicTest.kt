package org.snapseal.nativeapp

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NativeMusicPublicTest {
    private val link = "https://soundcloud.com/museum/open-concert"
    private val playlist = "https://soundcloud.com/museum/sets/open-works"
    private val file = "https://cf-media.sndcdn.com/published/music.mp3"
    private fun song(url: String = link) = JSONObject().put("permalink_url", url)
        .put("sharing", "public").put("title", "Afternoon ] }").put("duration", 82000)
        .put("stream_url", file)
    private fun row(data: JSONObject, type: String = "sound") = JSONObject()
        .put("data", data).put("other", "field").put("hydratable", type)
    private fun script(vararg rows: JSONObject) =
        """<script>window.__sc_hydration = ${JSONArray(rows.toList())};</script>"""
    private fun recording(html: String) = NativeMusic.document(link, html)?.recording()

    @Test fun reorderedFieldsAndExtraPropertiesStillIdentifyTheSelectedTrack() {
        val html = script(row(song("$link-other").put("public", false)), row(song()))
        for (prefix in listOf("window.", "", "const ", "let ", "var ")) {
            val data = checkNotNull(recording(html.replace("window.", prefix)))
            assertEquals(file, data.asset)
            assertEquals("Afternoon ] }", data.title)
            assertEquals(82, data.seconds)
        }
    }

    @Test fun aNestedRecommendationOrDynamicExpressionCannotSupplyAPublicRecording() {
        val nested = row(JSONObject().put("recommendations", JSONArray().put(row(song()))), "related")
        assertNull(recording(script(nested)))
        assertNull(recording(script(row(song())).replace("];", "].map(transform);")))
        assertNull(recording(script(row(song())).replace("window.", "other.")))
        assertNull(recording(script(row(song())).replace("<script>", """<script src="/external.js">""")))
        assertNull(recording(script(row(song())).replace("window.", """const text = "window.""")))
    }

    @Test fun duplicateRecordsAgreeOrTheSongIsAmbiguous() {
        val original = row(song())
        val other = row(song().put("stream_url", file.replace("music", "different")))
        assertEquals(file, recording(script(original) + script(original))?.asset)
        assertNull(recording(script(original, other)))
        assertNull(recording(script(other) + script(original)))
        assertThrows(ProtectedMedia::class.java) {
            recording(script(original, row(song().put("downloadable", false))))
        }
    }

    @Test fun reorderedPlaylistKeepsOffsetsAndExcludesDeniedChildren() {
        val tracks = JSONArray().put(song()).put(song("$link-hidden").put("sharing", "private"))
            .put(song("$link-3"))
        val list = JSONObject().put("permalink_url", playlist).put("title", "Set").put("tracks", tracks)
        val html = script(row(list, "playlist"))
        val data = checkNotNull(NativeMusic.document(playlist, html)?.collection(2, 2))
        assertEquals(2, data.received)
        assertEquals("$link-3", data.clips.single().url)
        assertThrows(ProtectedMedia::class.java) {
            NativeMusic.document(playlist, script(row(list.put("sharing", "private"), "playlist")))
                ?.collection(1, 3)
        }
    }

    @Test fun allCanonicalAndOpenGraphIdentitiesMustAgreeOnEveryMusicService() {
        for (address in listOf(link, "https://artist.bandcamp.com/track/open",
                "https://www.mixcloud.com/museum/open/", "https://www.palcomp3.com.br/museum/open/")) {
            val wrong = address.replace("open", "other")
            val canonical = """<link rel="canonical" href="$address">"""
            val graph = """<meta property="og:url" content="$address">"""
            assertNotNull(address, NativeMusic.document(address, canonical + graph))
            assertNull(address, NativeMusic.document(address, canonical + canonical.replace(address, wrong)))
            assertNull(address, NativeMusic.document(address, graph + graph.replace(address, wrong)))
            assertNull(address, NativeMusic.document(address, graph + graph.replace(address, wrong)
                .replace("property=", "name=")))
            assertNull(address, NativeMusic.document(address, canonical.repeat(17)))
        }
    }

    @Test fun onlyWidgetsWithAnUnambiguousPublicTrackReachTheMusicReader() {
        val encoded = "https%3A%2F%2Fsoundcloud.com%2Fmuseum%2Fopen-concert"
        val sound = "https://w.soundcloud.com/player/?url=$encoded&auto_play=false"
        val show = "https://www.mixcloud.com/museum/open-concert/"
        val mix = "https://www.mixcloud.com/widget/iframe/?mini=1&feed=%2Fmuseum%2Fopen-concert%2F"
        assertEquals(link, musicPageLink(sound)?.url)
        assertEquals(show, musicPageLink(mix)?.url)
        assertEquals(embedTarget(link), embedTarget(sound))
        assertEquals(embedTarget(show), embedTarget(mix))
        for (address in listOf("$sound&url=$encoded", "$sound&u%72l=$encoded", "$sound&id=other",
                sound.replace("museum", "museum%2Fsets"), sound.replace("w.soundcloud", "w.soundcloud.evil"),
                sound.replace("https%3A", "http%3A"), sound.replace("soundcloud.com%2F", "mixcloud.com%2F"),
                sound.replace(encoded, "https%3A%2F%2Fapi.soundcloud.com%2Ftracks%2F123456"),
                sound.replace(encoded, "https%3A%2F%2Fon.soundcloud.com%2FaBC123"),
                sound.replace(encoded, "$encoded%3Fid%3Dother"), mix.replace("%2Fmuseum", "%2F%2Fmuseum"),
                "$mix&feed=%2Fa%2Fb", mix.replace("widget/iframe", "widget/other"))) {
            assertNull(address, musicPageLink(address))
            assertNull(address, embedTarget(address))
        }
    }

    @Test fun publicMusicPermalinksKeepTheirTrackIdentityInsideAnArticle() = runBlocking {
        val outer = "https://blog.4shared.com/music/tutorial"
        val widget = "https://w.soundcloud.com/player/?url=$link"
        val doc = checkNotNull(NativeEmbed.inspect(outer, """<iframe src="$widget"></iframe>
            <figure class="wp-block-embed"><a href="$link">Concert</a></figure>"""))
        val target = doc.players.single()
        assertEquals(EmbedService.MUSIC, target.service)
        assertEquals(link, target.url)
        val track = checkNotNull(recording(script(row(song()))))
        var reads = 0
        val result = checkNotNull(NativeEmbed.resolve(doc, false) { frame, _ ->
            NativeEmbed.musicPlayer(frame) { address ->
                reads++
                assertEquals(link, address)
                track.json()
            }
        })
        assertEquals(1, reads)
        assertNotNull(result.manualEmbedId())
        assertEquals(outer, result.text("webpage_url"))
        assertEquals(file, Metadata.post(result, outer, false).audioStream?.url)
        assertNull(NativeEmbed.musicPlayer(target) { track.json().put("webpage_url", "$link-other") })
        assertNull(NativeEmbed.musicPlayer(target.copy(key = "other")) { error("unexpected read") })
        for (url in listOf("https://artist.bandcamp.com/track/open", "https://www.palcomp3.com.br/museum/open/",
                "https://www.mixcloud.com/museum/open/")) assertEquals(EmbedService.MUSIC, embedTarget(url)?.service)
        for (url in listOf(playlist, "https://artist.bandcamp.com/album/open", "https://on.soundcloud.com/abcDE",
                "https://www.palcomp3.com.br/museum/")) assertNull(url, embedTarget(url))
    }
}
