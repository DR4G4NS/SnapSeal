package org.snapseal.nativeapp

import android.content.Context
import android.net.Uri
import java.io.File
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Gestures stay inside the app. A non-HTTPS placeholder is rejected locally
 * before the extractor starts, so these tests exercise the error UI too.
 */
@RunWith(AndroidJUnit4::class)
class PlayerGesturesTest {
    private val clips = listOf("Descargar", "Segundo", "Último").mapIndexed { i, title ->
        Clip("file:///snapseal-test-$i", title)
    }

    private fun View.visibleChildren(): Sequence<View> = sequence {
        if (!isShown) return@sequence
        yield(this@visibleChildren)
        if (this@visibleChildren is ViewGroup) for (i in childCount - 1 downTo 0)
            yieldAll(getChildAt(i).visibleChildren())
    }

    private fun MainActivity.views() = window.decorView.visibleChildren()
    private fun MainActivity.pager() = views().filterIsInstance<PlayerShortPager>().singleOrNull()
    private fun MainActivity.mini() = views().filterIsInstance<PlayerMini>().singleOrNull()
    private fun MainActivity.bubble() = mini()?.visibleChildren()?.firstOrNull {
        it.contentDescription == uiFormat("Opciones de {0}", clips.first().title)
    }

    private fun ActivityScenario<MainActivity>.until(description: String, ready: MainActivity.() -> Boolean) {
        val end = SystemClock.elapsedRealtime() + 10_000
        var done = false
        while (!done && SystemClock.elapsedRealtime() < end) {
            SystemClock.sleep(70)
            onActivity { done = it.ready() }
        }
        assertTrue(description, done)
    }

    private fun View.drag(fromX: Float, fromY: Float, toX: Float, toY: Float, cancel: Boolean = false) {
        val start = SystemClock.uptimeMillis() - 220
        fun touch(action: Int, offset: Long, x: Float, y: Float) {
            val event = MotionEvent.obtain(start, start + offset, action, x, y, 0)
            try { dispatchTouchEvent(event) } finally { event.recycle() }
        }
        touch(MotionEvent.ACTION_DOWN, 0L, fromX, fromY)
        touch(MotionEvent.ACTION_MOVE, 60L, (fromX + toX) / 2, (fromY + toY) / 2)
        touch(MotionEvent.ACTION_MOVE, 145L, toX, toY)
        touch(if (cancel) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP, 220L, toX, toY)
    }

    private fun MainActivity.swipe(next: Boolean, cancel: Boolean = false) {
        val view = checkNotNull(pager())
        val x = view.width * .25f
        val top = view.height * .24f
        val bottom = view.height * .74f
        view.drag(x, if (next) bottom else top, x, if (next) top else bottom, cancel)
    }

    private fun play(test: ActivityScenario<MainActivity>.() -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        var idle = false
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            idle = PlaybackService.instance?.current == null
        }
        assumeTrue("Ya hay una reproducción en curso.", idle)
        val online = context.getSharedPreferences("community", Context.MODE_PRIVATE)
        val watched = online.getString("watched", null)
        val prefs = context.prefs.all.toMap()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            try { scenario.test() } finally { scenario.onActivity { it.playback.stop() } }
        }
        assertTrue("La prueba alteró el historial.", watched == online.getString("watched", null))
        assertTrue("La prueba alteró las preferencias.", prefs == context.prefs.all)
    }

    private fun withSong(test: ActivityScenario<MainActivity>.(Transfer) -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("player-grip", ".wav", context.cacheDir)
        try {
            file.writeBytes(playerSilentWave())
            val song = Transfer("tray", "Silencio", "", Format("WAV", "best", true),
                stage = Stage.DONE, uri = Uri.fromFile(file).toString())
            play { test(song) }
        } finally {
            file.delete()
        }
    }

    @Test fun gripOpensQueueAndCompactLyricsFollowTheSong() = withSong { song ->
        onActivity { it.playback.playList(listOf(song, song.copy(id = "two", title = "Dos"))) }
        until("No apareció el control de la cola.") {
            PlaybackService.instance?.player?.isPlaying == true &&
                views().filterIsInstance<AudioQueueGrip>().any { it.width > 0 }
        }
        onActivity { activity ->
            val grip = activity.views().filterIsInstance<AudioQueueGrip>().single()
            val x = grip.width / 2f
            val y = grip.height / 2f
            val end = -activity.dp(60).toFloat()
            val playAll = activity.uiText("Reproducir todo")
            grip.drag(x, y, x, end, cancel = true)
            assertFalse(activity.views().filterIsInstance<TextView>().any { it.text.toString() == playAll })
            grip.drag(x, y, x, end)
            assertTrue(activity.views().filterIsInstance<TextView>().any { it.text.toString() == playAll })
            activity.back()
            val lyrics = parseLyrics("[00:01]Una\n[00:02]Reproducir\n[00:03]Tres\n[00:04]Cuatro\n[00:05]Cinco")
            var expanded = false
            val compact = CompactLyrics(activity) { expanded = true }
            compact.update(emptyList(), -1)
            assertEquals(View.GONE, compact.view.visibility)
            compact.update(lyrics, lyrics.verseAt(3000L))
            activity.sheet(compact.view)
            val text = compact.view.visibleChildren().filterIsInstance<TextView>().toList()
            assertTrue(text.any { it.text.toString() == "Reproducir" })
            assertTrue(text.any { it.text.toString() == "Tres" && it.typeface.isBold })
            assertTrue(text.none { it.text.toString() == "Cinco" })
            compact.update(lyrics, lyrics.verseAt(5000L))
            assertTrue(text.any { it.text.toString() == "Cinco" && it.typeface.isBold })
            val action = text.first { it.text.toString() == activity.uiText("Letra completa") }
            assertTrue((action.parent as View).performClick())
            assertTrue(expanded)
            activity.back()
            assertTrue(PlaybackService.instance?.player?.playWhenReady == true)
        }
    }

    @Test fun albumSwipeIsCancellableAndLyricsSurviveRecreation() = withSong { song ->
        val songs = listOf(song, song.copy(id = "dos", title = "Dos"), song.copy(id = "tres", title = "Tres"))
        onActivity { it.playback.playList(songs) }
        fun MainActivity.cover() = views().filterIsInstance<AudioCover>().singleOrNull()
        until("Falta la carátula de la canción.") {
            (cover()?.width ?: 0) > 0 && PlaybackService.instance?.player?.isPlaying == true
        }
        fun MainActivity.change(forward: Boolean, cancel: Boolean = false) {
            val image = checkNotNull(cover())
            val left = image.width * .17f
            val right = image.width * .83f
            val y = image.height * .53f
            image.drag(if (forward) right else left, y, if (forward) left else right, y, cancel)
        }
        onActivity { it.change(forward = true, cancel = true) }
        until("Se cambió de canción después de cancelar.") {
            cover()?.image?.translationX == 0f && PlaybackService.instance?.index == 0
        }
        val service = checkNotNull(PlaybackService.instance)
        for (index in listOf(1, 2, 1)) {
            lateinit var old: AudioCover
            onActivity {
                old = checkNotNull(it.cover())
                it.change(index > service.index)
            }
            until("La carátula no pasó a la canción $index.") {
                service.index == index && service.player.isPlaying && cover() !== old &&
                    (cover()?.width ?: 0) > 0 && cover()?.childCount == 1
            }
        }
        onActivity { assertTrue(checkNotNull(it.cover()).performClick()) }
        recreate()
        until("Se perdió la letra al recrear la actividad.") {
            service === PlaybackService.instance && service.index == 1 && service.queue.size == 3 &&
                !playback.mini.isShown && views().count { it.contentDescription == uiText("Cerrar letra") } == 1
        }
        onActivity { it.back() }
        until("No se volvió a la carátula.") { cover() != null }
        onActivity { it.back() }
        until("El minirreproductor no reapareció.") { playback.mini.isShown }
        recreate()
        until("La barra inferior se abrió al recrear la actividad.") {
            service === PlaybackService.instance && playback.mini.isShown && cover() == null
        }
    }

    @Test fun videoTabsPageRelatedClipsAndKeepTheSelectedTab() = play {
        val related = List(9) { Clip("file:///snapseal-related-$it", "Sugerencia $it") }
        onActivity { it.playback.openList(clips) }
        fun MainActivity.text(text: String) = views().filterIsInstance<TextView>()
            .firstOrNull { it.text.toString() == text }
        until("No se mostró la pestaña de la lista.") {
            PlaybackService.instance?.failure != null && text(uiText("Lista de reproducción")) != null
        }
        lateinit var current: PlayEntry
        onActivity { activity ->
            val svc = checkNotNull(PlaybackService.instance)
            current = checkNotNull(svc.current)
            svc.updateRelated(current, related)
            val tab = checkNotNull(activity.text(activity.uiText("Relacionados")))
            assertTrue((tab.parent as View).performClick())
        }
        until("Los relacionados se deberían mostrar de cuatro en cuatro.") {
            text("Sugerencia 3") != null && text("Sugerencia 4") == null && text(uiText("Mostrar más")) != null
        }
        onActivity { activity ->
            assertTrue(checkNotNull(activity.text(activity.uiText("Mostrar más"))).performClick())
            assertTrue(activity.text("Sugerencia 7") != null)
            assertTrue(activity.text("Sugerencia 8") == null)
            assertTrue(activity.text(activity.uiText("Buscar en YouTube")) == null)
        }
        recreate()
        until("Se perdió la pestaña o la paginación al recrear la actividad.") {
            PlaybackService.instance?.current === current && text("Sugerencia 7") != null && text("Sugerencia 8") == null
        }
        onActivity { activity ->
            assertTrue(checkNotNull(activity.text(activity.uiText("Mostrar más"))).performClick())
            assertTrue(activity.text("Sugerencia 8") != null)
            assertTrue(activity.text(activity.uiText("Mostrar más")) == null)
            assertTrue(activity.text(activity.uiText("Buscar en YouTube")) != null)
            assertEquals(related, PlaybackService.instance?.related)
            val tab = checkNotNull(activity.text(activity.uiText("Lista de reproducción")))
            assertTrue((tab.parent as View).performClick())
            assertTrue(activity.text(clips[1].title) != null)
            assertTrue(activity.text("Sugerencia 0") == null)
            val again = checkNotNull(activity.text(activity.uiText("Relacionados")))
            assertTrue((again.parent as View).performClick())
            assertTrue(activity.text("Sugerencia 8") != null)
            assertTrue(activity.text(activity.uiText("Buscar en YouTube")) != null)
            assertSame(current, PlaybackService.instance?.current)
        }
    }

    @Test fun hidingAShortPausesItsLoopWithoutInterruptingNormalAudio() = withSong { song ->
        onActivity { it.playback.openShorts(clips) }
        until("No se abrió el visor de Shorts.") { pager() != null }
        onActivity {
            // A synthetic short and an ordinary song use the same local silence.
            val sample = PlayEntry(local = song, music = false, short = true, recordHistory = false)
            checkNotNull(PlaybackService.instance).start(listOf(sample))
        }
        until("No comenzó la muestra de Shorts.") {
            PlaybackService.instance?.player?.isPlaying == true && (pager()?.height ?: 0) > 0
        }
        onActivity { activity ->
            val service = checkNotNull(PlaybackService.instance)
            activity.sheet(activity.label("Opciones"))
            assertTrue(service.player.playWhenReady)
            activity.back()
            activity.push(activity.column())
            assertFalse(service.player.playWhenReady)
            activity.back()
            service.toggle()
            assertTrue(service.player.playWhenReady)
            activity.back()
            assertFalse(service.player.playWhenReady)
            activity.playback.local(song)
        }
        until("No comenzó la muestra de música.") {
            PlaybackService.instance?.player?.isPlaying == true && pager() == null
        }
        onActivity { activity ->
            activity.back()
            assertTrue(checkNotNull(PlaybackService.instance).player.playWhenReady)
        }
    }

    @Test fun swipeCancelsSnapsAndStopsAtTheEnd() = play {
        onActivity { it.playback.openShorts(clips) }
        until("No se mostró el primer Short.") {
            (pager()?.height ?: 0) > 0 && PlaybackService.instance?.failure != null
        }
        onActivity { activity ->
            val svc = checkNotNull(PlaybackService.instance)
            assertFalse(svc.canSkip(-1))
            svc.advance(-1)
            assertEquals(0, svc.index)
            activity.swipe(next = true, cancel = true)
        }
        until("El gesto cancelado no volvió a su origen.") {
            pager()?.getChildAt(0)?.translationY == 0f && PlaybackService.instance?.index == 0
        }
        val sequence = listOf(1, 0, 1, 2)
        for (index in sequence) {
            lateinit var old: PlayerShortPager
            onActivity { activity ->
                old = checkNotNull(activity.pager())
                activity.swipe(next = index > checkNotNull(PlaybackService.instance).index)
            }
            until("El gesto no seleccionó el elemento $index.") {
                PlaybackService.instance?.index == index && pager() !== old && (pager()?.height ?: 0) > 0
            }
        }
        onActivity { activity ->
            val svc = checkNotNull(PlaybackService.instance)
            assertFalse(svc.canSkip(1))
            assertEquals(2, svc.index)
            activity.swipe(next = true)
        }
        until("El último elemento no mostró el aviso de fin.") {
            views().filterIsInstance<TextView>().any { it.text.toString() == uiText("No hay más vídeos") }
        }
        onActivity {
            val svc = checkNotNull(PlaybackService.instance)
            assertEquals(2, svc.index)
            val last = checkNotNull(svc.current)
            val source = ShortsContinuation(query = "ejemplo", from = 2)
            val extra = Clip("file:///snapseal-test-3", "Cuarto")
            val page = ShortPage(listOf(clips.last(), extra, extra), source)
            assertFalse(svc.appendShorts(svc.queue.first(), page))
            assertTrue(svc.appendShorts(last, page))
            assertSame(last, svc.current)
            assertEquals(4, svc.queue.size)
            assertSame(source, svc.shortsContinuation)
            assertFalse(svc.appendShorts(last, page))
            assertTrue(svc.canSkip(1))
        }
    }

    @Test fun onlineMusicMovesExpandsAndOpensItsQueue() = play {
        onActivity { it.playback.openList(clips, music = true) }
        until("No se abrió la música en línea.") {
            PlaybackService.instance?.failure != null && views().any { it.contentDescription == uiText("Minimizar") }
        }
        onActivity { it.back() }
        until("Falta la portada flotante.") { (bubble()?.width ?: 0) > 0 }
        onActivity { activity ->
            assertFalse(activity.playback.mini.isShown)
            val layer = checkNotNull(activity.mini())
            val bubble = checkNotNull(activity.bubble())
            layer.drag(bubble.x + bubble.width / 2, bubble.y + bubble.height / 2,
                layer.width * .88f, layer.height * .31f)
        }
        until("La portada no quedó anclada a la derecha.") {
            val mini = mini() ?: return@until false
            val cover = bubble() ?: return@until false
            cover.x >= mini.width - cover.width - 2 && cover.y < mini.height / 2f
        }
        recreate()
        until("La portada perdió su anclaje tras recrear la actividad.") {
            val mini = mini() ?: return@until false
            val cover = bubble() ?: return@until false
            cover.width > 0 && cover.x >= mini.width - cover.width - 2 && cover.y < mini.height / 2f
        }
        onActivity { activity ->
            val page = activity.column().apply { put(View(activity), full, 0, 1f) }
            activity.push(page)
            repeat(3) { activity.playback.dock(page) }
            assertEquals(1, activity.views().filterIsInstance<PlayerMini>().count())
            activity.sheet(activity.label("Panel de prueba"))
            assertTrue(activity.mini() == null)
            activity.back()
            assertTrue(checkNotNull(activity.bubble()).performClick())
        }
        until("No apareció el título original en la burbuja.") {
            mini()?.visibleChildren()?.filterIsInstance<TextView>()?.any {
                it.text.toString() == clips.first().title
            } == true
        }
        onActivity { activity ->
            activity.onBackPressedDispatcher.onBackPressed()
            assertTrue(checkNotNull(activity.bubble()).performClick())
            val queue = activity.getString(R.string.player_queue_details, 1, clips.size)
            val button = checkNotNull(activity.mini()).visibleChildren().first { it.contentDescription == queue }
            assertTrue(button.performClick())
            assertTrue(activity.mini() == null)
            assertTrue(activity.views().filterIsInstance<TextView>().any {
                it.text.toString() == activity.uiText("Reproducir todo")
            })
            activity.back()
            activity.back()
            assertTrue(checkNotNull(activity.bubble()).performClick())
            val close = checkNotNull(activity.mini()).visibleChildren().first {
                it.contentDescription == activity.uiText("Detener")
            }
            assertTrue(close.performClick())
        }
        until("La burbuja persiste después de detener.") {
            mini() == null && PlaybackService.instance?.current == null && !playback.mini.isShown
        }
    }
}
