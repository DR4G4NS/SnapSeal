package org.snapseal.nativeapp

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerManifestSelectionTest {
    private val a = Source("https://example.org/a", emptyMap(), "dash")
    private val b = a.copy(url = "https://example.org/b")
    private val first = "aaaaaaaaaaaaaaaa"
    private val second = "bbbbbbbbbbbbbbbb"
    private val high = VideoVariant("720p", listOf(a, a), first, "hi")
    private val low = VideoVariant("360p", listOf(a, a), first, "lo")
    private val other = VideoVariant("480p", listOf(b, b), second, "alt")
    private val es = AudioTrack("es-MX", "Español", a, "ssm.$first.dash-3-a-2")
    private val en = AudioTrack("en", "English", b, "ssm.$second.dash-2-en")
    private val media = Media(Clip("https://example.org/page", "Clip"), emptyList(), high.streams, a,
        listOf(high, other, low), tracks = listOf(es, en), playbackProgram = first, playbackVideo = "hi")

    @Test fun onlyRenditionsOfTheSameProgramShareTheExistingPlayerSource() {
        assertTrue(media.sameVideoManifest(null, low))
        assertTrue(media.sameVideoManifest(low, high))
        assertTrue(media.sameVideoManifest(low, null))
        assertTrue(media.sameVideoManifest(high, low.copy(streams = listOf(a))))
        assertFalse(media.sameVideoManifest(high, other))
        assertFalse(media.sameVideoManifest(high, low.copy(program = second)))
        assertFalse(media.sameVideoManifest(high, low.copy(streams = listOf(a, b))))
        assertFalse(media.sameVideoManifest(high, low.copy(streams = listOf(a.copy(headers = mapOf("Accept" to "video/*"))))))
        val file = high.copy(streams = listOf(a.copy(protocol = "https")))
        assertFalse(media.sameVideoManifest(file, file.copy(label = "480p")))
    }

    @Test fun changingSubtitleOrLanguageGroupsRequiresRebindingEvenOnTheSameHost() {
        val text = Subtitle("es", "Español", "https://example.org/es.vtt", videos = setOf("lo"))
        assertFalse(media.copy(subtitles = listOf(text)).sameVideoManifest(high, low))
        assertFalse(media.copy(tracks = listOf(es.copy(videos = setOf("hi")))).sameVideoManifest(high, low))
        val hls = a.copy(protocol = "m3u8_native")
        val hlsVideo = high.copy(streams = listOf(hls, b))
        assertTrue(media.sameVideoManifest(hlsVideo, hlsVideo.copy(label = "480p")))
    }

    @Test fun aMissingLanguageDoesNotLeakAcrossManifestsOrEraseThePreference() {
        assertNull(media.audioForQuality(es, other, "es-MX"))
        assertSame(es, media.audioForQuality(null, low, "es-MX"))
        assertSame(en, media.audioForQuality(null, other, "en-US"))
        assertNull(media.audioForQuality(null, high, null))
        val regional = es.copy(source = b, language = "es-419", id = "ssm.$second.dash-2-es")
        val available = media.copy(tracks = media.tracks + regional)
        assertSame(regional, available.audioForQuality(es, other, "es-MX"))
        assertSame(es, available.audioForQuality(regional, high, "es-MX"))
    }

    @Test fun scopedDashAudioPrefersItsRepresentationAndRejectsAnUnrelatedLanguage() {
        val wrong = PlayerTrackKey("1", "es-MX", "Narración", 1)
        val exact = PlayerTrackKey("a-2", "es-MX", null, 0)
        val missing = exact.copy(language = null)
        val merged = exact.copy(id = "1:a-2")
        assertSame(exact, listOf(wrong, exact).matchAudio(es) { it })
        assertSame(merged, listOf(wrong, merged).matchAudio(es) { it })
        assertSame(missing, listOf(missing).matchAudio(es) { it })
        assertNull(listOf(exact.copy(language = "pt")).matchAudio(es) { it })
        assertNull(listOf(missing).matchAudio(en) { it })
        assertSame(exact, listOf(exact).matchAudio(es.copy(id = "hls-3")) { it })
    }
}
