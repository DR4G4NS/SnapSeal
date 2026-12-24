package org.snapseal.nativeapp

import android.view.View
import android.widget.TextView
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowOs

/** An injected document drives the real chooser. No provider, player or download is started. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "es-w360dp-h792dp-port-night-xxhdpi")
class OpenMusicAnghamiHostTest {
    private val address = "https://play.anghami.com/video/132456"
    private val file = "https://media.anghami.com/public/flower.mp4"
    private val widget = "https://play.anghami.com/embed/video/132456"

    @Before fun setup() {
        val app = RuntimeEnvironment.getApplication()
        app.applicationInfo.nativeLibraryDir = app.cacheDir.absolutePath
        ShadowOs.setSysconfValue(android.system.OsConstants._SC_PAGESIZE, 4096L)
    }

    private fun MainActivity.actionFor(caption: String): View? {
        val label = window.decorView.nodes().filterIsInstance<TextView>()
            .lastOrNull { it.text.toString() == uiText(caption) && it.isShown } ?: return null
        return generateSequence<View>(label) { it.parent as? View }.firstOrNull { it.isClickable }
    }

    private fun html(source: String) = """
        <link rel="canonical" href="$address">
        <meta property="og:title" content="Flower">
        <meta name="twitter:player" content="$widget?autoplay=1">
        <main data-video-id="132456"><a download data-height="720" href="$source">Film</a></main>"""

    @Test fun anExplicitFileOpensTheFormatSelectorFromOneDocument() = testScreen {
        var count = 0
        assertTrue(openMusicCard(address, { fail("No automatic navigation") }) { link ->
            count++
            openMusicPage(link, html(file))
        })
        render()
        assertNotNull(actionFor("Abrir reproductor oficial"))
        assertNull(actionFor("Escuchar avance"))
        assertTrue(requireNotNull(actionFor("Formatos de descarga")).performClick())
        render()
        assertNotNull(actionFor("720p · MP4"))
        assertEquals(1, count)
    }

    @Test fun aSampleKeepsTheOfficialPlayerOutOfTheDownloadQueue() = testScreen {
        val visits = mutableListOf<String>()
        assertTrue(openMusicCard(address, { visits.add(it) }) { link ->
            openMusicPage(link, html(file.replace("/public/", "/preview/")))
        })
        render()
        assertTrue(visits.isEmpty())
        assertNull(actionFor("Formatos de descarga"))
        assertNull(actionFor("Escuchar avance"))
        assertTrue(requireNotNull(actionFor("Abrir reproductor oficial")).performClick())
        render()
        assertEquals(listOf(widget), visits)
    }

    @Test fun anAuthorizedEpisodeOffersOnlinePlaybackAndDownloadWithoutAutoStarting() = testScreen {
        val episode = "https://play.anghami.com/episode/454715"
        val source = """<script type="application/ld+json">{"@type":"PodcastEpisode",
            "url":"$episode","name":"Planeta","allowDownload":true,
            "audio":{"@type":"AudioObject","contentUrl":"https://media.anghami.com/audio/planet.mp3"}}
            </script>"""
        var calls = 0
        assertTrue(openMusicCard(episode, { fail("No automatic navigation") }) { link ->
            calls++
            openMusicPage(link, source)
        })
        render()
        assertTrue(requireNotNull(actionFor("Reproducir en línea")).isEnabled)
        assertNull(actionFor("Escuchar avance"))
        assertTrue(requireNotNull(actionFor("Formatos de descarga")).performClick())
        render()
        assertNotNull(actionFor("Descargar"))
        assertEquals(1, calls)
    }

    @Test fun aPlaybackHintWithoutAnAuthorizedEpisodeFileShowsOnlyTheOfficialPlayer() = testScreen {
        val episode = "https://play.anghami.com/episode/454715"
        val source = """<link rel="canonical" href="$episode"><h1>Planeta</h1>
            <iframe src="https://play.anghami.com/embed/episode/454715"></iframe>
            <audio src="https://media.anghami.com/audio/planet.mp3"></audio>"""
        assertTrue(openMusicCard(episode, { fail("No automatic navigation") }) { link ->
            openMusicPage(link, source)
        })
        render()
        assertNull(actionFor("Reproducir en línea"))
        assertNull(actionFor("Escuchar avance"))
        assertNull(actionFor("Formatos de descarga"))
        assertNotNull(actionFor("Abrir reproductor oficial"))
    }
}
