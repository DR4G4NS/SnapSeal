package org.snapseal.nativeapp

import android.view.View
import android.widget.TextView
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowOs

/** The menu and queue use exactly the options declared by the synthetic article. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "es-w360dp-h792dp-port-night-xxhdpi")
class NativeEmbedManualHostTest {
    private val joy = "https://joymovies.com/episode/sample/2"
    private val cima = "https://live.cima4u.tv/Video/sample.html"
    private val heights = listOf(2160, 1080, 720, 480, 360)

    @Before fun setup() {
        val app = RuntimeEnvironment.getApplication()
        app.applicationInfo.nativeLibraryDir = app.cacheDir.absolutePath
        ShadowOs.setSysconfValue(android.system.OsConstants._SC_PAGESIZE, 4096L)
    }

    private fun MainActivity.control(caption: String): View {
        val label = window.decorView.nodes().filterIsInstance<TextView>()
            .last { it.isShown && it.text.toString() == caption }
        return generateSequence<View>(label) { it.parent as? View }.first { it.isClickable }
    }

    @Test fun theExpandedDownloadMenuResolvesTheSelectedEpisodeQuality() = testScreen {
        val body = heights.joinToString("") { height ->
            """<div class="download_btn"><a href="/episode-2-${height}p.mp4">${height}p</a></div>"""
        }
        val data = requireNotNull(NativeEmbed.inspect(joy, body)?.direct)
        val media = runBlocking { checkNotNull(NativeResolver(false, false).normalize(joy, data, "native-embed", 0)) }
        choose(joy, ready = media)
        render()
        assertTrue(control("Más formatos").performClick())
        render()
        for (height in heights) assertTrue(control("${height}p · MP4").width > 0)
        assertTrue(control("480p · MP4").performClick())
        render()
        assertTrue(control("480p · MP4").isSelected)
        back()
        render()
        assertTrue(control("480p · MP4").isSelected)
        val choice = media.formats.single { it.label == "480p · MP4" }.forClip(media.clip)
        assertEquals("https://joymovies.com/episode-2-480p.mp4",
            media.nativePlan(choice, false)?.primary?.source?.url)
    }

    @Test fun theSelectedPublicServerPreservesTheArticleWhenQueued() = testScreen {
        val body = """<div class="watchSectionServers"><div class="container">
            <a data-link="https://www.youtube.com/embed/Abcd_123456">Video</a>
            <a class="active" data-link="https://ok.ru/videoembed/123456">OK</a>
            </div></div>"""
        val page = requireNotNull(NativeEmbed.inspect(cima, body))
        val media = runBlocking {
            val data = checkNotNull(NativeEmbed.resolve(page, false) { target, _ ->
                assertEquals("https://ok.ru/videoembed/123456", target.url)
                JSONObject().put("title", "Flor").put("formats", JSONArray().put(JSONObject()
                    .put("url", "https://cdn.example.org/sample.mp4").put("format_id", "v720")
                    .put("height", 720).put("protocol", "https").put("ext", "mp4")))
            })
            checkNotNull(NativeResolver(false, false).normalize(cima, data, "native-embed", 0))
        }
        choose(cima, ready = media)
        render()
        assertTrue(control("720p · MP4").width > 0)
        val choice = media.formats.first { !it.audio }.forClip(media.clip)
        val queue = Transfer("e2bdc293-17f1-45df-8b09-caf506d888fa", media.clip.title, media.clip.url, choice).encode()
        assertFalse(queue.toString().contains("cdn.example.org"))
        assertFalse(queue.toString().contains("ok.ru"))
        val saved = Transfer.decode(queue)
        assertEquals(cima, saved.url)
        assertTrue(saved.format.pageSource.startsWith("native-manual-"))
        assertEquals(720, media.nativePlan(saved.format, false)?.primary?.height)
    }
}
