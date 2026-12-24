package org.snapseal.nativeapp

import android.view.View
import android.widget.ScrollView
import android.widget.TextView
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowOs

/** Exercise the actual stacked sheets with local documents and an injected request counter. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "es-w360dp-h792dp-port-night-xxhdpi")
class OpenMusicCollectionHostTest {
    private val album = "https://www.deezer.com/album/55"
    private val song = "https://www.deezer.com/track/15"

    @Before fun setup() {
        val app = RuntimeEnvironment.getApplication()
        app.applicationInfo.nativeLibraryDir = app.cacheDir.absolutePath
        ShadowOs.setSysconfValue(android.system.OsConstants._SC_PAGESIZE, 4096L)
    }

    private fun MainActivity.has(caption: String) = window.decorView.nodes().filterIsInstance<TextView>()
        .any { it.isShown && it.text.toString() == uiText(caption) }

    private fun MainActivity.rowFor(caption: String) = window.decorView.nodes().lastOrNull {
        it.isClickable && it.contentDescription?.contains(uiFormat("Abrir ficha de {0}", caption)) == true
    }

    private fun html(url: String, title: String, extra: String = "") = """
        <link rel="canonical" href="$url">
        <meta property="og:title" content="$title">
        $extra"""

    private fun albumPage(link: OpenMusicLink): OpenMusicPage? {
        val tracks = (1..16).joinToString(",") { id ->
            """{"name":"Flor $id","url":"/track/$id","byArtist":"Coro","duration":"PT1M30S"}"""
        }
        return openMusicPage(link, html(album, "Jardín", """
            <script type="application/ld+json">{"@type":"MusicAlbum","url":"$album","track":[$tracks]}</script>"""))
    }

    @Test fun expandingDoesNotFetchAndBackRestoresTheSameAccessibleList() = testScreen {
        val reads = mutableListOf<String>()
        assertTrue(openMusicCard(album, { fail("No automatic navigation") }) { link ->
            reads += link.url
            if (link.collection) albumPage(link) else openMusicPage(link, html(song, "Flor completa"))
        })
        render()
        assertTrue(has("Pistas de este álbum"))
        assertNotNull(rowFor("Flor 12"))
        assertNull(rowFor("Flor 15"))
        assertFalse(has("Formatos de descarga"))
        assertTrue(textView("Mostrar más pistas").performClick())
        render()
        assertFalse(has("Mostrar más pistas"))
        assertEquals(listOf(album), reads)
        val row = requireNotNull(rowFor("Flor 15"))
        assertTrue(row.isFocusable && row.height >= dp(48))
        assertTrue(row.contentDescription.contains(uiFormat("Pista {0}", "15")))
        assertTrue(row.contentDescription.contains("Coro"))
        assertTrue(row.contentDescription.contains("1:30"))
        val scroll = generateSequence(row) { it.parent as? View }.filterIsInstance<ScrollView>().first()
        scroll.scrollTo(0, scroll.getChildAt(0).height)
        val position = scroll.scrollY
        assertTrue(position > 0)
        assertTrue(row.performClick())
        render()
        assertEquals(listOf(album, song), reads)
        assertTrue(has("Flor completa"))
        assertFalse(canFinishAction(row))
        back()
        render()
        assertFalse(has("Flor completa"))
        assertSame(row, rowFor("Flor 15"))
        assertTrue(canFinishAction(row))
        assertEquals(position, scroll.scrollY)
        assertEquals(listOf(album, song), reads)
    }

    @Test fun anUntitledRowUsesItsPublicPositionAndNavigatesOnlyOnAnExplicitTap() = testScreen {
        val list = "https://play.anghami.com/playlist/514"
        val address = "https://play.anghami.com/song/15"
        val visits = mutableListOf<String>()
        val reads = mutableListOf<String>()
        assertTrue(openMusicCard(list, { visits += it }) { link ->
            reads += link.url
            if (link.collection) openMusicPage(link, html(list, "Lluvia", """
                <meta property="music:song" content="/song/14?access_token=invalid">
                <meta property="music:song" content="/song/15">"""))
            else openMusicPage(link, html(address, "Noche"))
        })
        render()
        assertTrue(has("Pistas de esta lista"))
        assertNull(rowFor(uiFormat("Pista {0}", "1")))
        assertEquals(listOf(list), reads)
        assertTrue(requireNotNull(rowFor(uiFormat("Pista {0}", "2"))).performClick())
        render()
        assertTrue(has("Noche"))
        assertTrue(visits.isEmpty())
        assertEquals(listOf(list, address), reads)
        assertFalse(has("Formatos de descarga"))
        assertTrue(window.decorView.nodes().filterIsInstance<TextView>()
            .last { it.text.toString() == uiFormat("Abrir en {0}", "Anghami") }.performClick())
        render()
        assertEquals(listOf(address), visits)
        assertFalse(has("Pistas de esta lista"))
        assertFalse(has("Noche"))
    }

    @Test fun anUnexpectedTrackIdentityKeepsTheRequestedLinkAndCannotVisitAnotherSong() = testScreen {
        val visits = mutableListOf<String>()
        val other = requireNotNull(NativeOpenMusic.link("https://www.deezer.com/track/90"))
        assertTrue(openMusicCard(album, { visits += it }) { link ->
            if (link.collection) albumPage(link) else OpenMusicPage(other, "Otro tema", "", 0)
        })
        render()
        assertTrue(requireNotNull(rowFor("Flor 12")).performClick())
        render()
        assertFalse(has("Otro tema"))
        assertTrue(has("No se pudo verificar esta ficha. Puedes abrirla en el sitio oficial."))
        assertTrue(visits.isEmpty())
        assertTrue(window.decorView.nodes().filterIsInstance<TextView>()
            .last { it.text.toString() == uiFormat("Abrir en {0}", "Deezer") }.performClick())
        assertEquals(listOf("https://www.deezer.com/track/12"), visits)
    }
}
