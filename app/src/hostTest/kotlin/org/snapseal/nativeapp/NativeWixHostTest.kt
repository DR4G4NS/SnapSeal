package org.snapseal.nativeapp

import android.view.View
import android.widget.TextView
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowOs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "es-w360dp-h792dp-port-night-xxhdpi")
class NativeWixHostTest {
    private val sampleUrl = "https://example.org/public-film"
    private val levels = listOf(2160, 1080, 720, 480, 360)

    @Before fun setup() {
        val app = RuntimeEnvironment.getApplication()
        app.applicationInfo.nativeLibraryDir = app.cacheDir.absolutePath
        ShadowOs.setSysconfValue(android.system.OsConstants._SC_PAGESIZE, 4096L)
    }

    private fun fixture(): Media = runBlocking {
        val rows = levels.joinToString(",") {
            """{"quality":"${it}p","url":"video/film_001/${it}p/mp4/file.mp4"}"""
        }
        val body = """<wix-video data-video-info='{"videoId":"film_001","videoFormat":"mp4",
            "qualities":[$rows]}'><video aria-label="Film"></video></wix-video>"""
        val source = PageMedia.parse(body, sampleUrl).single()
        check(source.wix.size == levels.size)
        requireNotNull(NativeResolver(false, false).declaredPage(sampleUrl, listOf(source)))
    }

    private fun MainActivity.rowFor(text: String): View {
        val label = window.decorView.nodes().filterIsInstance<TextView>()
            .last { it.text.toString() == text && it.isShown }
        return generateSequence<View>(label) { it.parent as? View }.first { it.isClickable }
    }

    private fun MainActivity.tap(text: String) {
        assertTrue(rowFor(text).performClick())
        render()
    }

    @Test fun expandedDownloadMenuRetainsTheWixQualityWhenCollapsed() = testScreen {
        val media = fixture()
        choose(sampleUrl, ready = media)
        render()
        tap("Más formatos")
        for (height in levels) assertTrue(rowFor("${height}p · MP4").width > 0)
        tap("480p · MP4")
        assertTrue(rowFor("480p · MP4").isSelected)
        back()
        render()
        assertTrue(rowFor("480p · MP4").isSelected)
        val chosen = media.formats.single { !it.audio && it.label == "480p · MP4" }.forClip(media.clip)
        assertTrue(media.nativePlan(chosen, false)?.primary?.source?.url?.endsWith("/480p/mp4/file.mp4") == true)
    }

    @Test fun visiblePlaybackPreferenceSelectsTheCorrespondingWixStream() = testScreen {
        val media = fixture()
        playbackSettings()
        render()
        tap("Calidad de reproducción")
        tap(qualityCaption(480))
        assertEquals(480, playbackHeight)
        val levels = media.variants.separateSources(media.streams.first())
        assertTrue(levels.forHeight(playbackHeight)?.streams?.single()?.url?.endsWith("/480p/mp4/file.mp4") == true)
    }
}
