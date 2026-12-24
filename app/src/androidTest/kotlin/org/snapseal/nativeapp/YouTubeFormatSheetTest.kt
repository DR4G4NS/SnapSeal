package org.snapseal.nativeapp

import android.os.SystemClock
import android.view.View
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class YouTubeFormatSheetTest {
    private val inst get() = InstrumentationRegistry.getInstrumentation()
    private val url = "https://www.youtube.com/watch?v=aqz-KE-bpKQ"
    private fun ActivityScenario<MainActivity>.capture(name: String) {
        if (InstrumentationRegistry.getArguments().getString("screenshots") != "true") return
        SystemClock.sleep(400)
        inst.waitForIdleSync()
        onActivity { it.captureTestView(name) }
    }

    @Test fun chooseBeforeResultsNeverTransfersAndExpandedSelectionSurvives() {
        val videos = listOf(144, 240, 360, 480, 720, 1080, 1440, 2160).map {
            Format("${it}p · MP4", "v-$it+audio", false, it * 71500L)
        }
        val music = listOf(70, 128, 160, 192, 256, 320).map {
            Format("MP3 · $it kbps", "bestaudio/best", true, it * 39000L, mp3 = true, bitrate = it)
        }
        val original = Format("M4A · 128 kbps", "audio", true, 5057000L)
        val more = Format("720p · WEBM", "web", false, 12500000L)
        val info = Media(Clip(url, "Big Buck Bunny"), videos + original, emptyList(), additional = music + more,
            subtitles = listOf(Subtitle("es", "Español", "https://example.org/captions.vtt")),
            details = music.associate { it.label to FormatDetails(estimated = true) } + videos.associate {
                it.label to FormatDetails(if (it.label.startsWith("720")) "HD" else "", "24 fps · H.264 · AAC")
            })
        val before = inst.targetContext.app.queue.items.value.map { it.id }
        ActivityScenario.launch(MainActivity::class.java).use { screen ->
            screen.onActivity { a ->
                var selected: QualityPreference? = null
                var queued: Format? = null
                val pending = a.column()
                val update = pending.pendingChoices(false, true, { queued = it }) { selected = it }
                a.sheet(pending)
                val waiting = checkNotNull(queued)
                assertTrue(waiting.queuedPreference)
                assertEquals(0L, waiting.bytes)
                val unresolved = a.app.queue.prepare(listOf(Clip(url, "Enlace", automaticName = true)), waiting).single()
                val validated = Transfer.decode(unresolved.encode()).resolveQuality(info)
                assertTrue(validated.format.label.startsWith("720p"))
                assertFalse(validated.format.queuedPreference)
                assertEquals(before, a.app.queue.items.value.map { it.id })
                update(YouTubePreview(800, 3200, mapOf(360 to 1_200_000L)))
                assertNull(queued)
                a.press(a.uiFormat("Rápido ({0}p)", "360"))
                assertEquals(QualityPreference.VIDEO_360, selected)
                val source = Clip(url, "Por resolver", automaticName = true)
                val prepared = a.app.queue.prepare(listOf(source), checkNotNull(queued)).single()
                val confirmed = Transfer.decode(prepared.encode()).resolveQuality(info)
                assertEquals(videos[2], confirmed.format)
                assertEquals("Big Buck Bunny", confirmed.title)
                assertEquals(before, a.app.queue.items.value.map { it.id })
                assertEquals(videos[2], YouTubeChoices(info.formats).match(checkNotNull(selected)))
                a.back()
                a.choose(url, ready = info)
                assertNotNull(a.controlNamed(a.uiText("Descargar vídeo como")))
                assertNull(a.controlNamed("Big Buck Bunny"))
                a.press(a.uiFormat("Alta calidad ({0}p)", "720"))
            }
            screen.capture("youtube_formats")
            screen.onActivity { a ->
                a.press(a.uiText("Más formatos"))
                assertNotNull(a.controlNamed(a.uiText("Otros formatos")))
                assertNotNull(a.controlNamed("Big Buck Bunny"))
                assertNotNull(a.controlNamed(a.uiText("Cambiar nombre")))
                assertNotNull(a.controlNamed(a.uiFormat("MP3 clásico ({0}K)", "70")))
                assertNotNull(a.controlNamed("720p · WEBM"))
            }
            screen.capture("youtube_all")
            screen.onActivity { a ->
                a.press(a.uiFormat("Alta calidad ({0}p)", "1440"))
                a.back()
                val selected = checkNotNull(a.controlNamed(a.uiFormat("Alta calidad ({0}p)", "1440")))
                val row = generateSequence(selected) { it.parent as? View }.first { it is FormatRow }
                assertTrue(row.isSelected)
                assertNull(a.controlNamed("Big Buck Bunny"))
                a.press(a.uiText("Más formatos"))
                a.press(a.uiFormat("MP3 clásico ({0}K)", "70"))
                a.back()
                assertNotNull(a.controlNamed(a.uiFormat("MP3 clásico ({0}K)", "70")))
                a.back()
            }
        }
        assertEquals(before, inst.targetContext.app.queue.items.value.map { it.id })
    }
}
