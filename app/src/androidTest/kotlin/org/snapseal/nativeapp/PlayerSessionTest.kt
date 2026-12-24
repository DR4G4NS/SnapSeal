package org.snapseal.nativeapp

import android.content.ComponentName
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.util.concurrent.ListenableFuture
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Exercise the session API that dispatches headset and notification commands. */
@RunWith(AndroidJUnit4::class)
class PlayerSessionTest {
    private fun View.coverShown(): Boolean = isShown && (this is AudioCover ||
        this is ViewGroup && (0 until childCount).any { getChildAt(it).coverShown() })

    private fun ActivityScenario<MainActivity>.until(reason: String, condition: (MainActivity) -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 10_000
        var reached = false
        while (!reached && SystemClock.elapsedRealtime() < deadline) {
            SystemClock.sleep(80)
            onActivity { reached = condition(it) }
        }
        assertTrue(reason, reached)
    }

    private fun session(
        count: Int = 2,
        afterDisconnect: ActivityScenario<MainActivity>.() -> Unit = {},
        check: ActivityScenario<MainActivity>.(MediaController, List<Transfer>) -> Unit
    ) {
        assumeTrue("Requiere -e transport true",
            InstrumentationRegistry.getArguments().getString("transport") == "true")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        var occupied = false
        instrumentation.runOnMainSync {
            val active = PlaybackService.instance
            occupied = active?.current != null || active?.player?.currentMediaItem != null
        }
        assumeTrue("Hay contenido abierto en el reproductor.", !occupied)
        val files = List(count) { File.createTempFile("session", ".wav", context.cacheDir) }
        try {
            val wave = playerSilentWave()
            val songs = files.mapIndexed { i, file ->
                file.writeBytes(wave)
                Transfer("transport$i", "Silencio $i", "", Format("WAV", "best", true),
                    stage = Stage.DONE, uri = Uri.fromFile(file).toString())
            }
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                try {
                    scenario.onActivity { it.playback.playList(songs) }
                    scenario.until("No comenzó la primera pista.") {
                        PlaybackService.instance?.player?.isPlaying == true
                    }
                    lateinit var connection: ListenableFuture<MediaController>
                    scenario.onActivity {
                        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
                        connection = MediaController.Builder(context, token).buildAsync()
                    }
                    try {
                        val controller = connection.get(10, TimeUnit.SECONDS)
                        scenario.check(controller, songs)
                    } finally {
                        scenario.onActivity { MediaController.releaseFuture(connection) }
                    }
                    scenario.afterDisconnect()
                } finally {
                    scenario.onActivity { it.playback.stop() }
                }
            }
        } finally {
            files.forEach { it.delete() }
        }
    }

    @Test fun notificationCommandsAndActivityRecreation() = session(afterDisconnect = {
        val service = PlaybackService.instance
        recreate()
        until("Se perdió la cola al recrear la actividad.") {
            val active = PlaybackService.instance
            active === service && active?.queue?.size == 2 && active.player.isPlaying &&
                !it.playback.mini.isShown && it.window.decorView.coverShown()
        }
        onActivity { it.back() }
        recreate()
        until("La barra minimizada se expandió al recrear la actividad.") {
            val active = PlaybackService.instance
            active === service && active?.queue?.size == 2 && it.playback.mini.isShown &&
                !it.window.decorView.coverShown()
        }
    }) { controller, songs ->
        until("La sesión no anuncia la orden de avanzar.") {
            controller.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
        }
        onActivity { controller.seekToNextMediaItem() }
        until("La orden siguiente no cambió de pista.") {
            val active = PlaybackService.instance
            active?.current?.local == songs[1] && active.player.isPlaying
        }
        onActivity { controller.pause() }
        until("La sesión no pausó el audio.") {
            PlaybackService.instance?.player?.playWhenReady == false
        }
        onActivity { controller.play() }
        until("La sesión no reanudó el audio.") {
            PlaybackService.instance?.player?.isPlaying == true
        }
        onActivity { controller.seekToPreviousMediaItem() }
        until("La orden anterior no restauró la primera pista.") {
            val active = PlaybackService.instance
            active?.current?.local == songs.first() && active.player.isPlaying
        }
    }

    @Test fun queueAndIndexedSeekStayInSyncWhilePaused() = session(count = 3) { remote, songs ->
        until("No se publicó la cola de tres pistas.") {
            remote.mediaItemCount == 3 && remote.currentMediaItemIndex == 0 &&
                remote.isCommandAvailable(Player.COMMAND_SEEK_TO_MEDIA_ITEM)
        }
        var selected = ""
        onActivity {
            val published = songs.indices.map { remote.getMediaItemAt(it) }
            assertEquals(songs.map { it.title }, published.map { it.mediaMetadata.title?.toString() })
            assertEquals(3, published.map { it.mediaId }.distinct().size)
            published.forEach {
                assertFalse(it.mediaId.contains("://"))
                assertNull(it.localConfiguration)
                assertNull(it.requestMetadata.mediaUri)
            }
            assertFalse(remote.isCommandAvailable(Player.COMMAND_CHANGE_MEDIA_ITEMS))
            assertFalse(remote.isCommandAvailable(Player.COMMAND_SET_MEDIA_ITEM))
            selected = published.last().mediaId
            remote.pause()
        }
        until("No se pudo pausar antes del salto.") {
            !remote.playWhenReady && PlaybackService.instance?.player?.playWhenReady == false
        }
        onActivity { remote.seekTo(2, 4_000L) }
        until("El salto directo perdió el índice, la posición o la pausa.") {
            val service = PlaybackService.instance ?: return@until false
            service.current?.local == songs[2] && service.player.playbackState == Player.STATE_READY &&
                !service.player.playWhenReady && service.player.currentPosition in 3_950L..4_050L &&
                remote.currentMediaItemIndex == 2 && remote.currentMediaItem?.mediaId == selected
        }
        onActivity { checkNotNull(PlaybackService.instance).move(2, 0) }
        until("Mover la pista cambió el elemento seleccionado.") {
            remote.currentMediaItemIndex == 0 && remote.currentMediaItem?.mediaId == selected &&
                remote.currentPosition in 3_950L..4_050L && !remote.playWhenReady
        }
        onActivity {
            remote.shuffleModeEnabled = true
            remote.repeatMode = Player.REPEAT_MODE_ALL
        }
        until("Repetición y aleatorio no se reflejaron en ambas vistas.") {
            val service = PlaybackService.instance ?: return@until false
            service.shuffled && service.repeating == Player.REPEAT_MODE_ALL && remote.shuffleModeEnabled &&
                remote.repeatMode == Player.REPEAT_MODE_ALL && remote.currentMediaItem?.mediaId == selected
        }
        onActivity {
            remote.shuffleModeEnabled = false
            remote.repeatMode = Player.REPEAT_MODE_OFF
        }
        until("No se recuperó el orden manual.") {
            !remote.shuffleModeEnabled && remote.repeatMode == Player.REPEAT_MODE_OFF &&
                remote.getMediaItemAt(1).mediaMetadata.title?.toString() == songs[0].title
        }
        onActivity { checkNotNull(PlaybackService.instance).remove(1) }
        until("La sesión conservó la pista quitada.") {
            remote.mediaItemCount == 2 && remote.currentMediaItem?.mediaId == selected &&
                remote.getMediaItemAt(1).mediaMetadata.title?.toString() == songs[1].title
        }
    }

    @Test fun embeddedMusicTagsAndArtworkFollowActiveTrackOnly() = session(count = 1) { remote, songs ->
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("album_", ".mp3", context.cacheDir)
        try {
            val png = ByteArrayOutputStream()
            val bitmap = Bitmap.createBitmap(640, 320, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(0xff267488.toInt())
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, png))
            } finally { bitmap.recycle() }
            chapterAudio(file, artwork = png.toByteArray())
            val song = songs.first().copy(id = "album", title = "Nombre de archivo",
                format = Format("MP3", "best", true), uri = Uri.fromFile(file).toString())
            val hidden = song.copy(id = "oculta", privateDownload = true)
            onActivity {
                checkNotNull(PlaybackService.instance).enqueue(
                    listOf(PlayEntry(local = song), PlayEntry(local = hidden)), next = true)
            }
            until("La cola no mostró las canciones nuevas.") { remote.mediaItemCount == 3 }
            onActivity {
                assertNull(remote.getMediaItemAt(1).mediaMetadata.artworkData)
                remote.seekTo(1, 0L)
            }
            until("Falta la carátula de la canción activa.") {
                val info = remote.mediaMetadata
                remote.currentMediaItemIndex == 1 && info.title?.toString() == "Tema local" &&
                    info.artist?.toString() == "Artista local" && info.albumTitle?.toString() == "Disco local" &&
                    info.artworkData != null
            }
            onActivity {
                val cover = checkNotNull(remote.mediaMetadata.artworkData)
                assertTrue(cover.size <= 128 * 1024)
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(cover, 0, cover.size, bounds)
                assertEquals("image/jpeg", bounds.outMimeType)
                assertEquals(400, bounds.outWidth)
                assertEquals(200, bounds.outHeight)
                remote.seekTo(2, 0L)
            }
            until("La sesión mantuvo etiquetas o carátula al cambiar a una entrada privada.") {
                val svc = PlaybackService.instance ?: return@until false
                val info = remote.mediaMetadata
                svc.current?.local === hidden && svc.player.isPlaying && remote.currentMediaItemIndex == 2 &&
                    info.title?.toString() == "SnapSeal" && info.artist == null && info.albumTitle == null &&
                    info.artworkData == null && remote.getMediaItemAt(1).mediaMetadata.artworkData == null
            }
        } finally {
            onActivity { it.playback.stop() }
            file.delete()
        }
    }

    @Test fun finishedHlsWithProgramDateTimeRemainsSeekableInTheSystemQueue() = session(count = 1) { remote, _ ->
        val inst = InstrumentationRegistry.getInstrumentation()
        kotlinx.coroutines.runBlocking {
            inst.targetContext.inScratch { folder ->
                val assets = inst.context.assets
                for (n in 0..2) {
                    val name = "seg-$n.ts"
                    assets.open("segments/$name").use { source ->
                        folder.resolve(name).outputStream().use(source::copyTo)
                    }
                }
                val manifest = folder.resolve("recording.m3u8")
                manifest.writeText(assets.open("segments/clip.m3u8").bufferedReader().use { it.readText() }
                    .replaceFirst("#EXTINF:", "#EXT-X-PROGRAM-DATE-TIME:2025-01-01T00:00:00.000Z\n#EXTINF:"))
                val file = Transfer("time", "Grabación", "", Format("HLS", "best", false),
                    stage = Stage.DONE, uri = Uri.fromFile(manifest).toString())
                val entry = PlayEntry(local = file, recordHistory = false)
                onActivity {
                    val svc = checkNotNull(PlaybackService.instance)
                    svc.enqueue(listOf(entry), next = true)
                    svc.jump(svc.index + 1, play = false)
                }
                until("No se preparó la grabación HLS con hora de emisión.") {
                    val svc = PlaybackService.instance
                    svc?.current === entry && svc.player.playbackState == Player.STATE_READY &&
                        remote.currentMediaItemIndex == 1 && remote.playbackState == Player.STATE_READY
                }
                onActivity {
                    val player = checkNotNull(PlaybackService.instance).player
                    val raw = player.currentTimeline.getWindow(0, Timeline.Window())
                    assertNull(raw.liveConfiguration)
                    assertTrue(raw.presentationStartTimeMs != C.TIME_UNSET || raw.windowStartTimeMs != C.TIME_UNSET)
                    assertFalse(remote.isCurrentMediaItemLive)
                    assertTrue(remote.isCurrentMediaItemSeekable)
                    assertEquals(3_000L, remote.duration)
                    assertEquals(2, remote.mediaItemCount)
                    assertEquals("SnapSeal", remote.mediaMetadata.title.toString())
                    assertNull(remote.currentMediaItem?.localConfiguration)
                    remote.seekTo(1_500L)
                }
                until("La sesión no aplicó la posición a la grabación.") {
                    remote.currentPosition in 1_450L..1_550L && !remote.playWhenReady &&
                        (PlaybackService.instance?.player?.currentPosition ?: -1L) in 1_450L..1_550L
                }
                onActivity { remote.stop() }
                until("La sesión no liberó la grabación.") { PlaybackService.instance?.current == null }
            }
        }
    }

    @Test fun remotePauseDuringResolutionSurvivesPreparation() = session(count = 1) { remote, songs ->
        // A controlled preloaded Short takes the ordinary provider path but
        // resolves exclusively to a generated local WAV, never an external host.
        val delayed = CompletableDeferred<Media>()
        val clip = Clip("file:///pending-short", "Preparando")
        val target = PlayEntry(clip = clip, short = true)
        val hidden = PlayEntry(clip = Clip("file:///private-item", "Privado"), recordHistory = false)
        try {
            onActivity {
                val service = checkNotNull(PlaybackService.instance)
                service.enqueue(listOf(target, hidden), next = true)
                service.shortPreload.offer(target) { delayed.await() }
            }
            until("La sesión no anunció las pistas nuevas.") {
                remote.mediaItemCount == 3 && remote.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
            }
            onActivity {
                val masked = remote.getMediaItemAt(2)
                assertEquals("SnapSeal", masked.mediaMetadata.title?.toString())
                assertNull(masked.localConfiguration)
                remote.seekToNextMediaItem()
            }
            until("No se anunció la preparación de la fuente.") {
                val service = PlaybackService.instance ?: return@until false
                service.current === target && service.loading && service.playPending &&
                    remote.currentMediaItemIndex == 1 && remote.playWhenReady &&
                    remote.playbackState == Player.STATE_BUFFERING
            }
            onActivity { remote.pause() }
            until("La pausa no se registró durante la resolución.") {
                val service = PlaybackService.instance ?: return@until false
                service.loading && !service.playPending && !remote.playWhenReady
            }
            delayed.complete(Media(clip, listOf(songs.first().format),
                listOf(Source(songs.first().uri, emptyMap(), "file"))))
            until("La fuente arrancó pese a la pausa durante la resolución.") {
                val service = PlaybackService.instance ?: return@until false
                service.current === target && service.player.playbackState == Player.STATE_READY &&
                    !service.player.playWhenReady && service.played == null &&
                    !remote.playWhenReady && remote.currentMediaItemIndex == 1
            }
            onActivity { remote.play() }
            until("La orden explícita no reanudó la pista preparada.") {
                val service = PlaybackService.instance ?: return@until false
                service.current === target && service.player.isPlaying && remote.isPlaying
            }
            onActivity { remote.stop() }
            until("Detener no vació ambas colas.") {
                PlaybackService.instance?.current == null && remote.mediaItemCount == 0
            }
        } finally {
            delayed.cancel()
        }
    }
}
