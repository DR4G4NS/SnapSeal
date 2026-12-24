package org.snapseal.nativeapp

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class HlsSelectionTest {
    private val page = "https://example.net/film"
    private val master = "https://example.net/master.m3u8"
    private fun track(id: String, isAudio: Boolean, manifest: String = master) =
        JSONObject().put("format_id", id).put("manifest_url", manifest)
            .put("url", "https://example.net/$id.m3u8")
            .put("protocol", "m3u8_native").put("ext", "mp4").also {
                if (isAudio) it.put("vcodec", "none").put("language", "ENG")
                else it.put("height", 1080)
            }

    private fun media(vararg formats: JSONObject) =
        Metadata.read(JSONObject().put("formats", JSONArray(formats.toList())), page, true)

    @Test fun liveHlsIsPlayableWithoutOfferingAnEndlessFile() {
        val live = Metadata.read(JSONObject().put("is_live", true).put("formats",
            JSONArray().put(track("hls", false)).put(track("http", false).put("protocol", "https"))), page, true)
        assertTrue(live.clip.live)
        assertEquals("https://example.net/hls.m3u8", live.streams.single().url)
        assertFalse(live.formats.any { it.selector == "http" })
        assertFalse(decodeClip(live.clip.encodeClip()).live)
    }

    @Test fun unwrapsHlsAudioWhenCodecsAreAbsentInTheSameManifest() {
        val source = media(track("audio-ENG", true), track("1080", false))
        assertEquals("1080+audio-ENG", source.formats.first().selector)
        assertEquals(source.streams, source.variants.single().streams)
        assertEquals(2, source.streams.size)
        assertEquals("https://example.net/audio-ENG.m3u8", source.streams.last().url)
        assertNotNull(source.formats.first().withOptions(source.tracks.single(), null))
    }

    @Test fun videoOnlyTracksPreferMatchingSegmentedAudioAndKeepManualSelection() {
        val progressive = track("whole", true).put("protocol", "https").put("ext", "m4a")
        val split = track("segmented", true).put("ext", "m4a")
        val video = track("picture", false).put("acodec", "none")
        val spanish = track("es", true).put("language", "es").put("ext", "m4a")
        val data = media(progressive, spanish, split, video)
        assertEquals("picture+segmented", data.formats.first().selector)
        val selected = data.formats.first().withOptions(data.tracks.single { it.language == "es" }, null)
        assertEquals("picture+es", selected?.selector)
        val different = media(progressive, spanish, video)
        assertEquals("picture+whole", different.formats.first().selector)
        val other = media(progressive, track("unrelated", true, "https://example.org/other.m3u8"), video)
        assertEquals("picture+whole", other.formats.first().selector)
    }

    @Test fun duplicateLanguagesAcrossGroupsRemainSelectableWithoutCrossingPrograms() {
        val doc = """#EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="low",NAME="English",LANGUAGE="en",URI="en1.m3u8",DEFAULT=YES
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="low",NAME="Español",LANGUAGE="es",URI="es1.m3u8"
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="high",NAME="English",LANGUAGE="en",URI="en2.m3u8",DEFAULT=YES
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="high",NAME="Español",LANGUAGE="es",URI="es2.m3u8"
            #EXT-X-STREAM-INF:BANDWIDTH=100000,RESOLUTION=640x360,AUDIO="low"
            sd.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=500000,RESOLUTION=1280x720,AUDIO="high"
            hd.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=750000,RESOLUTION=1920x1080
            muxed.m3u8
        """.trimIndent()
        val data = media(*parseNativeHls(doc, master).formats(emptyMap()).toTypedArray())
        assertEquals(4, data.tracks.size)
        assertTrue(data.playableAudio(null).isEmpty())
        assertNull(data.defaultAudio(null))
        assertEquals(1, data.streams.size)
        for ((height, suffix) in listOf(360 to "1", 720 to "2")) {
            val variant = data.variants.single { it.label == "${height}p" }
            val format = data.formats.first { it.label.startsWith("${height}p") }
            val offered = data.playableAudio(variant)
            assertEquals(2, offered.size)
            assertEquals("https://example.net/en$suffix.m3u8", data.defaultAudio(variant)?.url)
            val spanish = offered.single { it.language == "es" }
            assertEquals("https://example.net/es$suffix.m3u8", spanish.source.url)
            val chosen = checkNotNull(format.withOptions(spanish, null))
            assertEquals(spanish.id, data.nativePlan(chosen, true)?.second?.id)
            val wrong = data.tracks.single { it.language == "es" && it != spanish }
            assertNull(format.withOptions(wrong, null))
            assertNull(data.nativePlan(format.copy(selector = variant.videoId + "+" + wrong.id), true))
        }
    }

    @Test fun neverPairsAnAmbiguousHlsVariantWithUnrelatedOrDuplicateAudio() {
        val separate = media(track("dub", true, "https://example.net/another.m3u8"), track("v", false))
        assertEquals(1, separate.streams.size)
        assertEquals("v", separate.formats.first().selector)
        val titled = media(track("dub", true), track("v", false).put("acodec", "mp4a.40.2"))
        assertEquals(1, titled.streams.size)
        val one = media(track("same", true), track("same", false))
        assertEquals(1, one.streams.size)
        assertTrue(one.nativeStreams.getValue("same").video)
        val reversed = media(track("same", false), track("same", true))
        assertEquals(one.formats, reversed.formats)
        assertEquals(one.nativeStreams, reversed.nativeStreams)
        assertFalse(one.formats.any { '+' in it.selector })
    }
}
