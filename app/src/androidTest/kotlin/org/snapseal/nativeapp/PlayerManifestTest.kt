package org.snapseal.nativeapp

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Reuse the synthetic three-second fragments. Only the advertised track
 * IDs, heights and languages vary. Inspect selected tracks, not decoded
 * pixel dimensions. All MPDs and segments stay under the app's scratch dir. */
@RunWith(AndroidJUnit4::class)
class PlayerManifestTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext

    private fun media(dir: File): Media {
        val assets = instrumentation.context.assets
        val xml = assets.open("segments/clip.mpd").bufferedReader().use { it.readText() }
        for (kind in 0..1) for (piece in 0..3) {
            val name = if (piece == 0) "init-$kind.m4s" else "frag-$kind-$piece.m4s"
            assets.open("segments/$name").use { input -> dir.resolve(name).outputStream().use(input::copyTo) }
        }
        fun section(start: String, end: String): String {
            val begin = xml.indexOf(start)
            return xml.substring(begin, xml.indexOf(end, begin) + end.length)
        }
        val video = section("<AdaptationSet id=\"0\"", "</AdaptationSet>")
        val first = section("<Representation id=\"0\"", "</Representation>")
        val sound = section("<AdaptationSet id=\"1\"", "</AdaptationSet>")
        fun rendition(id: Int, height: Int) = first.replace("\$RepresentationID\$", "0")
            .replace("id=\"0\"", "id=\"$id\"").replace("height=\"64\"", "height=\"$height\"")
            .replace("width=\"96\"", "width=\"" + (height * 3 / 2) + "\"")
            .replace("bandwidth=\"7106\"", "bandwidth=\"" + height * 100 + "\"")
        fun audio(id: Int, language: String) = sound.replace("\$RepresentationID\$", "1")
            .replace("id=\"1\"", "id=\"$id\"")
            .replace("contentType=\"audio\"", "contentType=\"audio\" lang=\"$language\"")
        fun source(name: String, picture: String, audio: String): Source {
            val mpd = dir.resolve("$name.mpd")
            mpd.writeText(xml.replace(video, picture).replace(sound, audio))
            return Source(Uri.fromFile(mpd).toString(), emptyMap(), "dash")
        }
        val main = source("main", video.replace(first, rendition(0, 64) + rendition(2, 32)),
            audio(1, "es") + audio(3, "en"))
        val alt = source("alt", video.replace(first, rendition(4, 48) + rendition(6, 16)), audio(5, "en"))
        val extra = source("extra", "", audio(7, "es") + audio(8, "en"))
        val p = "aaaaaaaaaaaaaaaa"
        val q = "bbbbbbbbbbbbbbbb"
        val r = "cccccccccccccccc"
        val variants = listOf(
            VideoVariant("64p", listOf(main, main), p, "ssm.$p.dash-0-0"),
            VideoVariant("32p", listOf(main, main), p, "ssm.$p.dash-0-2"),
            VideoVariant("16p", listOf(alt, alt), q, "ssm.$q.dash-0-6"),
            VideoVariant("48p", listOf(alt, extra), r, "ssm.$r.dash-0-4")
        )
        val tracks = listOf(
            AudioTrack("es", "Español", main, "ssm.$p.dash-1-1"),
            AudioTrack("en", "English", main, "ssm.$p.dash-2-3"),
            AudioTrack("en", "English", alt, "ssm.$q.dash-1-5"),
            AudioTrack("es", "Español", extra, "ssm.$r.dash-0-7"),
            AudioTrack("en", "English", extra, "ssm.$r.dash-1-8")
        )
        return Media(Clip("file:///snapseal-local-dash", "MPD"), listOf(Format("64p", "v", false)),
            variants.first().streams, main, variants, tracks = tracks, playbackProgram = p,
            playbackVideo = variants.first().videoId)
    }

    private fun ActivityScenario<MainActivity>.until(reason: String, check: (PlaybackService) -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 10_000L
        var ok = false
        var note = ""
        while (!ok && SystemClock.elapsedRealtime() < deadline) {
            onActivity {
                val service = PlaybackService.instance ?: return@onActivity
                ok = check(service)
                val player = service.player
                val tracks = player.currentTracks
                note = listOf(player.playbackState, player.playerError?.errorCodeName,
                    tracks.playerTracks(C.TRACK_TYPE_VIDEO).filter { it.selected }.map { it.key.id },
                    tracks.playerTracks(C.TRACK_TYPE_AUDIO).filter { it.selected }.map { it.key.id }).joinToString()
            }
            if (!ok) SystemClock.sleep(50L)
        }
        assertTrue("$reason ($note)", ok)
    }

    private fun ActivityScenario<MainActivity>.selected(video: String, audio: String) {
        until("DASH v=$video a=$audio") { service ->
            val player = service.player
            val tracks = player.currentTracks
            player.playbackState == Player.STATE_READY && !player.playWhenReady &&
                tracks.playerTracks(C.TRACK_TYPE_VIDEO).singleOrNull { it.selected }?.key?.id == video &&
                tracks.playerTracks(C.TRACK_TYPE_AUDIO).singleOrNull { it.selected }?.key?.id == audio
        }
    }

    @Test fun mixedDashSourcesKeepTheirActualResolutionAndAudioWhilePaused(): Unit = runBlocking {
        var idle = false
        instrumentation.runOnMainSync { idle = PlaybackService.instance?.current == null }
        assumeTrue("Ya hay una reproducción en curso.", idle)
        val prefs = context.prefs.all.toMap()
        val watched = context.getSharedPreferences("community", Context.MODE_PRIVATE)
        val history = watched.getString("watched", null)
        val positions = context.videoPositionStore.all.toMap()
        context.inScratch { dir ->
            val data = media(dir)
            val (high, low, other, merged) = data.variants
            val transitions = AtomicInteger()
            val observer = object : Player.Listener {
                override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                    transitions.incrementAndGet()
                }
            }
            fun service() = checkNotNull(PlaybackService.instance)
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                try {
                    scenario.onActivity { it.playback.preview(Clip("file:///snapseal-test-invalid", "Test")) }
                    scenario.until("Sin servicio") { it.current != null && it.failure != null }
                    scenario.onActivity {
                        val svc = service()
                        val entry = PlayEntry(clip = data.clip, short = true)
                        svc.enqueue(listOf(entry), next = true)
                        svc.shortPreload.offer(entry) { data }
                        svc.jump(svc.index + 1, resumeMs = 900, play = false)
                    }
                    scenario.until("Sin pistas") { it.media === data && it.player.playbackState == Player.STATE_READY }
                    scenario.onActivity { service().changeSource(quality = high, audio = data.tracks[1]) }
                    scenario.selected("0", "3")
                    var cursor = 0L
                    scenario.onActivity {
                        val svc = service()
                        cursor = svc.player.currentPosition
                        svc.player.addListener(observer)
                        svc.changeSource(quality = low)
                    }
                    scenario.selected("2", "3")
                    scenario.onActivity { service().changeSource(audio = data.tracks.first()) }
                    scenario.selected("2", "1")
                    scenario.onActivity {
                        val svc = service()
                        assertEquals(0, transitions.get())
                        assertEquals(cursor, svc.player.currentPosition)
                        svc.changeSource(quality = null)
                    }
                    scenario.until("Auto conservó una selección manual") { svc ->
                        svc.quality == null && svc.player.trackSelectionParameters.overrides.values.none {
                            it.type == C.TRACK_TYPE_VIDEO
                        }
                    }
                    scenario.onActivity {
                        assertEquals(0, transitions.get())
                        service().changeSource(quality = other)
                    }
                    scenario.selected("6", "5")
                    scenario.onActivity {
                        assertNull(service().audio)
                        service().changeSource(quality = merged)
                    }
                    scenario.selected("0:4", "1:7")
                    scenario.onActivity {
                        assertSame(data.tracks[3], service().audio)
                        service().changeSource(quality = low)
                    }
                    scenario.selected("2", "1")
                    scenario.onActivity {
                        val svc = service()
                        assertFalse(svc.player.playWhenReady)
                        assertSame(data.tracks.first(), svc.audio)
                        assertTrue(kotlin.math.abs(svc.player.currentPosition - cursor) < 100L)
                    }
                } finally {
                    scenario.onActivity {
                        PlaybackService.instance?.player?.removeListener(observer)
                        it.playback.stop()
                    }
                }
            }
        }
        assertTrue(prefs == context.prefs.all)
        assertTrue(history == watched.getString("watched", null))
        assertTrue(positions == context.videoPositionStore.all)
    }
}
