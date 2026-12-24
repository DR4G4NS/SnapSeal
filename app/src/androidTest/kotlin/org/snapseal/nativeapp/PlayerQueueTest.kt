package org.snapseal.nativeapp

import android.net.Uri
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.media3.common.Player
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

internal fun playerSilentWave(): ByteArray {
    val size = 8000 * 2 * 12
    return ByteBuffer.allocate(44 + size).order(ByteOrder.LITTLE_ENDIAN)
        .put("RIFF".toByteArray()).putInt(size + 36).put("WAVEfmt ".toByteArray()).putInt(16)
        .putShort(1).putShort(1).putInt(8000).putInt(16000).putShort(2).putShort(16)
        .put("data".toByteArray()).putInt(size).array()
}

/** No MediaStore writes, history or network. Files live in the test app's cache. */
@RunWith(AndroidJUnit4::class)
class PlayerQueueTest {
    private fun View.containsText(text: String): Boolean {
        if (visibility != View.VISIBLE) return false
        if (this is TextView) return this.text.toString() == text
        return this is ViewGroup && (0 until childCount).any { getChildAt(it).containsText(text) }
    }

    private fun View.findAction(matches: (View) -> Boolean): View? {
        if (!isShown) return null
        if (matches(this)) return this
        if (this is ViewGroup) {
            for (i in childCount - 1 downTo 0) getChildAt(i).findAction(matches)?.let { return it }
        }
        return null
    }

    private fun ActivityScenario<MainActivity>.until(condition: (MainActivity) -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 15_000
        var done = false
        while (!done && SystemClock.elapsedRealtime() < deadline) {
            SystemClock.sleep(100)
            onActivity { done = condition(it) }
        }
        assertTrue("El reproductor no alcanzó el estado esperado.", done)
    }

    @Test fun missingFileCanBeRetriedAndLyricsCanBeClosed() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("retry", ".wav", context.cacheDir)
        check(file.delete())
        try {
            val task = Transfer("retry", "Audio temporal", "", Format("WAV", "best", true),
                stage = Stage.DONE, uri = Uri.fromFile(file).toString())
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                try {
                    scenario.onActivity { it.playback.local(task) }
                    fun retry(view: View) = view is TextView && view.text.contains(
                        context.uiFormat("{0} Toca para reintentar.", "").trim())
                    scenario.until { it.window.decorView.findAction(::retry) != null }
                    file.writeBytes(playerSilentWave())
                    scenario.onActivity { activity ->
                        assertTrue(checkNotNull(activity.window.decorView.findAction(::retry)).performClick())
                    }
                    scenario.until { PlaybackService.instance?.player?.isPlaying == true }
                    scenario.onActivity { activity ->
                        val root = activity.window.decorView
                        val control = checkNotNull(root.findAction { it.contentDescription == activity.uiText("Ver letra") })
                        assertTrue(control.performClick())
                        assertTrue(root.containsText(activity.uiText("Abrir letra")))
                        activity.back()
                        assertTrue(root.containsText(activity.uiText("Reproduciendo")))
                        assertFalse(root.containsText(activity.uiText("Abrir letra")))
                    }
                } finally {
                    scenario.onActivity { it.playback.stop() }
                }
            }
        } finally {
            file.delete()
        }
    }

    @Test fun queueChangesPreservePlayingEntry() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val files = List(4) { File.createTempFile("player", ".wav", context.cacheDir) }
        try {
            val bytes = playerSilentWave()
            val tasks = files.mapIndexed { index, file ->
                file.writeBytes(bytes)
                Transfer("silence$index", "Pista $index", "", Format("WAV", "best", true),
                    stage = Stage.DONE, uri = Uri.fromFile(file).toString())
            }
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                try {
                    scenario.onActivity { it.playback.playList(tasks.take(3), start = 1) }
                    scenario.until { PlaybackService.instance?.player?.isPlaying == true }
                    scenario.onActivity { activity ->
                        val svc = checkNotNull(PlaybackService.instance)
                        val selected = svc.current
                        assertNotNull(selected)
                        assertEquals("Pista 1", selected?.title)
                        activity.playback.enqueue(listOf(tasks.last()), next = true)
                        assertEquals("Pista 3", svc.upcoming()?.title)
                        val ordered = svc.queue.toList()
                        svc.toggleShuffle()
                        assertSame(selected, svc.current)
                        svc.toggleShuffle()
                        assertEquals(ordered, svc.queue)
                        assertEquals(1, svc.index)
                        svc.move(0, 3)
                        assertEquals(0, svc.index)
                        assertSame(selected, svc.current)
                        svc.remove(3)
                        assertEquals(3, svc.queue.size)
                        svc.repeat(Player.REPEAT_MODE_ONE)
                        assertEquals(Player.REPEAT_MODE_ONE, svc.player.repeatMode)
                        svc.repeat(Player.REPEAT_MODE_OFF)
                        activity.playback.openQueue()
                        assertTrue(activity.window.decorView.containsText(activity.uiText("Reproducir todo")))
                        activity.back()
                        svc.advance(1)
                        assertEquals("Pista 3", svc.current?.title)
                        activity.back()
                        assertTrue(activity.playback.mini.isShown)
                        assertTrue(activity.playback.mini.containsText("Pista 3"))
                        val mini = activity.playback.mini
                        val base = mini.parent
                        val page = activity.column().apply { put(View(activity), full, 0, 1f) }
                        activity.push(page)
                        assertSame(page, mini.parent)
                        activity.sheet(activity.label("Opciones"))
                        assertSame(page, mini.parent)
                        activity.back()
                        repeat(3) { activity.playback.dock(page) }
                        assertEquals(1, (0 until page.childCount).count { page.getChildAt(it) === mini })
                        activity.back()
                        assertSame(base, mini.parent)
                        activity.playback.stopIfPlaying(setOf(tasks.last().uri))
                        assertTrue(svc.queue.isEmpty())
                        assertFalse(activity.playback.mini.isShown)
                    }
                } finally {
                    scenario.onActivity { it.playback.stop() }
                }
            }
        } finally {
            files.forEach { it.delete() }
        }
    }
}
