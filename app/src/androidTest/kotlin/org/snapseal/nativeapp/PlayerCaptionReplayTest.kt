package org.snapseal.nativeapp

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import androidx.core.content.FileProvider
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.text.CuesWithTiming
import androidx.media3.extractor.text.SubtitleParser.OutputOptions
import androidx.media3.extractor.text.webvtt.WebvttParser
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Synthetic sidecar and silent carrier. No network, file picker or stored media. */
@RunWith(AndroidJUnit4::class)
class PlayerCaptionReplayTest {
    @androidx.annotation.OptIn(UnstableApi::class)
    @Test fun completeVttIsAvailableFromZeroOrMidSentenceWhilePartialReadsOnlyPassThrough() {
        val bytes = ("WEBVTT\n\n00:00:00.000 --> 00:00:05.000\n<i>Niña</i>\nA\n\n" +
            "00:00:06.000 --> 00:00:12.000\nB\n\n").toByteArray()
        fun parse(options: OutputOptions): CaptionTimeline {
            val timeline = CaptionTimeline()
            val original = mutableListOf<CuesWithTiming>()
            timeline.capture(WebvttParser()).parse(bytes, options) { original.add(it) }
            assertTrue(original.isNotEmpty())
            timeline.rows?.let { assertEquals(original.sortedBy { line -> line.startTimeUs }, it) }
            return timeline
        }
        val first = checkNotNull(parse(OutputOptions.allCues()).rows)
        assertEquals(listOf(0L, 6_000_000L), first.map { it.startTimeUs })
        assertEquals("Niña\nA", first[0].cues.single().text.toString())
        val resumed = checkNotNull(parse(OutputOptions.cuesAfterThenRemainingCuesBefore(2_000_000L)).rows)
        assertEquals(listOf(0L, 2_000_000L, 6_000_000L), resumed.map { it.startTimeUs })
        assertTrue(parse(OutputOptions.onlyCuesAfter(2_000_000L)).rows == null)
    }

    @Test fun repeatedlyToggleVttDuringOneLineWithoutReloadingOrSeeking() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        var idle = false
        instrumentation.runOnMainSync { idle = PlaybackService.instance?.current == null }
        assumeTrue("Ya hay una reproducción en curso.", idle)
        val watched = context.getSharedPreferences("community", Context.MODE_PRIVATE)
        val history = watched.getString("watched", null)
        val music = context.musicRestore.all.toMap()
        val positions = context.videoPositionStore.all.toMap()
        val sound = File.createTempFile("silence_", ".wav", context.cacheDir)
        val file = File.createTempFile("text_", ".vtt", File(context.cacheDir, "sharing").apply { mkdirs() })
        try {
            sound.writeBytes(playerSilentWave())
            file.writeText("WEBVTT\n\n00:00:00.000 --> 00:00:06.000\nA\n\n00:00:07.000 --> 00:00:11.500\nB\n\n")
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.apk", file)
            val track = runBlocking { checkNotNull(context.readPlayerCaption(uri)) }
            val sample = Transfer("test-vtt", "Uno", "", Format("WAV", "best", false),
                stage = Stage.DONE, uri = Uri.fromFile(sound).toString())
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                var switches = 0
                val listener = object : Player.Listener {
                    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) { switches++ }
                    override fun onPositionDiscontinuity(
                        oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int
                    ) { switches++ }
                }
                fun service() = checkNotNull(PlaybackService.instance)
                fun await(label: String, ready: PlaybackService.() -> Boolean) {
                    val deadline = SystemClock.elapsedRealtime() + 3_500
                    var reached = false
                    var state = ""
                    while (!reached && SystemClock.elapsedRealtime() < deadline) {
                        SystemClock.sleep(40)
                        scenario.onActivity {
                            val svc = PlaybackService.instance ?: return@onActivity
                            val player = svc.player
                            val active = player.currentTracks.attachedText()?.let { it.first.isTrackSelected(it.second) }
                            state = "${player.playbackState}/${player.currentPosition}/$active/${player.currentCues.cues.size}"
                            reached = svc.ready()
                        }
                    }
                    assertTrue("$label ($state)", reached)
                }
                fun Player.has(value: String) = currentCues.cues.map { it.text?.toString() } == listOf(value)
                try {
                    scenario.onActivity { it.playback.playList(listOf(sample)) }
                    await("fuente") { player.isPlaying }
                    scenario.onActivity { service().changeSource(caption = track) }
                    await("inicio") { player.isPlaying && player.has("A") }
                    lateinit var item: MediaItem
                    scenario.onActivity {
                        item = checkNotNull(service().player.currentMediaItem)
                        service().player.addListener(listener)
                    }
                    fun toggle(i: Int, active: Boolean) {
                        scenario.onActivity { service().switchCaption(null) }
                        await("desactivar $i") {
                            caption == null && current?.subtitleFile?.enabled == false &&
                                player.isPlaying == active && player.currentCues.cues.isEmpty() &&
                                player.currentTracks.attachedText()?.let { !it.first.isTrackSelected(it.second) } == true
                        }
                        scenario.onActivity { service().switchCaption(track) }
                        await("restaurar $i") {
                            caption == track && current?.subtitleFile?.enabled == true &&
                                player.isPlaying == active && player.has("A")
                        }
                        scenario.onActivity {
                            assertSame(item, service().player.currentMediaItem)
                            assertEquals(0, switches)
                        }
                    }
                    repeat(5) { toggle(it, true) }
                    var at = 0L
                    scenario.onActivity { service().player.pause() }
                    await("pausa") { !player.isPlaying && player.playbackState == Player.STATE_READY }
                    scenario.onActivity { at = service().player.currentPosition }
                    repeat(3) { toggle(it + 5, false) }
                    scenario.onActivity {
                        assertEquals(at, service().player.currentPosition)
                        service().player.removeListener(listener)
                        service().player.seekTo(6500L)
                    }
                    await("intervalo") {
                        player.playbackState == Player.STATE_READY && player.currentPosition >= 6400 &&
                            player.currentCues.cues.isEmpty()
                    }
                    scenario.onActivity { service().player.play() }
                    await("segunda frase") { player.isPlaying && player.has("B") }
                    scenario.onActivity { service().player.seekTo(1_500L) }
                    await("retroceso") { player.isPlaying && player.has("A") }
                } finally {
                    scenario.onActivity {
                        PlaybackService.instance?.player?.removeListener(listener)
                        it.playback.stop()
                    }
                }
            }
            assertEquals(history, watched.getString("watched", null))
            assertEquals(music, context.musicRestore.all)
            assertEquals(positions, context.videoPositionStore.all)
        } finally {
            file.delete()
            sound.delete()
        }
    }
}
