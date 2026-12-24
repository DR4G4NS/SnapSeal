package org.snapseal.nativeapp

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.net.Uri
import android.os.SystemClock
import android.text.Spanned
import android.text.style.ClickableSpan
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ListView
import android.widget.TextView
import androidx.core.content.FileProvider
import androidx.core.content.edit
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** No external URLs are fetched. All test media are private, short-lived files
 * in cache. UI checks inspect only the visible player layer. */
@RunWith(AndroidJUnit4::class)
class PlayerControlsTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext

    private fun View.visible(): Sequence<View> = sequence {
        if (!isShown) return@sequence
        yield(this@visible)
        if (this@visible is ViewGroup) for (i in 0 until childCount) yieldAll(getChildAt(i).visible())
    }

    private fun MainActivity.controls() =
        window.decorView.visible().firstOrNull { isTop(it) }?.visible() ?: emptySequence()

    private fun MainActivity.control(name: String) =
        controls().firstOrNull { it.contentDescription == uiText(name) }

    private fun MainActivity.text(name: String) = controls().filterIsInstance<TextView>()
        .firstOrNull { it.text.toString() == uiText(name) }

    private fun MainActivity.chooseAction(label: String) {
        var target: View = checkNotNull(text(label)) { "Falta $label" }
        while (!target.isClickable) target = target.parent as View
        assertTrue(target.performClick())
    }

    private fun ActivityScenario<MainActivity>.until(reason: String, condition: MainActivity.() -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 10_000
        var reached = false
        var note = ""
        while (!reached && SystemClock.elapsedRealtime() < deadline) {
            SystemClock.sleep(80)
            onActivity {
                reached = it.condition()
                val service = PlaybackService.instance
                note = service?.player?.playerError?.errorCodeName
                    ?: "estado ${service?.player?.playbackState}, capítulos ${service?.chapters?.size}, " +
                        "reproduciendo ${service?.player?.isPlaying}, posición ${service?.player?.currentPosition}, " +
                        "texto ${service?.player?.currentTracks?.attachedText()?.let { it.first.isTrackSelected(it.second) }}, " +
                        "formato ${service?.attachedCaption?.mime}, líneas ${service?.player?.currentCues?.cues?.size}"
            }
        }
        assertTrue("$reason ($note)", reached)
    }

    private fun play(action: ActivityScenario<MainActivity>.() -> Unit) {
        var idle = false
        instrumentation.runOnMainSync { idle = PlaybackService.instance?.current == null }
        assumeTrue("Ya hay una reproducción en curso.", idle)
        val watched = context.getSharedPreferences("community", Context.MODE_PRIVATE)
        val before = watched.getString("watched", null)
        val prefs = context.prefs.all.toMap()
        val music = context.musicRestore.all.toMap()
        val positions = context.videoPositionStore.all.toMap()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            try { scenario.action() } finally { scenario.onActivity { it.playback.stop() } }
        }
        assertTrue(before == watched.getString("watched", null))
        assertTrue(positions == context.videoPositionStore.all)
        assertTrue(prefs == context.prefs.all)
        assertTrue(music == context.musicRestore.all)
    }

    @Test fun optOutAndHistoryDeletionInvalidateSavedPositions() {
        val prefix = "player-position-${UUID.randomUUID()}-"
        val base = context
        val isolated = object : ContextWrapper(base) {
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
                base.getSharedPreferences(prefix + name, mode)
        }
        try {
            val clip = Clip("https://example.org/video/5", "Vídeo", seconds = 120)
            val key = checkNotNull(PlayEntry(clip = clip).positionKey())
            val point = checkNotNull(VideoPosition.create(30_000, 120_000, 25))
            isolated.videoPositionStore.edit { putString(key, point.encode()) }
            assertEquals(.25f, isolated.playbackFraction(clip), .0001f)
            assertEquals(0f, isolated.playbackFraction(clip.copy(seconds = 500)), 0f)
            isolated.prefs.edit { putBoolean(PLAY_RESUME_VIDEO, false) }
            assertEquals(0f, isolated.playbackFraction(clip), 0f)
            isolated.prefs.edit {
                putBoolean(PLAY_RESUME_VIDEO, true)
                putBoolean("watchHistory", false)
            }
            assertEquals(0f, isolated.playbackFraction(clip), 0f)
            isolated.prefs.edit { putBoolean("watchHistory", true) }
            instrumentation.runOnMainSync { isolated.forgetPlaybackPosition(clip) }
            assertFalse(isolated.videoPositionStore.contains(key))
            isolated.videoPositionStore.edit { putString(key, point.encode()) }
            val generation = isolated.videoPositionStore.getLong("generation", 0L)
            isolated.clearPlaybackPositions()
            assertEquals(0f, isolated.playbackFraction(clip), 0f)
            assertTrue(isolated.videoPositionStore.getLong("generation", 0L) > generation)
        } finally {
            base.deleteSharedPreferences(prefix + "preferences")
            base.deleteSharedPreferences(prefix + "video_positions")
        }
    }

    /** The two tracks use identical test audio and different DASH identifiers.
     * Switching languages must change the active Media3 group without a seek
     * or a new media item. No network session or persisted media is involved. */
    @Test fun dashAudioLanguageChangesWithoutReopeningTheManifest(): Unit = runBlocking {
        context.inScratch { dir ->
            val assets = instrumentation.context.assets
            val original = assets.open("segments/clip.mpd").bufferedReader().use { it.readText() }
            val start = original.indexOf("<AdaptationSet id=\"1\"")
            check(start >= 0)
            val end = original.indexOf("</AdaptationSet>", start) + "</AdaptationSet>".length
            val audio = original.substring(start, end)
            val spanish = audio.replace("contentType=\"audio\"", "contentType=\"audio\" lang=\"es\"")
            val english = spanish.replace("lang=\"es\"", "lang=\"en\"").replace("id=\"1\"", "id=\"2\"")
            val mpd = dir.resolve("languages.mpd").apply {
                writeText(original.replaceRange(start, end, spanish + "\n" + english))
            }
            for (kind in 0..2) for (piece in 0..3) {
                fun name(id: Int) = if (piece == 0) "init-$id.m4s" else "frag-$id-$piece.m4s"
                assets.open("segments/${name(kind.coerceAtMost(1))}").use { input ->
                    dir.resolve(name(kind)).outputStream().use(input::copyTo)
                }
            }
            val item = Transfer("local-mpd", "DASH", "", Format("DASH", "best", false),
                stage = Stage.DONE, uri = Uri.fromFile(mpd).toString())
            val type = androidx.media3.common.C.TRACK_TYPE_AUDIO
            play {
                onActivity { it.playback.local(item) }
                until("Faltan pistas de idioma DASH") {
                    val player = PlaybackService.instance?.player ?: return@until false
                    player.playbackState == androidx.media3.common.Player.STATE_READY &&
                        player.currentTracks.playerTracks(type).map { it.key.language }.toSet() == setOf("es", "en")
                }
                val transitions = java.util.concurrent.atomic.AtomicInteger()
                val observer = object : androidx.media3.common.Player.Listener {
                    override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) {
                        transitions.incrementAndGet()
                    }
                }
                var cursor = 0L
                var first = ""
                onActivity {
                    val player = checkNotNull(PlaybackService.instance).player
                    player.pause()
                    first = requireNotNull(player.currentTracks.playerTracks(type).single { it.selected }.key.language)
                    cursor = player.currentPosition
                    player.addListener(observer)
                }
                for (language in listOf(if (first == "es") "en" else "es", first)) {
                    onActivity {
                        val service = checkNotNull(PlaybackService.instance)
                        val target = service.player.currentTracks.playerTracks(type).single { it.key.language == language }
                        service.selectEmbedded(type, target.group, target.index)
                    }
                    until("La pista elegida no está activa") {
                        val player = PlaybackService.instance?.player ?: return@until false
                        player.playbackState == androidx.media3.common.Player.STATE_READY &&
                            player.currentTracks.playerTracks(type).singleOrNull { it.selected }?.key?.language == language
                    }
                    onActivity {
                        val player = checkNotNull(PlaybackService.instance).player
                        assertFalse(player.playWhenReady)
                        assertTrue(kotlin.math.abs(player.currentPosition - cursor) < 100L)
                        assertEquals(0, transitions.get())
                    }
                }
                onActivity { checkNotNull(PlaybackService.instance).player.removeListener(observer) }
            }
        }
    }

    @Test fun localChaptersAreDetectedAndNavigateBothWays() {
        val file = File.createTempFile("chapter_", ".mp3", context.cacheDir)
        try {
            chapterAudio(file)
            val clip = Transfer("chapter", "Silencio", "", Format("MP3", "best", true),
                stage = Stage.DONE, uri = Uri.fromFile(file).toString())
            play {
                onActivity { it.playback.local(clip) }
                until("No se mostraron los capítulos de la pista.") {
                    val svc = PlaybackService.instance ?: return@until false
                    svc.player.isPlaying && svc.chapters.size == 2 && control("Capítulo siguiente")?.isEnabled == true
                }
                onActivity { activity ->
                    val service = checkNotNull(PlaybackService.instance)
                    assertEquals(listOf(Chapter("Inicio", 0), Chapter("Segundo", 12_000)), service.chapters)
                    assertTrue(checkNotNull(activity.control("Capítulo siguiente")).performClick())
                }
                until("No se alcanzó el segundo capítulo.") {
                    (PlaybackService.instance?.player?.currentPosition ?: 0L) >= 11_950L &&
                        text("Segundo") != null && control("Capítulo anterior")?.isEnabled == true
                }
                onActivity { assertTrue(checkNotNull(it.control("Capítulo anterior")).performClick()) }
                until("No se volvió al primer capítulo.") {
                    (PlaybackService.instance?.player?.currentPosition ?: Long.MAX_VALUE) < 5000L &&
                        text("Inicio") != null && control("Capítulo anterior")?.isEnabled == false
                }
            }
        } finally { file.delete() }
    }

    @Test fun backgroundActionKeepsAudioOnlyAcrossTheQueue() {
        val file = File.createTempFile("background_", ".wav", context.cacheDir)
        try {
            file.writeBytes(playerSilentWave())
            val first = Transfer("background", "Uno", "", Format("WAV", "best", false),
                stage = Stage.DONE, uri = Uri.fromFile(file).toString())
            play {
                onActivity { it.playback.playList(listOf(first, first.copy(id = "next", title = "Dos"))) }
                until("No se abrió la reproducción local.") {
                    PlaybackService.instance?.player?.isPlaying == true && control("Más opciones") != null
                }
                onActivity { activity ->
                    assertTrue(checkNotNull(activity.control("Más opciones")).performClick())
                    activity.chooseAction("Reproducir en segundo plano")
                }
                until("No se minimizó el audio.") {
                    val active = PlaybackService.instance ?: return@until false
                    active.audioOnly && active.player.isPlaying && playback.mini.isShown
                }
                onActivity { checkNotNull(PlaybackService.instance).advance(1) }
                until("La cola volvió al vídeo sin solicitarlo.") {
                    val active = PlaybackService.instance ?: return@until false
                    active.index == 1 && active.audioOnly && active.player.isPlaying && playback.mini.isShown
                }
                onActivity { assertTrue(it.playback.mini.performClick()) }
                until("No se pudo volver a la pantalla de música.") { controls().any { it is AudioCover } }
                onActivity { activity ->
                    assertTrue(checkNotNull(activity.control("Más opciones")).performClick())
                    activity.chooseAction("Ver vídeo")
                }
                until("Volver al vídeo no restableció los controles.") {
                    val active = PlaybackService.instance ?: return@until false
                    !active.audioQueue && !active.audioOnly && active.index == 1 &&
                        control("Mostrar u ocultar controles") != null
                }
            }
        } finally { file.delete() }
    }

    @Test fun privateErrorHasRetryButCannotOpenANormalBrowserTab() = play {
        onActivity { it.playback.preview(Clip("file:///snapseal-test-invalid", "No disponible")) }
        until("No se mostró el reintento.") { text("Reintentar") != null }
        onActivity { activity ->
            assertTrue(activity.text("Abrir en el navegador") == null)
            assertTrue(checkNotNull(activity.control("Más opciones")).performClick())
            assertTrue(activity.text("Abrir en el navegador") == null)
            assertTrue(activity.text("Compartir") == null)
            activity.back()
            activity.chooseAction("Reintentar")
        }
        until("El enlace inválido debería seguir mostrando Reintentar.") { text("Reintentar") != null }
    }

    @Test fun cancelledSeekAndFullscreenExitLeaveControlsUsable() {
        val file = File.createTempFile("touch_", ".wav", context.cacheDir)
        try {
            file.writeBytes(playerSilentWave())
            val video = Transfer("touch", "Vídeo", "", Format("WAV", "best", false),
                stage = Stage.DONE, uri = Uri.fromFile(file).toString())
            fun MainActivity.bar() = controls().filterIsInstance<ChapterSlider>()
                .firstOrNull { it.isEnabled && it.width > 0 }
            fun ChapterSlider.drag(cancel: Boolean) {
                val start = SystemClock.uptimeMillis() - 225L
                fun touch(action: Int, time: Long, x: Float) {
                    val event = MotionEvent.obtain(start, start + time, action, width * x, height * .5f, 0)
                    try { dispatchTouchEvent(event) } finally { event.recycle() }
                }
                touch(MotionEvent.ACTION_DOWN, 0L, .13f)
                touch(MotionEvent.ACTION_MOVE, 65L, .44f)
                touch(MotionEvent.ACTION_MOVE, 160L, .75f)
                assertTrue("No se inició el arrastre.", progress > max / 2)
                touch(if (cancel) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP, 225L, .75f)
            }
            play {
                onActivity { it.playback.local(video) }
                until("No se habilitó la búsqueda.") {
                    PlaybackService.instance?.player?.isPlaying == true && bar() != null
                }
                onActivity {
                    val player = checkNotNull(PlaybackService.instance).player
                    player.pause()
                    player.seekTo(1_500L)
                }
                until("No se estabilizó la posición en pausa.") {
                    val player = PlaybackService.instance?.player ?: return@until false
                    !player.playWhenReady && player.currentPosition in 1_450L..1_550L &&
                        player.playbackState == androidx.media3.common.Player.STATE_READY
                }
                onActivity { activity ->
                    val player = checkNotNull(PlaybackService.instance).player
                    val before = player.currentPosition
                    checkNotNull(activity.bar()).drag(true)
                    assertEquals(before, player.currentPosition)
                    checkNotNull(activity.bar()).drag(false)
                    assertTrue(player.currentPosition > 7_000L)
                    assertFalse(player.playWhenReady)
                }
                onActivity { activity ->
                    val service = checkNotNull(PlaybackService.instance)
                    val owner = checkNotNull(service.current)
                    // Simulate the locked landscape presentation and a return
                    // to embedded controls, without changing device rotation.
                    activity.pop()
                    val page = PlayerPage(owner, false, false, true, true, activity.requestedOrientation,
                        VideoPage(0, true, true, null))
                    val screen = PlayerScreen(activity, service, page)
                    activity.push(screen.root, dispose = screen::dispose, onBack = screen::back)
                    try {
                        screen.update()
                        assertTrue(screen.presentation()?.video?.locked == true)
                        screen.setFullscreen(false)
                        assertTrue(screen.presentation()?.video?.locked == false)
                        assertFalse(screen.back())
                        assertTrue(activity.control("Pantalla completa") != null)
                        assertFalse(service.player.playWhenReady)
                    } finally {
                        if (activity.isTop(screen.root)) activity.pop()
                    }
                }
            }
        } finally { file.delete() }
    }

    @Test fun synchronizedLyricsPreviewAndReturnPreserveThePlaybackClock() {
        val file = File.createTempFile("lyric_", ".mp3", context.cacheDir)
        try {
            chapterAudio(file, includeLyrics = true)
            val song = Transfer("song", "Líneas", "", Format("MP3", "best", true), stage = Stage.DONE,
                uri = Uri.fromFile(file).toString())
            fun MainActivity.lines() = controls().filterIsInstance<ListView>().firstOrNull()
            fun MainActivity.dragLyrics() {
                val list = checkNotNull(lines())
                val start = SystemClock.uptimeMillis() - 340L
                fun touch(action: Int, time: Long, y: Float) {
                    val event = MotionEvent.obtain(start, start + time, action, list.width / 2f, list.height * y, 0)
                    try { list.dispatchTouchEvent(event) } finally { event.recycle() }
                }
                touch(MotionEvent.ACTION_DOWN, 0, .80f)
                touch(MotionEvent.ACTION_MOVE, 65, .61f)
                touch(MotionEvent.ACTION_MOVE, 140, .30f)
                touch(MotionEvent.ACTION_MOVE, 265, .30f)
                touch(MotionEvent.ACTION_UP, 340, .30f)
            }
            play {
                onActivity { it.playback.local(song) }
                until("No se leyó la letra integrada.") {
                    PlaybackService.instance?.player?.isPlaying == true && text("Letra completa") != null
                }
                onActivity { it.chooseAction("Letra completa") }
                until("La vista completa no mostró los versos ni el indicador.") {
                    lines()?.count == 120 && (lines()?.childCount ?: 0) > 0 &&
                        controls().any { it is LyricSpectrum }
                }
                onActivity {
                    val active = checkNotNull(PlaybackService.instance)
                    active.player.pause()
                    active.player.seekTo(0L)
                }
                until("El indicador siguió visible en pausa.") {
                    controls().none { it is LyricSpectrum } && lines()?.firstVisiblePosition == 0
                }
                onActivity { it.dragLyrics() }
                until("No apareció la vista previa.") { control("Volver al verso actual") != null }
                onActivity { activity ->
                    assertTrue(checkNotNull(activity.control("Volver al verso actual")).performClick())
                    assertEquals(0L, checkNotNull(PlaybackService.instance).player.currentPosition)
                }
                until("No volvió al inicio de la letra.") {
                    lines()?.firstVisiblePosition == 0 && control("Volver al verso actual") == null
                }
                onActivity { it.dragLyrics() }
                until("No se pudo explorar la letra por segunda vez.") { control("Volver al verso actual") != null }
                onActivity { activity ->
                    val button = activity.controls().first { it.contentDescription?.contains(". Verso ") == true }
                    val row = button.contentDescription.toString().substringAfterLast("Verso ").toLong()
                    assertTrue(row > 0)
                    assertTrue(button.performClick())
                    val active = checkNotNull(PlaybackService.instance)
                    assertEquals(row * 250L, active.player.currentPosition)
                    assertFalse(active.player.playWhenReady)
                }
            }
        } finally { file.delete() }
    }

    @Test fun descriptionOffersPublicActionsAndFiltersPrivateLinks() = play {
        val body = "0:05 Inicio\nhttps://example.org/about\nhttps://example.org/private/notes"
        val clip = Clip("https://www.youtube.com/watch?v=example0001", "Vídeo de prueba",
            author = "Autor de prueba", channelUrl = "https://www.youtube.com/@example",
            description = body, itemIndex = -1)
        for (hidden in listOf(false, true)) {
            onActivity { it.playback.open(clip, false, privateSession = hidden) }
            until("No apareció la descripción.") {
                val svc = PlaybackService.instance ?: return@until false
                svc.failure != null && svc.current?.recordHistory == !hidden && control("Descripción") != null
            }
            onActivity { activity ->
                assertTrue(checkNotNull(activity.control("Descripción")).performClick())
                assertTrue(activity.text("Autor de prueba") != null)
                for (name in listOf("Me gusta", "Compartir", "Ver más tarde", "Comentarios", "Abrir en el navegador"))
                    assertEquals(name, !hidden, activity.text(name) != null)
                val rendered = checkNotNull(activity.text(body)).text as Spanned
                val links = rendered.getSpans(0, rendered.length, ClickableSpan::class.java)
                assertEquals(if (hidden) 1 else 2, links.size)
                activity.back()
            }
        }
    }

    @Test fun externalSubtitleCanBeDisabledRestoredAndDetachedWithoutAFilePicker() {
        val cache = File(context.cacheDir, "sharing").apply { mkdirs() }
        val file = File.createTempFile("subtitle_", ".vtt", cache)
        val other = File.createTempFile("subtitle_", ".srt", cache)
        val sound = File.createTempFile("subtitle_", ".wav", context.cacheDir)
        try {
            sound.writeBytes(playerSilentWave())
            file.writeText("WEBVTT\n\n00:00:00.000 --> 00:00:11.500\nSubtítulo uno\n\n")
            other.writeText("1\n00:00:00,000 --> 00:00:11,500\nSubtítulo dos\n\n")
            fun caption(file: File) = runBlocking {
                checkNotNull(context.readPlayerCaption(FileProvider.getUriForFile(context,
                    "${context.packageName}.apk", file)))
            }
            val vtt = caption(file)
            val srt = caption(other)
            val sample = Transfer("caption", "Uno", "", Format("WAV", "best", false),
                stage = Stage.DONE, uri = Uri.fromFile(sound).toString())
            fun PlaybackService.displays(value: String) = player.isPlaying &&
                player.currentCues.cues.any { it.text?.toString() == value }
            fun MainActivity.captions() = assertTrue(checkNotNull(control("Subtítulos")).performClick())
            play {
                onActivity { it.playback.playList(listOf(sample, sample.copy(id = "next", title = "Dos"))) }
                until("No se abrió el archivo de prueba.") {
                    PlaybackService.instance?.player?.isPlaying == true && control("Subtítulos") != null
                }
                onActivity { checkNotNull(PlaybackService.instance).changeSource(caption = vtt) }
                until("Media3 no mostró el VTT.") { PlaybackService.instance?.displays("Subtítulo uno") == true }
                var original: androidx.media3.common.MediaItem? = null
                onActivity { activity ->
                    val svc = checkNotNull(PlaybackService.instance)
                    original = checkNotNull(svc.player.currentMediaItem)
                    assertTrue("Media3 no identificó el VTT vinculado.", svc.player.currentTracks.attachedText() != null)
                    activity.captions()
                    activity.chooseAction("Desactivados")
                }
                until("La pista no se desactivó.") {
                    val svc = PlaybackService.instance ?: return@until false
                    svc.player.isPlaying && svc.caption == null && svc.current?.subtitleFile?.enabled == false &&
                        svc.player.currentCues.cues.isEmpty()
                }
                onActivity { activity ->
                    val svc = checkNotNull(PlaybackService.instance)
                    assertEquals(vtt, svc.attachedCaption)
                    assertEquals(original, svc.player.currentMediaItem)
                    activity.captions()
                    activity.chooseAction(activity.uiFormat("Archivo · {0}", file.name))
                }
                until("No se pudo volver al VTT.") { PlaybackService.instance?.displays("Subtítulo uno") == true }
                onActivity {
                    val svc = checkNotNull(PlaybackService.instance)
                    assertEquals(original, svc.player.currentMediaItem)
                    svc.changeSource(caption = srt)
                }
                until("Media3 no sustituyó el VTT por el SRT.") {
                    PlaybackService.instance?.displays("Subtítulo dos") == true
                }
                onActivity { checkNotNull(PlaybackService.instance).advance(1) }
                until("La pista externa se filtró al siguiente archivo.") {
                    val svc = PlaybackService.instance ?: return@until false
                    svc.index == 1 && svc.player.isPlaying && svc.caption == null &&
                        svc.current?.subtitleFile == null && svc.player.currentCues.cues.isEmpty()
                }
                onActivity { checkNotNull(PlaybackService.instance).advance(-1) }
                until("No se recuperó el SRT del primer elemento.") {
                    PlaybackService.instance?.displays("Subtítulo dos") == true && control("Subtítulos") != null
                }
                onActivity { activity ->
                    activity.captions()
                    activity.chooseAction("Desvincular subtítulos")
                }
                until("No se desvinculó el archivo.") {
                    val svc = PlaybackService.instance ?: return@until false
                    svc.player.isPlaying && svc.caption == null && svc.attachedCaption == null &&
                        svc.current?.subtitleFile == null && svc.player.currentCues.cues.isEmpty()
                }
                assertTrue(file.exists() && other.exists())
            }
        } finally {
            file.delete()
            other.delete()
            sound.delete()
        }
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    @Test fun timedTextSpansAnExistingPositionAndAdvancesToTheNextCue() {
        val cache = File(context.cacheDir, "sharing").apply { mkdirs() }
        val sub = File.createTempFile("cue_", ".srt", cache)
        val web = File.createTempFile("cue_", ".vtt", cache)
        val wav = File.createTempFile("cue_", ".wav", context.cacheDir)
        try {
            wav.writeBytes(playerSilentWave())
            sub.writeText("1\n00:00:00,000 --> 00:00:04,300\nS1\n\n2\n00:00:04,400 --> 00:00:11,500\nS2\n\n")
            web.writeText("WEBVTT\n\n00:00:00.000 --> 00:00:04.300\nV1\n\n00:00:04.400 --> 00:00:11.500\nV2\n\n")
            val parsed = mutableListOf<Long>()
            androidx.media3.extractor.text.subrip.SubripParser().parse(sub.readBytes(),
                androidx.media3.extractor.text.SubtitleParser.OutputOptions.cuesAfterThenRemainingCuesBefore(1_500_000)) {
                parsed.add(it.startTimeUs)
            }
            assertEquals(listOf(0L, 4_400_000L), parsed.sorted())
            fun caption(file: File) = runBlocking {
                checkNotNull(context.readPlayerCaption(FileProvider.getUriForFile(context,
                    "${context.packageName}.apk", file)))
            }
            val srt = caption(sub)
            val vtt = caption(web)
            val media = Transfer("cues", "Prueba", "", Format("WAV", "best", false),
                stage = Stage.DONE, uri = Uri.fromFile(wav).toString())
            val timeline = mutableListOf<String>()
            val labels = mutableListOf<String>()
            play {
                onActivity { it.playback.playList(listOf(media)) }
                until("No abrió la fuente local.") { PlaybackService.instance?.player?.isPlaying == true }
                fun begin(sidecar: PlayerCaption, at: Long) {
                    onActivity {
                        val entry = PlayEntry(local = media).apply { subtitleFile = SubtitleFile(sidecar) }
                        checkNotNull(PlaybackService.instance).start(listOf(entry), resumeMs = at)
                    }
                }
                fun read(at: Long) {
                    until("No avanzó hasta $at. $timeline") {
                        val player = PlaybackService.instance?.player ?: return@until false
                        if (!player.isPlaying || player.currentPosition < at) return@until false
                        val text = player.currentCues.cues.firstOrNull()?.text?.toString()
                        val marker = when (text) { "S1", "S2", "V1", "V2" -> text
                            null -> "-"
                            else -> "?" }
                        val enabled = player.currentTracks.attachedText()?.let { it.first.isTrackSelected(it.second) }
                        timeline.add("${player.currentPosition}/$enabled/$marker")
                        labels.add(marker)
                        true
                    }
                }
                begin(srt, 0)
                read(700)
                begin(srt, 1500)
                read(2200)
                begin(vtt, 1500)
                read(2200)
                onActivity { checkNotNull(PlaybackService.instance).changeSource(caption = srt) }
                read(3100)
                read(5300)
            }
            assertEquals(timeline.toString(), listOf("S1", "S1", "V1", "S1", "S2"), labels)
        } finally {
            sub.delete()
            web.delete()
            wav.delete()
        }
    }

    @Test fun failedPublicPageYieldsFullscreenBeforeManualNavigation() = play {
        // Engine validates the part index before any provider or network access.
        // This keeps a public origin while deterministically failing resolution.
        val page = "https://example.org/watch?clip=snapseal"
        val clip = Clip(page + "#section", "Muestra", itemIndex = -1)
        onActivity { it.playback.open(clip, false) }
        until("No apareció la página de origen.") {
            PlaybackService.instance?.failure != null && text("Abrir en el navegador") != null
        }
        onActivity { activity ->
            val service = checkNotNull(PlaybackService.instance)
            val entry = checkNotNull(service.current)
            assertTrue(entry.recordHistory)
            // Restore the same failed entry in full screen, using a navigation
            // receiver in place of a WebView. No external browser is launched.
            activity.pop()
            val restored = PlayerPage(entry, false, false, true, false, activity.requestedOrientation, null)
            val calls = mutableListOf<Pair<String, Boolean>>()
            lateinit var host: PlayerScreen
            host = PlayerScreen(activity, service, restored) { url, guidance ->
                assertFalse(host.fullscreen)
                assertFalse(service.player.playWhenReady)
                calls.add(url to guidance)
            }
            activity.push(host.root, dispose = host::dispose, onBack = host::back)
            try {
                host.update()
                assertTrue(host.fullscreen)
                assertTrue(calls.isEmpty())
                activity.chooseAction("Abrir en el navegador")
                assertEquals(listOf(page to true), calls)
                assertFalse(host.fullscreen)
                host.visitPage("https://example.org/login?access_token=example")
                host.visitPage("https://example.org/stream.m3u8")
                assertEquals(1, calls.size)
            } finally {
                if (activity.isTop(host.root)) activity.pop()
            }
        }
    }

}

/** Two ID3v2.3 CHAP frames with embedded TIT2 names, followed by 36
 * seconds of silence at 128 kb/s and 48 kHz. */
internal fun chapterAudio(file: File, includeLyrics: Boolean = false, artwork: ByteArray? = null) {
    fun frame(id: String, bytes: ByteArray): ByteArray {
        val buffer = ByteArrayOutputStream()
        DataOutputStream(buffer).use {
            it.writeBytes(id)
            it.writeInt(bytes.size)
            it.writeShort(0)
            it.write(bytes)
        }
        return buffer.toByteArray()
    }
    fun chapter(id: String, start: Int, end: Int, title: String): ByteArray {
        val buffer = ByteArrayOutputStream()
        DataOutputStream(buffer).use {
            it.writeBytes(id)
            it.writeByte(0)
            it.writeInt(start)
            it.writeInt(end)
            it.writeInt(-1)
            it.writeInt(-1)
            it.write(frame("TIT2", byteArrayOf(0) + title.toByteArray(Charsets.ISO_8859_1)))
        }
        return frame("CHAP", buffer.toByteArray())
    }
    val lyrics = if (includeLyrics) {
        val lines = (0 until 120).joinToString("\n") {
            "[00:${(it / 4).toString().padStart(2, '0')}.${(it % 4 * 25).toString().padStart(2, '0')}]Verso $it"
        }
        frame("TXXX", byteArrayOf(0) + "LYRICS".toByteArray() + byteArrayOf(0) + lines.toByteArray())
    } else byteArrayOf()
    val album = if (artwork == null) byteArrayOf() else {
        fun text(id: String, value: String) = frame(id, byteArrayOf(0) + value.toByteArray(Charsets.ISO_8859_1))
        text("TIT2", "Tema local") + text("TPE1", "Artista local") + text("TALB", "Disco local") +
            frame("APIC", byteArrayOf(0) + "image/png".toByteArray() + byteArrayOf(0, 3, 0) + artwork)
    }
    val tags = chapter("a", 0, 12_000, "Inicio") + chapter("b", 12_000, 36_000, "Segundo") + lyrics + album
    DataOutputStream(file.outputStream().buffered()).use { output ->
        output.writeBytes("ID3")
        output.write(byteArrayOf(3, 0, 0))
        for (shift in listOf(21, 14, 7, 0)) output.writeByte((tags.size shr shift) and 127)
        output.write(tags)
        val audio = ByteArray(384)
        audio[0] = 0xff.toByte()
        audio[1] = 0xfb.toByte()
        audio[2] = 0x94.toByte()
        audio[3] = 0xc0.toByte()
        repeat(1500) { output.write(audio) }
    }
}
