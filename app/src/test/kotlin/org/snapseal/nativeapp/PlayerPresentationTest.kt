package org.snapseal.nativeapp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerPresentationTest {
    private val current = PlayEntry(clip = Clip("https://example.org/a", "Uno"))
    private val other = PlayEntry(clip = Clip("https://example.org/b", "Dos"))

    @Test fun pageDoesNotRestoreForAReplacedQueueEvenWhenTheUrlMatches() {
        val page = PlayerPage(current, music = false, lyrics = false, fullscreen = true, automatic = false,
            previousOrientation = -1, video = VideoPage(4, true, false, DetailsPage("CHAPTERS", 20, 44)))
        assertTrue(page.matches(current, false))
        assertFalse(page.matches(current, true))
        assertFalse(page.matches(other, false))
        assertFalse(page.matches(PlayEntry(clip = current.clip), false))
        assertFalse(page.matches(null, false))
    }

    @Test fun fullScreenOrientationUsesVisibleDimensions() {
        assertTrue(landscapeVideo(1920, 1080, 1f))
        assertTrue(landscapeVideo(720, 800, 1.5f))
        assertFalse(landscapeVideo(1280, 800, .5f))
        assertFalse(landscapeVideo(1080, 1920, 1f))
        assertFalse(landscapeVideo(720, 720, 1f))
        assertFalse(landscapeVideo(0, 0, 1f))
        assertFalse(landscapeVideo(720, 0, 1f))
        assertFalse(landscapeVideo(1280, 720, Float.NaN))
    }

    @Test fun mixedAndPrivateQueuesHaveNoBatchOrAutomaticDiscoveryControls() {
        val all = listOf(DetailSection.QUEUE, DetailSection.RELATED, DetailSection.CHAPTERS)
        assertEquals(all, detailSections(listOf(current, other), true, true))
        assertEquals(listOf(DetailSection.RELATED), detailSections(listOf(current), true, false))
        val hidden = PlayEntry(clip = other.clip, recordHistory = false)
        assertEquals(listOf(DetailSection.RELATED), detailSections(listOf(current, hidden), true, false))
        assertEquals(listOf(DetailSection.CHAPTERS), detailSections(listOf(hidden, current), false, true))
        assertTrue(detailSections(listOf(hidden), false, false).isEmpty())
        val file = Transfer("example", "Local", "", Format("WAV", "best", true))
        assertEquals(listOf(DetailSection.RELATED), detailSections(listOf(current, PlayEntry(local = file)), true, false))
    }

    @Test fun chapterAtExactEdgesAndAfterSeekBack() {
        val chapters = listOf(Chapter("Intro", 500), Chapter("Parte 1", 900), Chapter("Parte 2", 5000))
        assertEquals(-1, chapters.playingChapter(0))
        assertEquals(0, chapters.playingChapter(500))
        assertEquals(1, chapters.playingChapter(4999))
        assertEquals(2, chapters.playingChapter(5000))
        assertEquals(2, chapters.playingChapter(Long.MAX_VALUE))
        assertEquals(0, chapters.playingChapter(620))
        assertEquals(-1, emptyList<Chapter>().playingChapter(0))
    }

    @Test fun coverGestureKeepsVerticalScrollAndIgnoresSmallDrags() {
        assertEquals(1, coverDirection(-175f, 20f, 480, 2f, 310))
        assertEquals(-1, coverDirection(100f, 20f, 480, 2f, 180))
        assertEquals(0, coverDirection(100f, 20f, 480, 2f, 310))
        assertEquals(0, coverDirection(-250f, 300f, 480, 2f, 120))
        assertEquals(0, coverDirection(-260f, 219f, 480, 2f, 120))
        assertEquals(0, coverDirection(-8f, 4f, 480, 2f, 50))
        assertEquals(0, coverDirection(-200f, 4f, 0, 2f, 50))
        assertEquals(0, coverDirection(Float.NaN, 4f, 480, 2f, 50))
    }
}
