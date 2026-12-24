package org.snapseal.nativeapp

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NativeSegmentSelectionTest {
    private val root = "https://fixture.example.org/"
    private val source = Source(root + "index.mpd", emptyMap(), "dash")
    private fun metadata(rows: List<JSONObject>) =
        Metadata.read(JSONObject().put("formats", JSONArray(rows)), root, true)

    private fun master(other: String = "240.m3u8", language: String = "fr") = """
        #EXTM3U
        #EXT-X-STREAM-INF:BANDWIDTH=400000,RESOLUTION=320x240,AUDIO="en"
        240.m3u8
        #EXT-X-STREAM-INF:BANDWIDTH=600000,RESOLUTION=640x360,AUDIO="en"
        360.m3u8
        #EXT-X-STREAM-INF:BANDWIDTH=400000,RESOLUTION=320x240,AUDIO="fr"
        $other
        #EXT-X-STREAM-INF:BANDWIDTH=600000,RESOLUTION=640x360,AUDIO="fr"
        360.m3u8
        #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="en",LANGUAGE="en",URI="audio-en.m3u8"
        #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="fr",LANGUAGE="fr",URI="audio-fr.m3u8"
        #EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID="t1",LANGUAGE="en",URI="en.vtt"
        #EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID="t2",LANGUAGE="$language",URI="fr.vtt"
    """.trimIndent()

    private fun hls(text: String) = metadata(parseNativeHls(text, root + "main.m3u8").formats(emptyMap()))

    @Test fun repeatedVideoLaddersExposeAllOfTheirLanguagesForEachQuality() {
        val media = hls(master())
        assertEquals(2, media.variants.size)
        for (variant in media.variants) {
            assertEquals(setOf("en", "fr"), media.playableAudio(variant).map { it.language }.toSet())
            val french = media.playableAudio(variant).single { it.language == "fr" }
            val video = media.formats.single { it.selector.substringBefore('+') == variant.videoId }
            assertEquals(setOf("en", "fr"), media.captionsFor(video).map { it.language }.toSet())
            val selected = checkNotNull(video.withOptions(french, media.captionsFor(video).first { it.language == "en" }))
            val plan = checkNotNull(media.nativePlan(selected, true))
            assertEquals(root + "audio-fr.m3u8", plan.second?.source?.url)
            assertEquals(root + "en.vtt", plan.captions?.url)
        }
    }

    @Test fun oneChangedQueryOrAttributeKeepsTheGroupsSeparate() {
        for (master in listOf(master("240.m3u8?another=1"), master().replace("400000,RESOLUTION=320x240,AUDIO=\"fr\"",
            "400123,RESOLUTION=320x240,AUDIO=\"fr\""))) {
            val media = hls(master)
            for (variant in media.variants) assertEquals(listOf("en"), media.playableAudio(variant).map { it.language })
        }
        assertTrue(hls(master(language = "en")).subtitles.isEmpty())
        val explicit = hls(master().replace("AUDIO=\"en\"", "AUDIO=\"en\",SUBTITLES=\"t1\""))
        assertEquals(listOf("en"), explicit.subtitles.map { it.language })
    }

    private val movie = """
        <MPD><Period>
          <AdaptationSet mimeType="video/mp4"><Representation id="v1" height="360">
            <BaseURL>video.mp4</BaseURL></Representation></AdaptationSet>
          <AdaptationSet mimeType="video/webm"><Representation id="v2" height="240">
            <BaseURL>video.webm</BaseURL></Representation></AdaptationSet>
        </Period></MPD>
    """.trimIndent()

    private fun sound(ext: String, channels: Int, rate: Int, language: String = "es") = """
        <AdaptationSet mimeType="audio/$ext" lang="$language">
          <AudioChannelConfiguration schemeIdUri="urn:mpeg:dash:23003:3:audio_channel_configuration:2011" value="$channels"/>
          <Representation id="a$rate" bandwidth="$rate"><BaseURL>$language$rate.$ext</BaseURL></Representation>
        </AdaptationSet>
    """.trimIndent()

    private fun dash(audio: String) =
        metadata(NativeDash.parse(source, movie.replace("</Period>", audio + "</Period>")).map { it.format })

    @Test fun dashPairsAacAndOpusByVideoAndPreservesAnExplicitMultichannelSelection() {
        val media = dash(sound("mp4", 2, 128000) + sound("webm", 6, 256000) + sound("webm", 2, 96000) +
            sound("mp4", 6, 384000) + sound("webm", 2, 64000, "en"))
        assertEquals(5, media.tracks.size)
        for (video in media.formats.filterNot { it.audio }) {
            val variant = media.variants.single { it.videoId == video.selector.substringBefore('+') }
            val extension = if (video.label.endsWith("WEBM")) "WEBM" else "M4A"
            val choices = media.playableAudio(variant)
            assertEquals(choices, media.tracks.filter { video.withOptions(it, null) != null })
            assertTrue(choices.all { it.ext == extension })
            assertEquals(2, choices.count { it.language == "es" })
            val stereo = choices.first { it.language == "es" }
            assertEquals(stereo.id, video.selector.substringAfter('+'))
            val multi = choices.single { it.label.endsWith("6 canales") }
            val plan = checkNotNull(media.nativePlan(checkNotNull(video.withOptions(multi, null)), true))
            assertEquals(multi.id, plan.second?.id)
            val wrong = media.tracks.first { it.ext != extension }
            assertNull(media.nativePlan(video.copy(selector = variant.videoId + "+" + wrong.id), true))
        }
    }

    @Test fun aRefreshedDashSelectionFollowsOnlyTheMatchingContainer() {
        fun snapshot(rate: Int): Media {
            val media = dash(sound("mp4", 2, rate) + sound("webm", 2, rate / 2))
            return media.copy(clip = media.clip.copy(pageSource = "fixture"),
                formats = media.formats.map { it.copy(pageSource = "fixture") })
        }
        val before = snapshot(128000)
        val after = snapshot(160000)
        val video = before.formats.single { !it.audio && it.label.endsWith("WEBM") }
        val track = before.tracks.single { it.ext == "WEBM" }
        val choice = checkNotNull(video.withOptions(track, null))
        val resolved = checkNotNull(after.nativePlan(choice, true))
        assertEquals("webm", resolved.second?.ext)
        assertEquals(root + "es80000.webm", resolved.second?.source?.url)
        assertNull(after.nativePlan(choice.copy(pageSource = "other"), true))
    }

    @Test fun aSingleMixedPairUsesTheSameContainerInItsLabelAndTransferPlan() {
        val media = dash(sound("webm", 2, 64000))
        val mp4 = media.formats.single { it.label.startsWith("360p") }
        assertTrue(mp4.label.endsWith("MKV"))
        val track = media.tracks.single()
        val pair = checkNotNull(mp4.withOptions(track, null))
        assertEquals("webm", media.nativePlan(pair, true)?.second?.ext)
    }
}
