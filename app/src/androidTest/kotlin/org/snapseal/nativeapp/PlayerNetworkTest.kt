package org.snapseal.nativeapp

import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import androidx.media3.common.Player
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlin.math.abs
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Explicit opt-in only. The test drives SnapSeal views, never the launcher or Settings. */
@RunWith(AndroidJUnit4::class)
class PlayerNetworkTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val sample = Clip("https://interactive-examples.mdn.mozilla.net/media/cc0-videos/flower.mp4",
        "Flor · MDN (CC0)")

    private fun View.control(name: String): View? {
        if (!isShown) return null
        if (contentDescription?.toString() == context.uiText(name)) return this
        if (this is ViewGroup) {
            for (i in 0 until childCount) getChildAt(i).control(name)?.let { return it }
        }
        return null
    }

    private fun waitFor(reason: String, timeout: Long = 10_000, condition: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + timeout
        var result = false
        var diagnostic = ""
        do {
            instrumentation.runOnMainSync {
                result = condition()
                val service = PlaybackService.instance
                diagnostic = when {
                    service == null -> "sin servicio"
                    service.loading -> "resolviendo el enlace"
                    service.failure != null -> "falló el extractor"
                    else -> service.player.playerError?.errorCodeName
                        ?: "estado ${service.player.playbackState}"
                }
            }
            if (result) return
            SystemClock.sleep(120)
        } while (SystemClock.elapsedRealtime() < end)
        throw AssertionError("$reason ($diagnostic)")
    }

    private fun checkProgress(reason: String) {
        var start = 0L
        instrumentation.runOnMainSync { start = checkNotNull(PlaybackService.instance).player.currentPosition }
        SystemClock.sleep(550)
        waitFor(reason, 6000) {
            val service = PlaybackService.instance
            service?.current?.key == sample.url && service.player.isPlaying &&
                abs(service.player.currentPosition - start) > 200L
        }
    }

    @Test fun onlineVideoContinuesInMiniAndPictureInPicture() {
        assumeTrue("Requiere -e network true",
            InstrumentationRegistry.getArguments().getString("network") == "true")
        assumeTrue("El dispositivo no admite el modo imagen en imagen.",
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE))
        var occupied = false
        instrumentation.runOnMainSync {
            val service = PlaybackService.instance
            occupied = service?.loading == true || service?.player?.currentMediaItem != null
        }
        assumeTrue("Hay un contenido abierto en el reproductor.", !occupied)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var activity: MainActivity
            scenario.onActivity { activity = it }
            val community = context.getSharedPreferences("community", Context.MODE_PRIVATE)
            val history = community.getString("watched", null)
            val preferences = context.prefs.all.toMap()
            try {
                instrumentation.runOnMainSync { activity.playback.preview(sample) }
                waitFor("No se inició la previsualización") { PlaybackService.instance?.current?.key == sample.url }
                // This short sample can end during Android's PiP animation.
                // Repeat is session-only and is never written to preferences.
                instrumentation.runOnMainSync { PlaybackService.instance?.repeat(Player.REPEAT_MODE_ONE) }
                waitFor("No comenzó el vídeo CC0 de MDN", 95_000) {
                    val player = PlaybackService.instance?.player
                    player?.isPlaying == true && player.videoSize.width > 0
                }
                instrumentation.runOnMainSync { activity.back() }
                waitFor("No se mostró la barra inferior") { activity.playback.mini.isShown }
                checkProgress("El vídeo se detuvo al minimizar")
                instrumentation.runOnMainSync { activity.playback.mini.performClick() }
                waitFor("No apareció el botón de ventana flotante") {
                    val root = activity.window.decorView
                    val button = root.control("Ventana flotante")
                    if (button == null) root.control("Mostrar u ocultar controles")?.performClick()
                    button != null && button.width > 0
                }
                instrumentation.runOnMainSync {
                    checkNotNull(activity.window.decorView.control("Ventana flotante")).performClick()
                }
                waitFor("Android no activó el modo imagen en imagen") { activity.isInPictureInPictureMode }
                checkProgress("El vídeo se detuvo en la ventana flotante")
                instrumentation.runOnMainSync { activity.playback.stop() }
                waitFor("No se cerró el reproductor") {
                    val service = PlaybackService.instance
                    (service == null || service.current == null && !service.player.isPlaying) &&
                        (activity.isFinishing || activity.isDestroyed || !activity.isInPictureInPictureMode)
                }
            } finally {
                instrumentation.runOnMainSync {
                    if (PlaybackService.instance?.current?.key == sample.url) activity.playback.stop()
                }
            }
            assertTrue("Se modificó el historial de reproducción.", history == community.getString("watched", null))
            assertTrue("Se modificaron las preferencias de la aplicación.", preferences == context.prefs.all)
        }
    }
}
