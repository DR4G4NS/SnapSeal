package org.snapseal.nativeapp

import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NativeManifestTextTest {
    private val cdn = "https://media.example.org/"
    private val page = "https://example.org/watch"
    private val headers = mapOf("Referer" to page, "Cookie" to "ignored")
    private val webvtt = "WEBVTT\n\n00:00:00.000 --> 00:00:00.800\nHola\n\n"
    private val master = """#EXTM3U
        #EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID="hd",NAME="English",LANGUAGE="en",URI="voices/en.vtt"
        #EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID="hd",NAME="Español",LANGUAGE="es",URI="voices/hd.m3u8"
        #EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID="sd",NAME="Español",LANGUAGE="es",URI="voices/sd.m3u8"
        #EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID="sd",NAME="Sin idioma",URI="voices/no.vtt"
        #EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID="unused",NAME="Français",LANGUAGE="fr",URI="unused.vtt"
        #EXT-X-STREAM-INF:BANDWIDTH=320000,RESOLUTION=640x360,SUBTITLES="sd"
        360.m3u8
        #EXT-X-STREAM-INF:BANDWIDTH=750000,RESOLUTION=960x540,SUBTITLES="sd"
        540.m3u8
        #EXT-X-STREAM-INF:BANDWIDTH=920000,RESOLUTION=1280x720,SUBTITLES="hd"
        720.m3u8
        #EXT-X-STREAM-INF:BANDWIDTH=1200000,RESOLUTION=1920x1080
        1080.m3u8
    """.trimIndent()

    private fun media(rows: List<JSONObject>, extras: JSONObject = JSONObject()) =
        Metadata.read(extras.put("formats", JSONArray().apply { for (r in rows) put(r) }), page, true)
    private fun expand(content: String = master) = parseNativeHls(content, cdn + "master.m3u8").formats(headers)
    private fun Media.height(h: Int) = formats.single { it.label.startsWith("${h}p") }
    private fun Media.variant(h: Int) = variants.single { it.label == "${h}p" }

    @Test fun groupTracksFollowTheirVariantAndOnlyTheRequestedFileIsRead(): Unit = runBlocking {
        val data = media(expand())
        assertEquals(3, data.subtitles.size)
        val low = data.height(360)
        val high = data.height(720)
        val none = data.height(1080)
        val text = data.captionsFor(low).single()
        assertEquals("es", text.language)
        assertEquals("Español", text.label)
        assertEquals(cdn + "voices/sd.m3u8", text.url)
        assertEquals(setOf(low.selector, data.height(540).selector), text.videos)
        assertEquals(data.captionsFor(low), data.playableText(data.variant(540)))
        assertTrue(data.hasText(data.variant(720)))
        assertTrue(data.captionsFor(none).isEmpty())
        assertFalse(data.hasText(null))
        assertTrue(data.captionsFor(data.formats.first { it.audio }).isEmpty())
        assertNull(high.withOptions(null, text))
        assertNull(data.nativePlan(low.copy(subtitle = "en"), true))
        assertNull(data.nativePlan(none.copy(subtitle = "es"), true))
        assertNull(data.nativePlan(low.copy(subtitle = "es"), false))
        assertNull(data.nativePlan(low.copy(subtitle = "es", autoSubtitle = true), true))
        val changed = checkNotNull(data.playableText(data.variant(720)).matchingCaption(text))
        assertEquals(cdn + "voices/hd.m3u8", changed.url)
        val option = checkNotNull(high.withOptions(null, changed))
        val selected = checkNotNull(data.nativePlan(option, true)?.captions)
        val calls = mutableListOf<String>()
        val content = selected.manifestVtt { url, _, props ->
            calls += url
            assertEquals(mapOf("Referer" to page), props)
            if (url.endsWith(".m3u8")) "#EXTM3U\n#EXTINF:1,\nhd1.vtt\n#EXT-X-ENDLIST" else webvtt
        }
        assertTrue("Hola" in content)
        assertEquals(listOf(cdn + "voices/hd.m3u8", cdn + "voices/hd1.vtt"), calls)
    }

    @Test fun changingCdnParametersRefreshesOnlyTheChosenLanguageAndProgram() {
        val old = media(expand())
        val choice = old.height(360).copy(subtitle = "es")
        val renewed = media(expand(master.replace("sd.m3u8", "sd.m3u8?edition=2")))
        assertEquals(cdn + "voices/sd.m3u8?edition=2", renewed.nativePlan(choice, true)?.captions?.url)
        val missing = media(expand(master.replace("""SUBTITLES="sd"""", """SUBTITLES="gone"""")))
        assertNull(missing.nativePlan(choice, true))
        assertTrue(missing.captionsFor(missing.height(360)).isEmpty())
    }

    @Test fun globalHumanCaptionsOverrideProgramTracksAndBeatAutomaticText() {
        fun english(name: String) = JSONObject().put("en", JSONArray().put(
            JSONObject().put("ext", "vtt").put("url", cdn + name)))
        val data = media(expand(), JSONObject().put("subtitles", english("human.vtt"))
            .put("automatic_captions", english("auto.vtt")))
        assertEquals(cdn + "human.vtt", data.playableText(null).single().url)
        val choices = data.captionsFor(data.height(720))
        assertEquals(2, choices.size)
        assertEquals(cdn + "human.vtt", choices.preferredCaption("en")?.url)
    }

    @Test fun plainDashVttIsScopedAndSegmentedOrEncapsulatedTextIsSkipped(): Unit = runBlocking {
        val mpd = """<MPD><Period>
          <AdaptationSet mimeType="video/mp4">
           <Representation height="240"><BaseURL>file.mp4</BaseURL></Representation>
          </AdaptationSet>
          <AdaptationSet mimeType="text/vtt" lang="es">
           <Label>Español</Label><Representation><BaseURL>es.vtt</BaseURL></Representation>
          </AdaptationSet>
          <AdaptationSet mimeType="text/vtt" lang="pt">
           <Representation><BaseURL>pt.vtt</BaseURL><SegmentBase/></Representation>
          </AdaptationSet>
          <AdaptationSet mimeType="application/mp4" codecs="wvtt" lang="en">
           <Representation><BaseURL>sub.mp4</BaseURL></Representation>
          </AdaptationSet>
        </Period></MPD>"""
        val rows = NativeManifests { source ->
            if (source.protocol == "dash") NativeDash.parse(source, mpd).map { it.format }
            else expand()
        }.expand(listOf(JSONObject().put("url", cdn + "clip.mpd").put("protocol", "dash"),
            JSONObject().put("url", cdn + "master.m3u8").put("protocol", "m3u8")))
        val data = media(rows)
        val format = data.height(240)
        val sub = data.captionsFor(format).single()
        assertEquals(cdn + "es.vtt", sub.url)
        assertEquals("Español", sub.label)
        assertTrue(sub.isManifestTrack)
        assertNull(data.height(360).withOptions(null, sub))
        assertEquals(webvtt, sub.manifestVtt { _, _, _ -> "\uFEFF" + webvtt })
        for (invalid in listOf("<html>", "WEBVTTfake\n\n", "WEBVTT\n\u0000")) {
            assertTrue(runCatching { sub.manifestVtt { _, _, _ -> invalid } }.exceptionOrNull() is IOException)
        }
    }

    @Test fun onlyFilteredPublicCaptionsAreOffered() {
        assertNull(manifestText("file:///sdcard/not-a-track", "en", "", emptyMap(), true))
        assertNull(manifestText(cdn + "en.vtt", "en\n", "", emptyMap(), true))
        val rows = expand(master.replace("\"es\"", "\"bad tag\""))
        assertEquals("en", media(rows).subtitles.single().language)
    }

    @Test fun strictModeAppliesOnlyAtEligibleDeclaredHostsForTextDocumentsAndPlaylists(): Unit = runBlocking {
        val youtube = "https://www.youtube.com/example/"
        val unsafe = headers + mapOf("Authorization" to "omit", "Range" to "bytes=5-25")
        for (mode in listOf(false, true)) {
            val hls = Subtitle("es", "Español", cdn + "items.m3u8", ext = "hls-vtt", headers = unsafe)
            val calls = mutableListOf<String>()
            val result = hls.manifestVtt(restricted = mode) { address, _, props ->
                calls += address
                assertFalse("Cookie" in props || "Authorization" in props || "Range" in props)
                assertEquals(if (mode && address.startsWith(youtube)) "Strict" else null, props["YouTube-Restrict"])
                if (address == hls.url)
                    "#EXTM3U\n#EXTINF:1,\n${youtube}part.vtt\n#EXTINF:1,\nlast.vtt\n#EXT-X-ENDLIST"
                else webvtt
            }
            assertTrue(result.contains("Hola"))
            assertEquals(listOf(hls.url, youtube + "part.vtt", cdn + "last.vtt"), calls)
            for (ext in listOf(DASH_TTML, DASH_TEXT)) {
                val track = hls.copy(url = youtube + "caption.xml", ext = ext)
                val plain = track.manifestVtt(restricted = mode) { _, _, props ->
                    assertEquals(if (mode) "Strict" else null, props["YouTube-Restrict"])
                    assertFalse("Cookie" in props || "Authorization" in props || "Range" in props)
                    if (ext == DASH_TTML)
                        """<tt xmlns="$DASH_TTML_NS"><body><div><p dur="1s">Hola</p></div></body></tt>"""
                    else webvtt
                }
                assertTrue(plain.contains("Hola"))
            }
        }
    }
}
