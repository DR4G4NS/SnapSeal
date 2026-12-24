package org.snapseal.nativeapp

import android.os.Bundle
import android.os.Process
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.exoplayer.source.SinglePeriodTimeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Exercise the actual Media3 session and service without a codec or a network
 * provider. The negative part index is rejected before provider resolution. */
@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "es-w360dp-h792dp-port-night-xxhdpi")
class PlayerSessionHostTest {
    private fun entry(title: String, hidden: Boolean = false, short: Boolean = false) = PlayEntry(
        clip = Clip("https://example.org/watch?track=$title", title, "Canal", itemIndex = -1),
        music = !short, recordHistory = !hidden, short = short
    )

    private fun session(block: PlaybackService.(Player) -> Unit) {
        val controller = Robolectric.buildService(PlaybackService::class.java).create()
        val service = controller.get()
        try {
            val caller = MediaSession.ControllerInfo.createTestOnlyControllerInfo(service.packageName,
                Process.myPid(), Process.myUid(), 1, 1, true, Bundle.EMPTY)
            service.block(service.onGetSession(caller).player)
        } finally {
            service.stopPlayback()
            controller.destroy()
        }
    }

    @Test fun archivedEventsKeepMediaTimeWithoutPublishingALiveClock() {
        val start = 1_731_000_000_000L
        val item = MediaItem.fromUri("https://example.org/event.m3u8")
        val raw = SinglePeriodTimeline(start, start + 1_000L, start - 100L, 9_000_000L,
            8_000_000L, 1_000_000L, 2_000_000L, true, false, false, null, item, null)
        val published = SessionTimeline(raw)
        val saved = published.getWindow(0, Timeline.Window())
        assertNull(saved.liveConfiguration)
        assertEquals(C.TIME_UNSET, saved.presentationStartTimeMs)
        assertEquals(C.TIME_UNSET, saved.windowStartTimeMs)
        assertEquals(C.TIME_UNSET, saved.elapsedRealtimeEpochOffsetMs)
        assertTrue(saved.isSeekable)
        assertFalse(saved.isDynamic)
        assertEquals(8_000_000L, saved.durationUs)
        assertEquals(1_000_000L, saved.positionInFirstPeriodUs)
        assertEquals(2_000_000L, saved.defaultPositionUs)
        assertEquals(raw.getUidOfPeriod(0), published.getUidOfPeriod(0))
        assertEquals(start, raw.getWindow(0, Timeline.Window()).presentationStartTimeMs)
    }

    @Test fun activeLiveClockAndMovingWindowArePreserved() {
        val config = MediaItem.LiveConfiguration.Builder().setTargetOffsetMs(2_000).build()
        val item = MediaItem.fromUri("https://example.org/live.m3u8")
        val raw = SinglePeriodTimeline(1000L, 2000L, 3000L, 9_000_000L,
            8_000_000L, 1_000_000L, 2_000_000L, true, true, false, null, item, config)
        val window = SessionTimeline(raw).getWindow(0, Timeline.Window())
        assertEquals(config, window.liveConfiguration)
        assertEquals(1000L, window.presentationStartTimeMs)
        assertEquals(2000L, window.windowStartTimeMs)
        assertEquals(3000L, window.elapsedRealtimeEpochOffsetMs)
        assertTrue(window.isLive && window.isDynamic)
    }

    @Test fun queuePublicationSelectionPrivacyAndRemoval() = session { controls ->
        val first = entry("Primera")
        val hidden = entry("Privada", hidden = true)
        val last = entry("Final")
        start(listOf(first, hidden, last))
        assertNotNull(failure)
        assertEquals(3, controls.mediaItemCount)
        assertEquals("Primera", controls.mediaMetadata.title?.toString())
        assertEquals("Canal", controls.mediaMetadata.artist?.toString())
        assertTrue(controls.isCommandAvailable(Player.COMMAND_SEEK_TO_MEDIA_ITEM))
        assertFalse(controls.isCommandAvailable(Player.COMMAND_CHANGE_MEDIA_ITEMS))
        val ids = (0..2).map { controls.getMediaItemAt(it).mediaId }
        assertEquals(3, ids.toSet().size)
        assertFalse(ids.any { it.contains("://") })
        val masked = controls.getMediaItemAt(1)
        assertNull(masked.localConfiguration)
        assertNull(masked.requestMetadata.mediaUri)
        assertEquals("SnapSeal", masked.mediaMetadata.title?.toString())
        assertNull(masked.mediaMetadata.artist)
        controls.seekTo(2, 0L)
        assertSame(last, current)
        assertEquals(2, controls.currentMediaItemIndex)
        controls.seekToPreviousMediaItem()
        assertSame(hidden, current)
        assertEquals("SnapSeal", controls.mediaMetadata.title?.toString())
        move(1, 0)
        assertEquals(0, controls.currentMediaItemIndex)
        assertEquals(ids[1], controls.currentMediaItem?.mediaId)
        controls.shuffleModeEnabled = true
        controls.repeatMode = Player.REPEAT_MODE_ALL
        assertTrue(shuffled && controls.shuffleModeEnabled)
        assertEquals(Player.REPEAT_MODE_ALL, repeating)
        assertSame(hidden, current)
        controls.shuffleModeEnabled = false
        assertEquals(ids[0], controls.getMediaItemAt(1).mediaId)
        remove(1)
        assertEquals(2, controls.mediaItemCount)
        assertEquals(ids[2], controls.getMediaItemAt(1).mediaId)
        controls.stop()
        assertTrue(queue.isEmpty())
        assertEquals(0, controls.mediaItemCount)
    }

    @Test fun pendingSourceObeysTheLatestSessionCommand() = session { controls ->
        val first = entry("Inicio")
        val pending = entry("Pendiente", short = true)
        val deferred = CompletableDeferred<Media>()
        try {
            start(listOf(first, pending))
            shortPreload.offer(pending) { deferred.await() }
            controls.seekToNextMediaItem()
            assertSame(pending, current)
            assertTrue(loading && playPending)
            assertEquals(1, controls.currentMediaItemIndex)
            assertEquals(Player.STATE_BUFFERING, controls.playbackState)
            assertTrue(controls.playWhenReady)
            assertFalse(controls.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM))
            assertFalse(controls.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM))
            controls.pause()
            assertTrue(loading)
            assertFalse(playPending)
            assertFalse(controls.playWhenReady)
            controls.play()
            assertTrue(playPending && controls.playWhenReady)
            controls.stop()
            assertFalse(loading)
            assertNull(current)
            assertEquals(0, controls.mediaItemCount)
        } finally { deferred.cancel() }
    }
}
