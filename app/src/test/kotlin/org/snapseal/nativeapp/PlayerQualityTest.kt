package org.snapseal.nativeapp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class PlayerQualityTest {
    private fun stream(label: String) = VideoVariant(label,
        listOf(Source("https://example.org/$label", emptyMap(), "https")))

    @Test fun choosesNearestAvailableAtOrBelowThePreferenceInAnyOrder() {
        val levels = listOf(stream("720p"), stream("360p"), stream("1440p"), stream("1080p"))
        assertSame(levels[0], levels.forHeight(720))
        assertSame(levels[0], levels.reversed().forHeight(900))
        assertSame(levels[2], levels.forHeight(2160))
        assertSame(levels[1], levels.forHeight(144))
    }

    @Test fun automaticOrMalformedResolutionsCannotForceAnEmptySource() {
        val sources = listOf(stream("Original"), stream("Auto"), stream("360p60"),
            stream("-1p"), stream("999999p"), VideoVariant("720p", emptyList()))
        assertNull(sources.forHeight(720))
        assertNull((sources + stream("480p")).forHeight(0))
        assertNull((sources + stream("480p")).forHeight(Int.MAX_VALUE))
        assertEquals("480p", (sources + stream("480p")).forHeight(720)?.label)
    }

    @Test fun mediaProtocolsIdentifyExtensionlessManifestsWithoutReadingQueryStrings() {
        val dash = Source("https://example.org/api/manifest/dash/sample", emptyMap(), "dash")
        assertEquals("application/dash+xml", dash.manifestMime())
        assertEquals("application/x-mpegURL", dash.copy(protocol = "m3u8_native").manifestMime())
        val direct = dash.copy(url = "https://example.org/video?ref=main.mpd", protocol = "https")
        assertNull(direct.manifestMime())
        assertNull(direct.copy(protocol = "http_dash_segments").manifestMime())
        assertEquals("application/dash+xml", direct.copy(url = "https://example.org/MAIN.MPD?k=1").manifestMime())
    }

    @Test fun oneManifestUsesMedia3LevelsAndDifferentUrlsRemainSelectable() {
        val manifest = Source("https://example.org/manifest", emptyMap(), "dash")
        val levels = listOf(VideoVariant("720p", listOf(manifest, manifest)),
            VideoVariant("360p", listOf(manifest, manifest)))
        assertEquals(emptyList<VideoVariant>(), levels.separateSources(manifest))
        assertSame(levels, levels.separateSources(null))
        val other = levels + stream("144p")
        assertSame(other, other.separateSources(manifest))
        val external = levels + VideoVariant("480p", listOf(manifest, stream("audio").streams.single()))
        assertSame(external, external.separateSources(manifest))
        val direct = listOf(stream("360p"), stream("720p"))
        assertSame(direct, direct.separateSources(direct.first().streams.first()))
    }

    @Test fun audioLanguageCanChangeInPlaceOnlyInsideTheSameManifest() {
        val dash = Source("https://example.org/manifest", emptyMap(), "dash")
        val other = Source("https://example.org/audio.m4a", emptyMap(), "https")
        val media = Media(Clip("https://example.org/watch", "Clip"), emptyList(), listOf(dash, dash), dash)
        val first = AudioTrack("en", "English", dash, "1")
        val second = AudioTrack("es", "Spanish", dash, "2")
        assertEquals(true, media.singleAudioManifest(null, first, second))
        assertEquals(true, media.singleAudioManifest(null, first, null))
        assertEquals(false, media.singleAudioManifest(null, first, second.copy(source = other)))
        assertEquals(false, media.singleAudioManifest(null, first.copy(source = other), second))
        assertEquals(false, media.copy(audioStream = other).singleAudioManifest(null, null, second))
        assertEquals(false, media.singleAudioManifest(stream("360p"), first, second))
    }

    @Test fun qualityDescriptionsMatchTheSourceThresholds() {
        assertEquals("Automática", qualityName(0))
        assertEquals("Ahorro de datos", qualityName(360))
        assertEquals("Media", qualityName(480))
        assertEquals("Alta", qualityName(720))
        assertEquals("Muy alta", qualityName(1080))
        assertEquals("Muy alta", qualityName(2160))
    }
}
