package org.snapseal.nativeapp

import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.widget.Switch
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.DrmInitData
import androidx.media3.common.Format as TrackFormat
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.TrackGroup
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "es-w360dp-h792dp-port-night-xxhdpi")
class PlayerControlsHostTest {
    private fun playback(check: MainActivity.(PlaybackService) -> Unit) = testScreen {
        val controller = Robolectric.buildService(PlaybackService::class.java).create()
        val service = controller.get()
        try { check(service) } finally {
            service.stopPlayback()
            controller.destroy()
        }
    }

    private fun MainActivity.select(label: String) {
        var view: View = textView(label)
        while (!view.isClickable) view = view.parent as View
        assertTrue(view.performClick())
        render()
    }

    private fun rejectedPage() = PlayEntry(
        clip = Clip("https://example.org/watch?track=1", "Vista previa", itemIndex = -1)
    )

    @Test fun playbackHeightCanBeSelectedAndReset() = testScreen {
        playbackSettings()
        render()
        select("Calidad de reproducción")
        select(qualityCaption(720))
        assertEquals(720, playbackHeight)
        select("Calidad de reproducción")
        select("Automática")
        assertEquals(0, playbackHeight)
    }

    @Test fun supportedAdaptiveLevelsSelectTheRequestedTrack() = playback { service ->
        val formats = listOf(360, 1080, 1440, 720, 720, 2160).mapIndexed { i, height ->
            TrackFormat.Builder().setId(i).setHeight(height).setWidth(height * 16 / 9)
                .setSampleMimeType(MimeTypes.VIDEO_H264)
                .apply { if (height == 2160) setDrmInitData(DrmInitData()) }.build()
        }
        val group = TrackGroup("video", *formats.toTypedArray())
        val support = IntArray(formats.size) { if (it == 2) C.FORMAT_UNSUPPORTED_SUBTYPE else C.FORMAT_HANDLED }
        val tracks = Tracks(listOf(Tracks.Group(group, true, support, BooleanArray(formats.size))))
        val levels = tracks.videoLevels()
        assertEquals(listOf(1080, 720, 360), levels.map { it.height })
        assertEquals(listOf(1, 3, 0), levels.map { it.index })
        assertTrue(Tracks.EMPTY.videoLevels().isEmpty())
        rememberHeight(900)
        service.start(listOf(rejectedPage()))
        service.onTracksChanged(tracks)
        assertEquals(listOf(3), service.player.trackSelectionParameters.overrides[group]?.trackIndices)
        service.onTracksChanged(Tracks.EMPTY)
        assertFalse(service.resolutions.available)
    }

    @Test fun changingToAudioAndBackRestoresTheExactEmbeddedTracks() {
        fun group(id: String, mime: String, language: String?, protected: Boolean = false,
                  support: Int = C.FORMAT_HANDLED): Tracks.Group {
            val track = TrackFormat.Builder().setId(id).setLanguage(language).setSampleMimeType(mime)
                .apply { if (protected) setDrmInitData(DrmInitData()) }.build()
            return Tracks.Group(TrackGroup(id, track), false, intArrayOf(support), booleanArrayOf(false))
        }
        val audio = group("audio", MimeTypes.AUDIO_AAC, "es")
        val commentary = group("commentary", MimeTypes.AUDIO_AAC, "es")
        val subtitle = group("text", MimeTypes.TEXT_VTT, null)
        val tracks = Tracks(listOf(audio, commentary, subtitle, group("other", MimeTypes.TEXT_VTT, "fr"),
            group("1:$CAPTION_ID", MimeTypes.TEXT_VTT, "en"), group("drm", MimeTypes.TEXT_VTT, "fr", true),
            group("old", MimeTypes.TEXT_VTT, "de", support = C.FORMAT_UNSUPPORTED_SUBTYPE)))
        val sound = tracks.playerTracks(C.TRACK_TYPE_AUDIO)
        val text = tracks.playerTracks(C.TRACK_TYPE_TEXT)
        assertEquals(listOf("audio", "commentary"), sound.map { it.key.id })
        assertEquals(listOf("text", "other"), text.map { it.key.id })
        val attached = checkNotNull(tracks.attachedText())
        assertSame(tracks.groups[4], attached.first)
        assertEquals(0, attached.second)
        assertTrue(Tracks.EMPTY.attachedText() == null)
        val memory = PlayerTracks()
        memory.chooseAudio(sound.last().key)
        memory.chooseText(text.first().key, null)
        val received = mutableListOf<String?>()
        fun restore() = memory.restore(tracks) { _, choice -> received.add(choice.key.id) }
        memory.prepare(audioOnly = true)
        restore()
        restore()
        assertEquals(listOf("commentary"), received)
        received.clear()
        memory.prepare(audioOnly = false)
        memory.restore(Tracks.EMPTY) { _, _ -> error("No tracks available yet") }
        restore()
        restore()
        assertEquals(listOf("commentary", "text"), received)
        received.clear()
        memory.reset()
        memory.prepare(audioOnly = false)
        restore()
        assertTrue(received.isEmpty())
    }

    @Test fun fullscreenCaptionsRetainTheirFileUntilTheUserDetachesIt() = playback { service ->
        val entry = PlayEntry(local = Transfer("local", "Demo", "", Format("MP4", "best", false),
            stage = Stage.DONE, uri = "file:///unavailable/video"))
        val sidecar = PlayerCaption(android.net.Uri.parse("content://$packageName.apk/demo.vtt"),
            "demo.vtt", null, MimeTypes.TEXT_VTT)
        entry.subtitleFile = SubtitleFile(sidecar, enabled = false)
        service.start(listOf(entry))
        service.requestPlayback(false)
        val screen = PlayerScreen(this, service)
        push(screen.root, dispose = screen::dispose, onBack = screen::back)
        screen.update()
        screen.setFullscreen(true)
        val cc = screen.root.nodes().single { it.contentDescription == uiText("Activar subtítulos") }
        assertEquals(View.VISIBLE, cc.visibility)
        assertTrue(cc.performClick())
        assertSame(sidecar, service.caption)
        assertFalse(service.player.playWhenReady)
        assertTrue(cc.performClick())
        assertTrue(service.caption == null)
        assertSame(sidecar, service.trackChoices.lastExternal)
        assertTrue(cc.performClick())
        assertSame(sidecar, service.caption)
        service.detachSubtitle(entry)
        assertTrue(service.trackChoices.lastExternal == null)
        assertTrue(entry.subtitleFile == null)
        assertFalse(service.player.playWhenReady)
        pop()
    }

    @Test fun loopingOneVideoLeavesTheAutoplaySettingAlone() = playback { service ->
        service.start(listOf(rejectedPage()))
        val screen = PlayerScreen(this, service)
        push(screen.root, dispose = screen::dispose, onBack = screen::back)
        screen.update()
        val before = prefs.getBoolean(PLAY_AUTO, true)
        screen.options()
        render()
        val loop = window.decorView.nodes().filterIsInstance<Switch>()
            .single { it.contentDescription == uiText("Repetir vídeo") }
        assertFalse(loop.isChecked)
        loop.performClick()
        assertTrue(loop.isChecked)
        assertEquals(Player.REPEAT_MODE_ONE, service.repeating)
        assertEquals(Player.REPEAT_MODE_ONE, service.player.repeatMode)
        loop.performClick()
        assertFalse(loop.isChecked)
        assertEquals(Player.REPEAT_MODE_OFF, service.repeating)
        assertEquals(before, prefs.getBoolean(PLAY_AUTO, true))
        pop()
        pop()
    }

    private fun QueueDropHandle.drag(cancel: Boolean) {
        val start = SystemClock.uptimeMillis()
        fun event(action: Int, time: Long, y: Float) {
            val e = MotionEvent.obtain(start, start + time, action, width / 2f, y, 0)
            try { dispatchTouchEvent(e) } finally { e.recycle() }
        }
        event(MotionEvent.ACTION_DOWN, 0, height / 2f)
        event(MotionEvent.ACTION_MOVE, 70, height * 2f)
        event(if (cancel) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP, 145, height * 3f)
    }

    @Test fun localQueueDistinguishesVideoAndAudioAndCanDismissByDragging() = playback { service ->
        fun local(name: String, audio: Boolean) = PlayEntry(local = Transfer(name, name, "",
            Format(if (audio) "WAV" else "MP4", "best", audio), stage = Stage.DONE,
            uri = "file:///unavailable/$name"))
        val first = local("Uno", false)
        val second = local("Dos", false)
        service.start(listOf(first, second))
        service.requestPlayback(false)
        var listen = false
        queueSheet(service, listen = { listen = true }) { error("No se eligió otra pista") }
        render()
        assertTrue(textView("Todos los vídeos").width > 0)
        select("Escuchar")
        assertTrue(listen)
        service.remove(0)
        assertSame(second, service.current)
        assertFalse(service.player.playWhenReady)
        service.start(listOf(local("Audio", true)))
        queueSheet(service) { error("No se eligió otra pista") }
        render()
        assertTrue(textView("Todas las canciones").width > 0)
        assertTrue(textView("Reproducir todo").width > 0)
        val handle = window.decorView.nodes().filterIsInstance<QueueDropHandle>().single()
        handle.drag(cancel = true)
        assertTrue(handle.isAttachedToWindow)
        handle.drag(cancel = false)
        assertFalse(handle.isAttachedToWindow)
    }
}
