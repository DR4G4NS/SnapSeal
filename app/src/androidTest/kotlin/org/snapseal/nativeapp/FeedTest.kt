package org.snapseal.nativeapp

import android.os.SystemClock
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.ListView
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FeedTest {
    private val inst get() = InstrumentationRegistry.getInstrumentation()
    private val args get() = InstrumentationRegistry.getArguments()

    private fun ActivityScenario<MainActivity>.waitFor(hint: String, timeout: Long = 6000,
                                                         check: (MainActivity) -> Boolean) {
        val end = SystemClock.elapsedRealtime() + timeout
        var found = false
        while (!found && SystemClock.elapsedRealtime() < end) {
            SystemClock.sleep(120)
            onActivity { found = check(it) }
        }
        assertTrue(hint, found)
    }

    private fun ActivityScenario<MainActivity>.capture(name: String) {
        if (args.getString("screenshots") != "true") return
        SystemClock.sleep(600)
        inst.waitForIdleSync()
        onActivity { it.captureTestView(name) }
    }

    @Test fun typingPastingAndClearingReuseTheSameScrollContainer() {
        val prefs = inst.targetContext.prefs
        val history = prefs.getString("searches", null)
        val before = inst.targetContext.app.queue.items.value.map { it.id }
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            s.onActivity { a ->
                a.search()
                val input = a.window.decorView.match { it is EditText && it.hint == a.uiText("Buscar o pegar enlace") } as EditText
                for (value in listOf("B", "Bl", "Ble", "Blender", "Bl", "")) input.setText(value)
                input.setText("https://example.org/watch?v=x")
                assertNotNull(a.controlNamed(a.uiText("Abrir enlace")))
                input.append(" https://example.org/other.mp4")
                assertNotNull(a.controlNamed(a.uiText("Descargar 2 enlaces")))
                a.press(a.uiText("Borrar texto"))
                assertTrue(input.text.isBlank())
                a.hideKeyboard()
            }
            s.waitFor("No se dibujaron los temas de vídeo") { (it.controlNamed("Shorts")?.width ?: 0) > 0 }
            if (history.isNullOrBlank() || history == "[]") s.capture("topics")
            s.onActivity { a ->
                val first = checkNotNull(a.controlNamed("Shorts"))
                val row = first.parent as android.view.ViewGroup
                val chips = row.parent as android.view.ViewGroup
                assertSame(first, row.getChildAt(0))
                a.press(a.uiText("Cambiar sugerencias"))
                val next = (chips.getChildAt(0) as android.view.ViewGroup).getChildAt(0) as TextView
                assertNotEquals("Shorts", next.text.toString())
                assertTrue(chips.childCount in 1..3)
                a.back()
                a.search(music = true)
            }
            s.waitFor("No se dibujaron los géneros") { it.controlNamed(it.uiText("Éxitos")) != null }
            s.onActivity { a ->
                assertNotNull(a.controlNamed(a.uiText("Explorar música")))
                a.back()
            }
        }
        assertEquals(history, prefs.getString("searches", null))
        assertEquals(before, inst.targetContext.app.queue.items.value.map { it.id })
    }

    @Test fun videoFeedHasAuthorAudioAndFileActions() {
        val clip = Clip("https://www.youtube.com/watch?v=YE7VzlLtp-4", "Big Buck Bunny", "Blender",
            channelUrl = "https://www.youtube.com/@BlenderOfficial", seconds = 596)
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            s.onActivity { a ->
                a.push(a.column().apply { put(a.onlineRow(clip, large = true)) })
                assertNotNull(a.controlNamed(a.uiFormat("Abrir canal de {0}", clip.author)))
                assertNotNull(a.controlNamed(a.uiFormat("Escuchar {0}", clip.title)))
                assertNotNull(a.controlNamed(a.uiFormat("Descargar {0}", clip.title)))
                a.press(a.uiFormat("Más opciones de {0}", clip.title))
                assertNotNull(a.controlNamed(a.uiText("Añadir a la cola")))
                assertNotNull(a.controlNamed(a.uiText("Ver canal")))
                a.back()
                a.back()
            }
        }
    }

    @Test fun publicMusicMetadataSurvivesNextPage() {
        assumeTrue(args.getString("feeds") == "true")
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            s.onActivity { it.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
            val ctx = inst.targetContext
            val songs = kotlinx.coroutines.runBlocking {
                (0..2).map { ctx.app.engine.search("Classical piano", QueryFilters(Category.MUSIC), it, 15) }
            }
            val report = java.io.File(ctx.cacheDir, "music-check.tsv")
            report.writeText("page\ttracks\tartist\tcover\tduration\n")
            for ((index, rows) in songs.withIndex()) {
                val artists = rows.count { it.author.isNotBlank() }
                val covers = rows.count { it.cover.startsWith("https://") }
                val times = rows.count { it.seconds > 0 }
                report.appendText("$index\t${rows.size}\t$artists\t$covers\t$times\n")
                assertTrue(rows.size in 10..15)
                assertTrue(artists >= 10)
                assertEquals(rows.size, covers)
                assertTrue(times >= 10)
            }
            val rows = songs.flatten()
            assertEquals(rows.size, rows.distinctBy { it.identity }.size)
        }
    }

    @Test fun publicVideoMusicPlaylistsAndSoundCloudFeeds() {
        assumeTrue(args.getString("feeds") == "true")
        val before = inst.targetContext.app.queue.items.value.map { it.id }
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            fun waitResults(view: View, hint: String) {
                s.waitFor(hint, 68000) {
                    // The pagination footer is not attached until it enters the viewport.
                    val list = view.match { it is ListView } as? ListView ?: return@waitFor false
                    list.count > list.footerViewsCount && list.childCount > 0 && !list.isLayoutRequested
                }
            }
            lateinit var feed: Feed
            fun show(music: Boolean) {
                s.onActivity { a ->
                    a.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    feed = Feed(a, music)
                    a.push(feed.view)
                    feed.start(if (music) musicTopics.indexOf("Jazz") else videoTopics.indexOf("Ciencia"))
                }
            }
            show(false)
            waitResults(feed.view, "Ciencia")
            s.capture("video_feed")
            s.onActivity { a ->
                assertNotNull(feed.view.match {
                    it.contentDescription?.toString()?.startsWith(a.uiFormat("Escuchar {0}", "")) == true
                })
                a.back()
            }
            show(true)
            waitResults(feed.view, "Canciones")
            s.capture("music_feed")
            s.onActivity { a ->
                assertNotNull(a.controlNamed(a.uiText("Reproducir todas")))
                a.press(a.uiText("Listas"))
            }
            waitResults(feed.view, "Listas")
            s.capture("music_lists")
            s.onActivity { a ->
                assertNotNull(a.controlNamed(a.uiText("Lista")))
                a.press("SoundCloud")
            }
            waitResults(feed.view, "SoundCloud")
            s.capture("music_sc")
            s.onActivity { a ->
                assertNotNull(a.controlNamed(a.uiText("Reproducir todas")))
                a.back()
            }
        }
        assertEquals(before, inst.targetContext.app.queue.items.value.map { it.id })
    }
}
