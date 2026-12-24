package org.snapseal.nativeapp

import org.junit.Assert.*
import org.junit.Test

class YouTubeChoicesTest {
    private fun video(height: Int, ext: String = "MP4") =
        Format("${height}p · $ext", "$height-$ext", false, 1_004_000)
    private val music = listOf(70, 128, 160, 192, 256, 320).map {
        Format("MP3 · $it kbps", "audio", true, 500_000, true, it)
    }
    private val original = Format("M4A · 128 kbps", "a", true)
    private val options = listOf(video(720, "WEBM"), video(1080), video(360), video(720), video(144), original) + music
    private val table = YouTubeChoices(options)

    @Test fun quickChoicesPreferOriginalAudioAndMp4ButKeepAllAlternativesReachable() {
        val compact = table.sections(false, null)
        assertEquals(listOf(original, music.last()), compact[0].options)
        assertEquals(listOf(video(360), video(720)), compact[1].options)
        val all = table.sections(true, video(720, "WEBM"))
        assertEquals(options.size, all.sumOf { it.options.size })
        assertEquals(options.toSet(), all.flatMap { it.options }.toSet())
        assertEquals(listOf(144, 360, 720, 1080).map { video(it) }, all[1].options)
        assertTrue(video(720, "WEBM") in all.last().options)
        assertEquals(music.first(), table.sections(false, music.first()).first().options.last())
    }

    @Test fun aRequestedPreferenceMustMatchARealVariant() {
        val only = YouTubeChoices(listOf(video(1080), music.first()))
        for (option in QualityPreference.quick) assertNull(only.match(option))
        assertEquals(video(1080), only.match(QualityPreference.VIDEO_1080))
        assertEquals(music.first(), only.match(QualityPreference.MP3_70))
        assertNull(only.match(QualityPreference.VIDEO_1440))
        assertNull(only.match(QualityPreference.MP3_128))
        assertEquals(listOf(video(1080)), only.sections(false, null).last().options)
        assertEquals(1, YouTubeChoices(listOf(original)).sections(false, null).size)
        assertEquals("Rápido (360p)", table.presentation(video(360), FormatDetails(), "es").first)
        assertEquals("High quality (720p)", table.presentation(video(720), FormatDetails(), "en").first)
        assertEquals("MP3 clássico (320K)", table.presentation(music.last(), FormatDetails(), "pt-BR").first)
        assertEquals("720p · WEBM", table.presentation(video(720, "WEBM"), FormatDetails(), "es").first)
    }
}
