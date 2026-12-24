package org.snapseal.nativeapp

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NativeSocialDashTest {
    private val instagram = "https://www.instagram.com/p/Item_1/"
    private val facebook = "https://www.facebook.com/Example/videos/56789/"
    private val cdn = "https://video.example.fbcdn.net"
    private val mpd = """
        <MPD type="static" mediaPresentationDuration="PT5S"><Period>
          <AdaptationSet mimeType="video/mp4" codecs="avc1.4d401f">
            <Representation height="1080" width="1920" id="v1" bandwidth="1200000">
              <BaseURL>$cdn/clip.mp4?rev=one&amp;v=2</BaseURL>
              <SegmentBase indexRange="901-999"><Initialization range="0-900"/></SegmentBase>
            </Representation>
          </AdaptationSet>
          <AdaptationSet mimeType="audio/mp4" lang="es" codecs="mp4a.40.2">
            <Representation id="a1" bandwidth="128000"><BaseURL>$cdn/sound.m4a?rev=one</BaseURL></Representation>
          </AdaptationSet>
          <AdaptationSet mimeType="text/vtt" lang="es">
            <Representation id="s1"><BaseURL>$cdn/subtitles.vtt</BaseURL></Representation>
          </AdaptationSet>
          <AdaptationSet mimeType="text/vtt" lang="fr">
            <Representation id="s2"><BaseURL>https://other.invalid/other.vtt</BaseURL></Representation>
          </AdaptationSet>
        </Period></MPD>""".trimIndent()

    private fun read(url: String, body: JSONObject) = NativeSocial.parse(url, """
        <html><head><title>Ejemplo local</title><meta property="og:url" content="$url"></head>
        <body><script type="application/json">$body</script></body></html>""".trimIndent())
    private fun instagramPost(xml: String) = JSONObject().put("code", "Item_1").put("video_dash_manifest", xml)
    private fun video(url: String, post: JSONObject) = runBlocking {
        val doc = checkNotNull(read(url, post))
        checkNotNull(NativeResolver(true, false).normalize(url, doc, "native-social", 0))
    }

    @Test fun instagramJoinsOnlyTheDeclaredStreamsAndKeepsStableIdsAfterExpiry() {
        val before = video(instagram, instagramPost(mpd))
        val after = video(instagram, instagramPost(mpd.replace("rev=one", "rev=two")))
        val hd = before.formats.first { !it.audio }
        assertEquals(before.formats.map { it.selector }, after.formats.map { it.selector })
        assertEquals(listOf("$cdn/clip.mp4?rev=one&v=2", "$cdn/sound.m4a?rev=one"),
            hd.selector.split('+').map { before.nativeStreams.getValue(it).source.url })
        assertEquals(2, after.nativeStreams.size)
        assertTrue(after.nativeStreams.values.all { "rev=two" in it.source.url && it.direct })
        assertEquals(listOf("es"), before.captionsFor(hd).map { it.language })
        assertEquals("$cdn/subtitles.vtt", before.captionsFor(hd).single().url)
        assertEquals("es", before.tracks.single().language)
        assertNotNull(manifestScope(hd.selector))
    }

    @Test fun instagramCanPublishTheSameStaticManifestUnderDashInfo() {
        val flat = video(instagram, instagramPost(mpd))
        val info = JSONObject().put("video_dash_manifest", mpd)
        val nested = JSONObject().put("code", "Item_1").put("dash_info", info)
        val media = video(instagram, nested)
        assertEquals(flat.formats.map { it.selector }, media.formats.map { it.selector })
        assertEquals(flat.nativeStreams.keys, media.nativeStreams.keys)
        assertEquals(2, media.nativeStreams.size)
        info.put("video_dash_manifest", mpd.replace("<Period>", "<Period><ContentProtection/>"))
        assertThrows(ProtectedMedia::class.java) { read(instagram, nested) }
    }

    @Test fun facebookLegacyDashAndProgressiveAreIndependentPrograms() {
        for (key in listOf("dash_manifest", "dashManifest", "dash_manifest_xml_string")) {
            val data = JSONObject().put(key, mpd).put("browser_native_sd_url", "$cdn/sd.mp4").put("sd_height", 360)
            val post = JSONObject().put("id", "56789").put("videoDeliveryLegacyFields", data)
            val media = video(facebook, post)
            val sd = media.formats.single { !it.audio && !it.selector.startsWith("ssm.") }
            val hd = media.formats.single { !it.audio && it.selector.startsWith("ssm.") }
            assertFalse('+' in sd.selector)
            assertTrue(media.captionsFor(sd).isEmpty())
            assertTrue('+' in hd.selector)
            assertEquals(1, media.captionsFor(hd).size)
            assertEquals(3, media.nativeStreams.size)
        }
    }

    @Test fun multipleCarouselVideosMayReuseTheSameRepresentationIds() {
        val items = JSONArray().put(instagramPost(mpd).put("media_type", 2))
            .put(JSONObject().put("media_type", 1).put("display_url", "$cdn/thumb.jpg"))
            .put(instagramPost(mpd.replace("/clip.", "/third.")).put("media_type", 2))
        val album = video(instagram, JSONObject().put("code", "Item_1").put("carousel_media", items))
        assertEquals(listOf(1, 3), album.parts.map { it.clip.itemIndex })
        val groups = album.parts.map { part -> part.nativeStreams.keys.map(::manifestScope).distinct().single() }
        assertNotNull(groups.first())
        assertNotEquals(groups.first(), groups.last())
        assertTrue(album.parts.last().nativeStreams.values.any { "third.mp4" in it.source.url })
    }

    @Test fun unsuitableDashMayOnlyLeaveAnExplicitIndependentProgressiveFile() {
        for (bad in listOf(mpd.replace("static", "dynamic"), "<MPD>invalid",
            mpd.replace("$cdn/sound", "https://outside.invalid/sound"), mpd.replace("clip.mp4", "clip.m4s"),
            mpd.replace("rev=one", "session=credential"), mpd.replace("sound.m4a", "sound.webm"),
            mpd.replace("<SegmentBase indexRange=\"901-999\"><Initialization range=\"0-900\"/></SegmentBase>",
                """<SegmentList duration="5"><Initialization sourceURL="init.mp4"/><SegmentURL media="part.m4s"/></SegmentList>"""))) {
            val post = instagramPost(bad)
            assertNull(read(instagram, post))
            val media = video(instagram, post.put("video_url", "$cdn/full.mp4"))
            assertEquals("$cdn/full.mp4", media.nativeStreams.values.single().source.url)
        }
    }

    @Test fun protectedOrRestrictedPostsStopBeforeTheProgressiveFallback() {
        for (xml in listOf(mpd.replace("<Period>", "<Period><ContentProtection/>"),
            mpd.replace("avc1.", "encv."), mpd.replace("<Representation ", "<Representation encrypted=\"true\" "))) {
            val data = instagramPost(xml).put("video_url", "$cdn/progressive.mp4")
            assertThrows(ProtectedMedia::class.java) { read(instagram, data) }
            val legacy = JSONObject().put("dash_manifest_xml_string", xml).put("hd_src", "$cdn/progressive.mp4")
            assertThrows(ProtectedMedia::class.java) {
                read(facebook, JSONObject().put("id", "56789").put("videoDeliveryLegacyFields", legacy))
            }
        }
        assertThrows(ProtectedMedia::class.java) { read(instagram, instagramPost(mpd).put("allow_download", false)) }
    }

    @Test fun explicitlySilentCarouselChildrenNeverOfferAudioConversions() {
        fun part(n: Int) = JSONObject().put("media_type", 2).put("video_url", "$cdn/part-$n.mp4")
            .put("original_width", 640).put("original_height", 640)
        val items = JSONArray().put(part(1).put("has_audio", false)).put(part(2).put("has_audio", true))
            .put(part(3).put("is_muted", true))
        val album = video(instagram, JSONObject().put("code", "Item_1").put("carousel_media", items))
        val silent = album.parts.first()
        assertEquals(3, album.parts.size)
        assertTrue(silent.nativeStreams.values.single().video)
        assertFalse(silent.nativeStreams.values.single().audio)
        assertTrue(silent.formats.single().label.endsWith("Sin audio"))
        assertTrue(silent.additional.isEmpty())
        assertNotNull(silent.nativePlan(silent.formats.single(), true))
        for (sound in album.parts.drop(1)) {
            assertTrue(sound.nativeStreams.values.single().audio)
            assertTrue(sound.formats.any { it.mp3 })
            assertTrue(sound.additional.any { it.conversion == "opus" })
        }
    }

    @Test fun silentReelKeepsProgressiveAndDeclaredVideoWithoutInventingAudio() {
        val silentMpd = mpd.substringBefore("""<AdaptationSet mimeType="audio/mp4"""") + "</Period></MPD>"
        val record = instagramPost(silentMpd).put("has_audio", false).put("video_url", "$cdn/direct.mp4")
            .put("original_height", 720)
        val media = video(instagram, record)
        assertEquals(2, media.formats.size)
        assertTrue(media.formats.all { !it.audio && it.label.endsWith("Sin audio") })
        assertTrue(media.additional.isEmpty())
        assertTrue(media.nativeStreams.values.all { it.video && !it.audio })
        assertNull(media.audioStream)
    }

    @Test fun suggestionsAndAnUnrelatedPostNeverSupplyAStream() {
        val body = JSONObject().put("suggestions", JSONArray().put(instagramPost(mpd)))
            .put("post", instagramPost(mpd).put("code", "Someone_else"))
        assertNull(read(instagram, body))
    }
}
