package org.snapseal.nativeapp

import android.content.Context
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Rect
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.os.SystemClock
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.ScrollView
import android.widget.TextView
import androidx.lifecycle.Lifecycle
import androidx.media3.common.Player
import androidx.media3.ui.PlayerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlayerInlineTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    // Missing authority. Engine.inspect rejects this before looking up a host.
    private val first = Clip("https:///snapseal-no-host", "Uno", itemIndex = 1)
    private val second = first.copy(title = "Dos", itemIndex = 2)

    private fun View.find(where: (View) -> Boolean): View? {
        if (where(this)) return this
        if (this is ViewGroup) for (i in 0 until childCount) {
            getChildAt(i).find(where)?.let { return it }
        }
        return null
    }

    private fun View.button(name: String) = checkNotNull(find {
        it.isShown && it.contentDescription == context.uiText(name)
    }) { name }

    private fun ActivityScenario<MainActivity>.await(label: String, check: (MainActivity) -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 8_000L
        var ready = false
        while (!ready && SystemClock.elapsedRealtime() < deadline) {
            onActivity { ready = check(it) }
            if (!ready) SystemClock.sleep(50)
        }
        assertTrue(label, ready)
    }

    private fun play(action: ActivityScenario<MainActivity>.() -> Unit) {
        var idle = false
        instrumentation.runOnMainSync { idle = PlaybackService.instance?.current == null }
        assumeTrue("Ya hay una reproducción en curso.", idle)
        assertNull(linkIn(first.url))
        val prefs = context.prefs.all.toMap()
        val visited = context.getSharedPreferences("community", Context.MODE_PRIVATE)
        val watched = visited.getString("watched", null)
        val positions = context.videoPositionStore.all.toMap()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            try { scenario.action() } finally { scenario.onActivity { it.playback.stop() } }
        }
        assertTrue(prefs == context.prefs.all)
        assertTrue(watched == visited.getString("watched", null))
        assertTrue(positions == context.videoPositionStore.all)
    }

    @Test fun narrowDataConsentScrollsToBothActionsWithLargeText() = play {
        onActivity { a ->
            var cancelled = false
            var continued = false
            val prompt = a.videoDataConsent({ cancelled = true }, { continued = true })
            fun text(label: String) = (prompt.find { it is TextView && it.text.toString() == label } as TextView)
                .apply { setTextSize(TypedValue.COMPLEX_UNIT_PX, a.dp(24).toFloat()) }
            val message = text(a.getString(R.string.player_data_warning_video))
            val cancel = text(a.uiText("Cancelar"))
            val proceed = text(a.uiText("Continuar"))
            val width = a.dp(208)
            val height = a.dp(117)
            prompt.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
            prompt.layout(0, 0, width, height)
            assertTrue(message.lineCount > 1)
            assertEquals(0, checkNotNull(message.layout).getEllipsisCount(message.lineCount - 1))
            val buttons = cancel.parent as View
            assertTrue(buttons.bottom > height)
            prompt.scrollTo(0, buttons.bottom)
            assertTrue(buttons.top >= prompt.scrollY && buttons.bottom <= prompt.scrollY + height)
            assertTrue(buttons.left >= 0 && buttons.right <= width)
            assertTrue(cancel.right <= proceed.left)
            assertTrue(cancel.isFocusable && proceed.isFocusable)
            assertTrue(cancel.performClick())
            assertTrue(cancelled)
            assertFalse(continued)
            assertTrue(proceed.performClick())
            assertTrue(continued)
        }
    }

    @Test fun recyclingInvalidatesTheOriginalTapAndReleasesTheInlineSurface() = play {
        lateinit var adapter: SearchResultList
        lateinit var holder: ViewGroup
        lateinit var slot: FeedPlayerSlot
        lateinit var entry: PlayEntry
        lateinit var surface: PlayerView
        onActivity { a ->
            val initial = PlaybackService.instance
            adapter = SearchResultList(a) { listOf(first, second) }
            adapter.addVideo(first, true)
            adapter.addVideo(second, true)
            holder = adapter.getView(0, null, adapter.list) as ViewGroup
            slot = holder.find { it is FeedPlayerSlot } as FeedPlayerSlot
            a.push(a.column().apply { put(holder) })
            val old = slot.generation
            assertTrue(slot.accepts(first, old))
            assertSame(holder, adapter.getView(1, holder, adapter.list))
            assertSame(slot, holder.find { it is FeedPlayerSlot })
            assertFalse(slot.accepts(first, old))
            assertFalse(slot.accepts(second, old))
            assertTrue(slot.accepts(second, slot.generation))
            assertNull(holder.find { it is PlayerView })
            assertSame(initial, PlaybackService.instance)
            // Even a stale handler with the right URL must reject the old item index.
            a.playback.playInline(slot, first)
            assertNull(PlaybackService.instance?.current)
            assertTrue(slot.button(a.uiFormat("Reproducir {0}", second.title)).performClick())
        }
        await("Falta el reproductor de la tarjeta") {
            val svc = PlaybackService.instance
            svc?.current?.clip == second && svc.failure != null && slot.find { it is PlayerView } != null
        }
        onActivity { a ->
            val svc = checkNotNull(PlaybackService.instance)
            entry = checkNotNull(svc.current)
            surface = slot.find { it is PlayerView } as PlayerView
            assertSame(svc.player, surface.player)
            assertFalse(a.playback.mini.isShown)
            assertTrue(slot.button("Pantalla completa").performClick())
            assertNull(surface.player)
            assertNull(slot.find { it is PlayerView })
            assertSame(entry, svc.current)
            a.back()
        }
        await("La pantalla completa no volvió a la tarjeta") {
            it.canFinishAction(slot) && surface.player === PlaybackService.instance?.player
        }
        onActivity { a ->
            assertTrue(slot.button("Detalles").performClick())
            assertNull(surface.player)
            assertSame(entry, PlaybackService.instance?.current)
            a.back()
        }
        await("No se recuperó la superficie original") { it.canFinishAction(slot) && surface.player != null }
        onActivity {
            assertSame(holder, adapter.getView(0, holder, adapter.list))
            assertSame(slot, holder.find { it is FeedPlayerSlot })
            assertNull(surface.player)
            assertNull(slot.find { it is PlayerView })
            assertNull(slot.displaced)
        }
        await("No apareció la barra al reciclar") { it.playback.mini.isShown }
        onActivity { a ->
            assertSame(entry, PlaybackService.instance?.current)
            assertNotNull(slot.button(a.uiFormat("Reproducir {0}", first.title)))
            assertNull(slot.find { it.contentDescription == a.uiFormat("Reproducir {0}", second.title) })
        }
    }

    @Test fun headphonesKeepTheListVisibleAndRejectThePreviousBinding() = play {
        lateinit var row: FeedVideoCard
        lateinit var slot: FeedPlayerSlot
        lateinit var page: View
        onActivity { a ->
            row = FeedVideoCard(a, { listOf(first, second) })
            row.bind(first)
            slot = row.view.find { it is FeedPlayerSlot } as FeedPlayerSlot
            page = a.column().apply { put(row.view) }
            a.push(page)
        }
        await("Falta la tarjeta para escuchar") { slot.width > 0 && slot.accepts(first, slot.generation) }
        onActivity { a ->
            row.bind(second)
            a.playback.listenFromFeed(slot, first)
            assertNull(PlaybackService.instance?.current)
            assertTrue(row.view.button(a.uiFormat("Escuchar {0}", second.title)).performClick())
        }
        await("Falta la burbuja de música") { a ->
            val svc = PlaybackService.instance
            svc?.audioOnly == true && svc.failure != null &&
                a.window.decorView.find { it is PlayerMini && it.isShown && it.width > 0 } != null
        }
        onActivity { a ->
            val svc = checkNotNull(PlaybackService.instance)
            assertTrue(a.isTop(page))
            assertEquals(second, svc.current?.clip)
            assertTrue(svc.current?.music == true)
            assertEquals(1, svc.queue.size)
            assertNull(a.window.decorView.find { it is PlayerView })
            assertFalse(a.playback.mini.isShown)
            val floating = checkNotNull(a.window.decorView.find { it is PlayerMini })
            assertNotNull(floating.button(checkNotNull(svc.failure)))
            assertTrue(floating.button(a.uiFormat("Opciones de {0}", second.title)).performClick())
            assertNotNull(floating.button("Detener"))
        }
    }

    @Test fun scrollingOutUsesTheLoadedCoverAndReturningDoesNotStartPlayback() = play {
        lateinit var slot: FeedPlayerSlot
        lateinit var list: ScrollView
        lateinit var owner: PlayEntry
        lateinit var original: PlayerView
        var current: Bitmap? = null
        val poster = Bitmap.createBitmap(24, 16, Bitmap.Config.ARGB_8888)
        onActivity { a ->
            slot = FeedPlayerSlot(a) {}
            slot.setup(View(a)) { current }
            slot.bind(first, true)
            list = a.scroll(a.column().apply {
                put(slot)
                put(View(a), full, 2_000)
            })
            a.push(a.column().apply { put(list, full, 0, 1f) })
        }
        await("La portada no llegó a quedar visible") { slot.width > 0 && slot.accepts(first, slot.generation) }
        onActivity { a ->
            assertTrue(slot.button(a.uiFormat("Reproducir {0}", first.title)).performClick())
        }
        await("Falta la superficie inicial") {
            PlaybackService.instance?.failure != null && slot.find { it is PlayerView } != null
        }
        onActivity {
            val service = checkNotNull(PlaybackService.instance)
            owner = checkNotNull(service.current)
            original = slot.find { it is PlayerView } as PlayerView
            assertSame(service.player, original.player)
            // The cover arrives after the tap, before the row goes out of view.
            current = poster
            list.scrollTo(0, slot.height + 16)
        }
        await("La tarjeta no soltó la superficie al salir") {
            original.player == null && it.playback.mini.isShown && slot.displaced == null
        }
        onActivity { a ->
            val image = a.playback.mini.getChildAt(0) as ImageView
            assertFalse(image is ArtworkView)
            assertSame(poster, (image.drawable as BitmapDrawable).bitmap)
            assertFalse(slot.accepts(first, slot.generation))
            a.playback.playInline(slot, first)
            assertNull(slot.find { it is PlayerView })
            list.scrollTo(0, 0)
        }
        await("No regresó la tarjeta") { slot.accepts(first, slot.generation) }
        onActivity { a ->
            assertNotNull(slot.button(a.uiFormat("Reproducir {0}", first.title)))
            assertNull(slot.find { it is PlayerView })
            assertTrue(a.playback.mini.isShown)
            assertSame(owner, PlaybackService.instance?.current)
            assertTrue(slot.button(a.uiFormat("Reproducir {0}", first.title)).performClick())
        }
        await("La tarjeta no recuperó la sesión") {
            slot.find { it is PlayerView } != null && !it.playback.mini.isShown
        }
        onActivity {
            assertSame(owner, PlaybackService.instance?.current)
            val returned = slot.find { it is PlayerView } as PlayerView
            assertSame(PlaybackService.instance?.player, returned.player)
            assertTrue(slot.button("Minimizar").performClick())
            assertNull(returned.player)
        }
        await("Falta la barra tras minimizar") { it.playback.mini.isShown }
    }

    @Test fun stoppingAndRecreatingDoesNotRebindAnOldCardOrFetchMissingArtwork() = play {
        lateinit var slot: FeedPlayerSlot
        lateinit var surface: PlayerView
        lateinit var owner: PlayEntry
        val clip = first.copy(cover = "https:///snapseal-no-authority/image.jpg")
        onActivity { a ->
            slot = FeedPlayerSlot(a) {}
            slot.setup(View(a))
            slot.bind(clip, true)
            a.push(a.column().apply { put(slot) })
            assertTrue(slot.button(a.uiFormat("Reproducir {0}", clip.title)).performClick())
        }
        await("Sin conexión al reproductor") {
            PlaybackService.instance?.failure != null && slot.find { it is PlayerView } != null
        }
        onActivity {
            owner = checkNotNull(PlaybackService.instance?.current)
            surface = slot.find { it is PlayerView } as PlayerView
        }
        moveToState(Lifecycle.State.CREATED)
        moveToState(Lifecycle.State.RESUMED)
        await("No se mostró la barra al volver") { it.playback.mini.isShown }
        onActivity { a ->
            assertNull(surface.player)
            assertNull(slot.displaced)
            assertSame(owner, PlaybackService.instance?.current)
            assertFalse(a.playback.mini.getChildAt(0) is ArtworkView)
        }
        recreate()
        await("Se perdió la sesión al recrear la actividad") { it.playback.mini.isShown }
        onActivity { a ->
            assertFalse(a.playback.mini.getChildAt(0) is ArtworkView)
            assertSame(owner, PlaybackService.instance?.current)
            assertNull(a.window.decorView.find { it is PlayerView })
        }
    }

    private fun localMedia(action: ActivityScenario<MainActivity>.(Media) -> Unit): Unit = runBlocking {
        context.inScratch { dir ->
            val assets = instrumentation.context.assets
            val files = checkNotNull(assets.list("segments")).filter { it.endsWith(".mpd") || it.endsWith(".m4s") }
            for (name in files) assets.open("segments/$name").use { input ->
                dir.resolve(name).outputStream().use(input::copyTo)
            }
            val source = Source(Uri.fromFile(dir.resolve("clip.mpd")).toString(), emptyMap(), "dash")
            val info = Media(first, listOf(Format("64p", "v", false)), listOf(source))
            play { action(info) }
        }
    }

    @Test fun switchingToAudioDuringResolutionKeepsOneRequestAndRespectsPause() = localMedia { info ->
        // ShortPreload intentionally refuses private entries. This generated
        // item has no host, stays paused and uses the injected local resolver.
        val item = PlayEntry(clip = first, short = true)
        val requests = java.util.concurrent.atomic.AtomicInteger()
        val ready = CompletableDeferred<Media>()
        onActivity { it.playback.preview(Clip("file:///snapseal-local-test", "Test")) }
        await("Sin servicio") { PlaybackService.instance?.failure != null }
        onActivity { a ->
            a.back()
            val svc = checkNotNull(PlaybackService.instance)
            svc.enqueue(listOf(item), next = true)
            svc.shortPreload.offer(item) { requests.incrementAndGet(); ready.await() }
            svc.jump(svc.index + 1, play = false)
            assertTrue(svc.loading)
            assertFalse(svc.audioOnly)
            svc.listenInBackground()
            assertTrue(svc.audioOnly && svc.playPending)
            svc.videoFromFeed(PlayEntry(clip = first))
            assertTrue(svc.audioOnly)
            svc.videoFromFeed(item)
            assertTrue(!svc.audioOnly && svc.playPending)
            svc.listenInBackground()
            svc.requestPlayback(false)
            assertTrue(svc.audioOnly && !svc.playPending)
            ready.complete(info)
        }
        await("El MPD de prueba no se preparó en audio") {
            val svc = PlaybackService.instance
            svc?.media === info && svc.player.playbackState == Player.STATE_READY
        }
        onActivity {
            val svc = checkNotNull(PlaybackService.instance)
            assertSame(item, svc.current)
            assertEquals(1, requests.get())
            assertNull(svc.played)
            assertEquals(2, svc.queue.size)
            assertTrue(svc.audioOnly)
            assertFalse(svc.player.playWhenReady)
            assertTrue(svc.player.currentTracks.isTypeSelected(androidx.media3.common.C.TRACK_TYPE_AUDIO))
            assertFalse(svc.player.currentTracks.isTypeSelected(androidx.media3.common.C.TRACK_TYPE_VIDEO))
            svc.videoFromFeed(item)
        }
        await("No volvió el vídeo de la misma publicación") {
            val svc = PlaybackService.instance
            svc?.media === info && !svc.audioOnly && svc.player.playbackState == Player.STATE_READY &&
                svc.player.currentTracks.isTypeSelected(androidx.media3.common.C.TRACK_TYPE_VIDEO)
        }
        onActivity {
            val svc = checkNotNull(PlaybackService.instance)
            assertSame(item, svc.current)
            assertFalse(svc.player.playWhenReady)
            assertNull(svc.played)
            assertEquals(1, requests.get())
        }
    }

    @Test fun aPostMayExpandIntoSeveralPartsWithoutReleasingItsCard() = localMedia { info ->
        val root = first.copy(itemIndex = 0)
        val owner = PlayEntry(clip = root, short = true)
        val later = info.copy(clip = second)
        val manifest = info.copy(parts = listOf(info, later))
        lateinit var slot: FeedPlayerSlot
        lateinit var surface: PlayerView
        lateinit var card: PlayerInline
        onActivity { it.playback.preview(Clip("file:///snapseal-local-test", "Test")) }
        await("Sin servicio") { PlaybackService.instance?.failure != null }
        onActivity { a ->
            a.back()
            val service = checkNotNull(PlaybackService.instance)
            service.enqueue(listOf(owner), next = true)
            service.shortPreload.offer(owner) { manifest }
            service.jump(service.index + 1, play = false)
            slot = FeedPlayerSlot(a) {}
            slot.setup(View(a))
            slot.bind(root, true)
            a.push(a.column().apply { put(slot) })
        }
        await("No se resolvió el primer vídeo de la publicación") {
            val service = PlaybackService.instance
            service?.current?.clip == first && service.player.playbackState == Player.STATE_READY && slot.width > 0
        }
        onActivity { a ->
            val service = checkNotNull(PlaybackService.instance)
            assertSame(owner, service.current?.feedOwner)
            card = PlayerInline(a, slot, slot.parent as View, service, owner,
                expand = { _, _ -> error("Expansión imprevista") }, minimize = { card.dispose() })
            card.update()
            surface = slot.find { it is PlayerView } as PlayerView
            assertSame(service.player, surface.player)
        }
        await("No se activaron los controles de la publicación") {
            slot.find { it is ChapterSlider && it.isEnabled && it.width > 0 } != null
        }
        onActivity {
            val service = checkNotNull(PlaybackService.instance)
            val progress = slot.find { it is ChapterSlider } as ChapterSlider
            assertEquals(it.dp(32), progress.height)
            assertEquals(it.dp(60), slot.button("Siguiente").width)
            assertEquals(it.dp(60), slot.button("Siguiente").height)
            progress.drag(cancel = false)
            assertTrue(service.player.currentPosition > 1_700L)
            val upcoming = checkNotNull(service.upcoming())
            assertEquals(second, upcoming.clip)
            val waiting = CompletableDeferred<Media>()
            service.shortPreload.offer(upcoming) { waiting.await() }
            assertTrue(slot.button("Siguiente").performClick())
            service.requestPlayback(false)
            waiting.complete(later)
            assertSame(owner, service.current?.feedOwner)
        }
        await("No se resolvió el segundo vídeo") {
            val service = PlaybackService.instance
            service?.current?.clip == second && service.player.playbackState == Player.STATE_READY
        }
        onActivity {
            val service = checkNotNull(PlaybackService.instance)
            card.update()
            assertTrue(card.owns(service))
            assertSame(surface, slot.find { it is PlayerView })
            assertSame(service.player, surface.player)
            assertFalse(service.player.playWhenReady)
            assertNotNull(slot.button("Anterior"))
            assertTrue(service.player.currentPosition < 300)
            card.dispose()
            assertNull(surface.player)
        }
    }

    @Test fun retainingAndCancellingGesturesOnTheLocalManifestKeepOnePausedPlayer() = localMedia { info ->
        lateinit var slot: FeedPlayerSlot
        lateinit var controller: PlayerInline
        var held = 0
        var minimized = 0
        val expanded = mutableListOf<Pair<Boolean, Boolean>>()
        onActivity { it.playback.preview(Clip("file:///snapseal-local-test", "Test")) }
        await("Sin servicio") { PlaybackService.instance?.failure != null }
        onActivity { a ->
            a.back()
            val svc = checkNotNull(PlaybackService.instance)
            val item = PlayEntry(clip = first, short = true)
            svc.enqueue(listOf(item), next = true)
            svc.shortPreload.offer(item) { info }
            svc.jump(svc.index + 1, resumeMs = 800, play = false)
            slot = FeedPlayerSlot(a) { held++ }
            slot.setup(View(a))
            slot.bind(first, true)
            a.push(a.column().apply { put(slot) })
        }
        await("No se cargó el MPD en pausa") {
            val svc = PlaybackService.instance
            svc?.media === info && svc.player.playbackState == Player.STATE_READY && slot.width > 0
        }
        onActivity { a ->
            val svc = checkNotNull(PlaybackService.instance)
            assertTrue(slot.button(a.uiFormat("Reproducir {0}", first.title)).performLongClick())
            assertEquals(1, held)
            controller = PlayerInline(a, slot, slot.parent as View, svc, checkNotNull(svc.current),
                expand = { full, automatic -> expanded.add(full to automatic) },
                minimize = { minimized++; controller.dispose() })
            controller.update()
        }
        await("Sin avance") {
            val video = PlaybackService.instance?.player?.videoSize
            video != null && video.width > 0 && slot.find { it is ChapterSlider && it.isEnabled && it.width > 0 } != null
        }
        // Resize during a real seek and release the same finger once the
        // timeline is narrower. The old UP must not seek at the new scale.
        lateinit var release: (Boolean) -> Unit
        lateinit var heading: TextView
        lateinit var original: PlayerView
        var position = 0L
        var originalWidth = 0
        var fontSize = 0f
        onActivity { a ->
            val slider = slot.find { it is ChapterSlider } as ChapterSlider
            original = slot.find { it is PlayerView } as PlayerView
            position = checkNotNull(original.player).currentPosition
            originalWidth = slot.width
            heading = slot.find { it is TextView && it.text.toString() == first.title } as TextView
            fontSize = heading.textSize
            release = slider.beginDrag()
            heading.setTextSize(TypedValue.COMPLEX_UNIT_PX, a.dp(26).toFloat())
            slot.layoutParams = slot.layoutParams.apply { width = a.dp(208) }
        }
        await("Sin medición de la tarjeta estrecha") { slot.width == it.dp(208) && heading.maxLines == 1 }
        onActivity { a ->
            release(false)
            val player = checkNotNull(PlaybackService.instance).player
            assertSame(player, original.player)
            assertFalse(player.playWhenReady)
            assertEquals(position, player.currentPosition)
            fun View.inCard() = Rect().also {
                getDrawingRect(it)
                slot.offsetDescendantRectToMyCoords(this, it)
            }
            val center = slot.button("Reproducir").inCard()
            val slider = slot.button("Posición de reproducción").inCard()
            assertTrue(slot.button("Minimizar").inCard().bottom <= center.top + 1)
            assertTrue(center.height() >= a.dp(44))
            assertTrue(center.bottom <= slider.top + 1)
            assertTrue(slider.width() >= a.dp(46))
            heading.setTextSize(TypedValue.COMPLEX_UNIT_PX, fontSize)
            slot.layoutParams = slot.layoutParams.apply { width = full }
        }
        await("Sin retorno al ancho inicial") { slot.width == originalWidth }
        onActivity {
            val player = checkNotNull(PlaybackService.instance).player
            assertSame(original, slot.find { it is PlayerView })
            assertEquals(position, player.currentPosition)
            controller.configurationChanged(Configuration.ORIENTATION_PORTRAIT)
            controller.configurationChanged(Configuration.ORIENTATION_LANDSCAPE)
            controller.configurationChanged(Configuration.ORIENTATION_LANDSCAPE)
            val expected = if (it.isInMultiWindowMode) emptyList() else listOf(true to true)
            assertEquals(expected, expanded)
            controller.suspendWork()
            controller.configurationChanged(Configuration.ORIENTATION_PORTRAIT)
            controller.configurationChanged(Configuration.ORIENTATION_LANDSCAPE)
            assertEquals(expected, expanded)
            controller.update()
            val before = player.currentPosition
            val thumb = slot.find { it is ChapterSlider } as ChapterSlider
            val surface = slot.find { it is PlayerView } as PlayerView
            assertSame(player, surface.player)
            assertTrue(slot.button("Mostrar u ocultar controles").performLongClick())
            assertEquals(2, held)
            thumb.drag(cancel = true)
            assertEquals(before, player.currentPosition)
            thumb.drag(cancel = false)
            assertTrue(player.currentPosition > 1_700L)
            val seek = player.currentPosition
            controller.park()
            assertNull(surface.player)
            controller.update()
            assertSame(player, surface.player)
            assertEquals(seek, player.currentPosition)
            assertFalse(player.playWhenReady)
            slot.bind(second, true)
            assertEquals(1, minimized)
            assertNull(slot.displaced)
            assertNull(surface.player)
            assertFalse(controller.attached)
        }
    }

    /** The card's shell is a hostless URL. Its only playable part is the
     * MPD packaged with the test, so neither the list nor the player needs a network. */
    @Test fun activityRotationReturnsTheSamePausedSurfaceToItsCardAndScrollPosition() = localMedia { info ->
        assumeTrue(InstrumentationRegistry.getArguments().getString("rotate") == "true")
        var initial = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        var canRotate = false
        onActivity { a ->
            initial = a.requestedOrientation
            canRotate = !a.isInMultiWindowMode && !a.isInPictureInPictureMode &&
                a.resources.configuration.smallestScreenWidthDp < 600
        }
        assumeTrue(canRotate)
        try {
            onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
            await("No llegó la orientación vertical") {
                it.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
            }
            lateinit var page: View
            lateinit var scroll: ScrollView
            lateinit var slot: FeedPlayerSlot
            onActivity { a ->
                val row = FeedVideoCard(a, { listOf(first) }).apply { bind(first) }.view
                slot = row.find { it is FeedPlayerSlot } as FeedPlayerSlot
                scroll = a.scroll(a.column().apply {
                    put(View(a), full, 64)
                    put(row)
                    put(View(a), full, 1_500)
                })
                page = a.column().apply { put(scroll, full, 0, 1f) }
                a.push(page)
            }
            await("No se montó la tarjeta") { slot.width > 0 && slot.accepts(first, slot.generation) }
            var offset = 0
            onActivity { a ->
                offset = a.dp(32)
                scroll.scrollTo(0, offset)
                assertTrue(slot.button(a.uiFormat("Reproducir {0}", first.title)).performClick())
            }
            await("No se abrió el reproductor de la tarjeta") {
                PlaybackService.instance?.failure != null && slot.find { it is PlayerView } != null
            }
            lateinit var item: PlayEntry
            lateinit var original: PlayerView
            lateinit var player: Player
            onActivity {
                val service = checkNotNull(PlaybackService.instance)
                val owner = checkNotNull(service.current)
                assertEquals(first, owner.clip)
                original = slot.find { it is PlayerView } as PlayerView
                player = service.player
                assertSame(player, original.player)
                val part = Transfer(java.util.UUID.randomUUID().toString(), "Parte local", "", info.formats.first(),
                    stage = Stage.DONE, uri = info.streams.single().url, extension = "mpd")
                // Use the same ownership relationship as a multi-part post.
                item = PlayEntry(local = part, origin = owner, recordHistory = false)
                service.enqueue(listOf(item), next = true)
                service.jump(service.index + 1, resumeMs = 800, play = false)
            }
            await("Falta el fotograma de la tarjeta") {
                player.playbackState == Player.STATE_READY && player.videoSize.width > player.videoSize.height &&
                    player.currentPosition > 0 && original.player === player && original.isShown
            }
            var stamp = -1L
            var binding = -1L
            onActivity { a ->
                stamp = player.currentPosition
                binding = slot.generation
                assertTrue(a.isTop(page))
                assertEquals(offset, scroll.scrollY)
                assertFalse(player.playWhenReady)
                a.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            }
            lateinit var enlarged: PlayerView
            await("La tarjeta no se amplió al girar") { a ->
                val root = a.window.decorView
                val surface = root.find { it is PlayerView && it.player === player && it.isShown } as? PlayerView
                if (surface != null) enlarged = surface
                a.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE &&
                    surface != null && surface !== original && surface.height > root.height * .8 &&
                    a.controlNamed(a.uiText("Salir de pantalla completa")) != null
            }
            fun verify() {
                assertSame(item, PlaybackService.instance?.current)
                assertEquals(binding, slot.generation)
                assertEquals(stamp, player.currentPosition)
                assertFalse(player.playWhenReady)
                assertEquals(1, player.mediaItemCount)
            }
            onActivity { a ->
                verify()
                assertNull(original.player)
                assertNull(slot.find { it is PlayerView })
                assertSame(player, enlarged.player)
                assertFalse(a.playback.mini.isShown)
                a.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            }
            await("No se recuperó la misma superficie en la lista") { a ->
                a.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT &&
                    a.isTop(page) && a.canFinishAction(slot) && original.player === player &&
                    original.isShown && original.width == slot.width && original.height == slot.height
            }
            onActivity { a ->
                verify()
                assertNull(enlarged.player)
                assertSame(original, slot.find { it is PlayerView })
                assertEquals(offset, scroll.scrollY)
                assertEquals(slot.width * 9 / 16, slot.height)
                assertNotNull(slot.button("Detalles"))
                assertFalse(a.playback.mini.isShown)
            }
        } finally {
            onActivity { it.requestedOrientation = initial }
        }
    }

    /** Uses only the test activity's orientation, never the user's system setting. */
    @Test fun activityRotationPreservesAPausedVideoAndRestoresThePortraitControls() = localMedia { info ->
        assumeTrue(InstrumentationRegistry.getArguments().getString("rotate") == "true")
        var initial = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        var canRotate = false
        onActivity { a ->
            initial = a.requestedOrientation
            canRotate = !a.isInMultiWindowMode && !a.isInPictureInPictureMode &&
                a.resources.configuration.smallestScreenWidthDp < 600
        }
        assumeTrue(canRotate)
        try {
            onActivity { a ->
                a.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                a.playback.preview(Clip("file:///snapseal-local-test", "Test"))
            }
            await("Sin servicio en vertical") { a ->
                a.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT &&
                    PlaybackService.instance?.failure != null
            }
            val test = Transfer(java.util.UUID.randomUUID().toString(), "Clip local", first.url, info.formats.first(),
                stage = Stage.DONE, uri = info.streams.single().url, extension = "mpd")
            val item = PlayEntry(local = test, recordHistory = false)
            onActivity {
                val service = checkNotNull(PlaybackService.instance)
                service.enqueue(listOf(item), next = true)
                service.jump(service.index + 1, resumeMs = 800, play = false)
            }
            fun MainActivity.surface(): PlayerView? = window.decorView.match {
                it is PlayerView && it.player != null && it.isShown
            } as? PlayerView
            await("Sin fotograma local en vertical") { a ->
                val player = a.surface()?.player
                player != null && player.videoSize.width > player.videoSize.height &&
                    player.playbackState == Player.STATE_READY && a.controlNamed(a.uiText("Pantalla completa")) != null
            }
            lateinit var original: PlayerView
            lateinit var player: Player
            var time = -1L
            onActivity { a ->
                original = checkNotNull(a.surface())
                player = checkNotNull(original.player)
                assertFalse(player.playWhenReady)
                time = player.currentPosition
                assertTrue(time > 0)
                a.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            }
            await("El giro no abrió la pantalla completa") { a ->
                a.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE &&
                    a.controlNamed(a.uiText("Salir de pantalla completa")) != null &&
                    original.height > a.window.decorView.height * .8
            }
            fun verify(a: MainActivity) {
                assertSame(item, PlaybackService.instance?.current)
                assertSame(original, a.surface())
                assertSame(player, original.player)
                assertEquals(time, player.currentPosition)
                assertFalse(player.playWhenReady)
                assertEquals(1, player.mediaItemCount)
            }
            onActivity { a ->
                verify(a)
                a.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            }
            await("Al volver faltan los controles de la ficha") { a ->
                a.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT &&
                    a.controlNamed(a.uiText("Pantalla completa")) != null &&
                    original.height in 1..a.window.decorView.height / 2
            }
            onActivity(::verify)
        } finally {
            onActivity { it.requestedOrientation = initial }
        }
    }

    private fun ChapterSlider.drag(cancel: Boolean) = beginDrag()(cancel)

    private fun ChapterSlider.beginDrag(): (Boolean) -> Unit {
        val start = SystemClock.uptimeMillis() - 200L
        fun touch(action: Int, time: Long, x: Float) {
            val event = MotionEvent.obtain(start, start + time, action, width * x, height * .5f, 0)
            try { dispatchTouchEvent(event) } finally { event.recycle() }
        }
        touch(MotionEvent.ACTION_DOWN, 0L, .16f)
        touch(MotionEvent.ACTION_MOVE, 65L, .46f)
        touch(MotionEvent.ACTION_MOVE, 160L, .78f)
        assertTrue(progress > max / 2)
        return { cancel -> touch(if (cancel) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP, 200L, .78f) }
    }
}
