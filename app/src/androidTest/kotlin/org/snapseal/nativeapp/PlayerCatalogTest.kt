package org.snapseal.nativeapp

import android.content.ComponentName
import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.util.concurrent.ListenableFuture
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONArray
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Opt-in decoder checks for the same public fixtures as DiscoveryNetworkTest.
 * The report stores site names, coarse results and timings only. */
@RunWith(AndroidJUnit4::class)
class PlayerCatalogTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val args get() = InstrumentationRegistry.getArguments()
    private var rendered = false
    private val listener = object : Player.Listener {
        override fun onRenderedFirstFrame() { rendered = true }
    }

    private fun subset(samples: JSONArray): Set<String>? {
        val selected = args.getString("subset").orEmpty().split(',')
            .map(String::trim).filter { it.isNotEmpty() }.toSet()
        if (selected.isEmpty()) return null
        val available = (0 until samples.length()).map { samples.getJSONObject(it).getString("name") }.toSet()
        val missing = selected - available
        require(missing.isEmpty()) { "No se reconocen los sitios ${missing.joinToString()}." }
        return selected
    }

    private fun resolvedSites(): Set<String>? {
        if (args.getString("resolvedOnly") != "true") return null
        val report = File(context.cacheDir, if (args.getString("additional") == "true") "media-additional.tsv" else "media-check.tsv")
        assumeTrue("Ejecuta DiscoveryNetworkTest.publicMedia primero.", report.isFile)
        val names = report.readLines().drop(1).filter {
            Regex("streams=[1-9]").containsMatchIn(it.substringAfter('\t'))
        }.map { it.substringBefore('\t') }.toSet()
        assumeTrue("El informe no contiene fuentes reproducibles.", names.isNotEmpty())
        return names
    }

    private fun probe(activity: MainActivity, item: Clip): String {
        var interrupted = false
        instrumentation.runOnMainSync {
            val service = PlaybackService.instance
            if (activity.isDestroyed || activity.isFinishing || service == null || service.loading ||
                service.player.currentMediaItem != null) {
                interrupted = true
                return@runOnMainSync
            }
            rendered = false
            activity.playback.preview(item)
        }
        check(!interrupted) { "Hay otra sesión activa o la ventana se cerró." }
        val deadline = SystemClock.elapsedRealtime() + 95_000
        var pendingError = 0L
        var initialPosition: Long? = null
        var opened = false
        var result: String? = null
        try {
            while (result == null && SystemClock.elapsedRealtime() < deadline) {
                SystemClock.sleep(150)
                instrumentation.runOnMainSync {
                    val service = PlaybackService.instance
                    val entry = service?.current
                    if (entry?.clip !== item || entry.recordHistory || activity.isDestroyed) {
                        interrupted = opened || activity.isDestroyed || service == null
                        return@runOnMainSync
                    }
                    opened = true
                    if (service.loading) return@runOnMainSync
                    val player = service.player
                    if (service.failure != null) {
                        result = if (service.media == null) "extraction failed" else "preparation failed"
                        return@runOnMainSync
                    }
                    val failure = player.playerError
                    if (failure != null) {
                        // Leave time for an automatic lower-resolution retry.
                        val now = SystemClock.elapsedRealtime()
                        if (pendingError == 0L) pendingError = now
                        if (now - pendingError >= 2000) {
                            val diagnostic = if (args.getString("diagnostic") == "true") {
                                val errors = generateSequence<Throwable>(failure) { it.cause }.take(5)
                                    .joinToString("/") { it.javaClass.simpleName }
                                val origin = generateSequence<Throwable>(failure) { it.cause }.take(5)
                                    .last().stackTrace.firstOrNull { it.className.startsWith("androidx.media3.") }
                                val protocols = service.media?.streams.orEmpty().joinToString("+") {
                                    it.protocol.filter { c -> c.isLetterOrDigit() || c == '_' }.take(22)
                                }
                                ",cause=$errors,source=$protocols,at=${origin?.className}.${origin?.methodName}"
                            } else ""
                            result = failure.errorCodeName + diagnostic
                        }
                        return@runOnMainSync
                    }
                    pendingError = 0L
                    if (!player.isPlaying || player.currentMediaItem?.mediaId != entry.key) return@runOnMainSync
                    val position = player.currentPosition
                    val start = initialPosition
                    if (start == null || position < start) {
                        initialPosition = position
                        return@runOnMainSync
                    }
                    if (position - start < 200) return@runOnMainSync
                    if (args.getString("live") == "true") {
                        assertTrue("No se identificó la fuente en directo", service.media?.clip?.live == true)
                        assertTrue("Media3 no reconoce el directo", player.isCurrentMediaItemLive)
                    }
                    val audio = player.currentTracks.groups.any { it.type == C.TRACK_TYPE_AUDIO && it.isSelected }
                    val videoTrack = player.currentTracks.groups.any { it.type == C.TRACK_TYPE_VIDEO && it.isSelected }
                    val video = player.videoSize
                    result = when {
                        service.audioOnly && audio -> "audio"
                        audio && !videoTrack -> "audio only, video unavailable"
                        videoTrack && rendered && video.width > 0 && video.height > 0 ->
                            "video=${video.width}x${video.height},audio=$audio"
                        else -> null
                    }
                }
                check(!interrupted) { "La reproducción cambió durante la comprobación." }
            }
        } finally {
            instrumentation.runOnMainSync {
                val service = PlaybackService.instance
                if (service?.current?.clip === item) {
                    if (activity.isDestroyed) service.stopPlayback() else activity.playback.stop()
                }
            }
        }
        return result ?: "timeout"
    }

    @Test fun decodePublicSamples() {
        assumeTrue("Requiere -e playmedia true", args.getString("playmedia") == "true")
        val testLive = args.getString("live") == "true"
        val samples = if (testLive) JSONArray().put(org.json.JSONObject()
            .put("name", "Unified Streaming HLS")
            .put("url", "https://demo.unified-streaming.com/k8s/vod2live/unified-learning.isml/.m3u8"))
            else JSONArray(instrumentation.context.assets.open(publicMediaAsset())
                .bufferedReader().use { it.readText() })
        val selected = subset(samples)
        val onScreen = args.getString("browserPlayer") == "true"
        if (onScreen) require(selected != null && selected.all { it in setOf("Snapchat", "Vimeo", "Funny or Die") })
        val resolved = resolvedSites()
        assumeTrue("Ningún sitio de la selección tiene fuentes disponibles.",
            selected == null || resolved == null || selected.any { it in resolved })
        var occupied = false
        instrumentation.runOnMainSync {
            val active = PlaybackService.instance
            occupied = active?.loading == true || active?.player?.currentMediaItem != null
        }
        assumeTrue("Hay contenido abierto en el reproductor.", !occupied)
        val report = File(context.cacheDir, when {
            onScreen -> "playback-browser.tsv"
            testLive -> "playback-live.tsv"
            args.getString("additional") == "true" -> "playback-additional.tsv"
            else -> "playback-check.tsv"
        })
        report.writeText("site\tresult\tms\n")
        var successful = 0
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var activity: MainActivity
            lateinit var binding: ListenableFuture<MediaController>
            scenario.onActivity {
                activity = it
                it.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
                binding = MediaController.Builder(context, token).buildAsync()
            }
            // Observe writes without reading the user's history or preferences.
            val community = context.getSharedPreferences("community", Context.MODE_PRIVATE)
            val changed = AtomicBoolean(false)
            val guard = SharedPreferences.OnSharedPreferenceChangeListener { store, key ->
                if (store === context.prefs || key == null || key == "watched") changed.set(true)
            }
            community.registerOnSharedPreferenceChangeListener(guard)
            context.prefs.registerOnSharedPreferenceChangeListener(guard)
            var original: Float? = null
            try {
                binding.get(15, TimeUnit.SECONDS)
                instrumentation.runOnMainSync {
                    val service = PlaybackService.instance ?: return@runOnMainSync
                    val player = service.player
                    if (service.loading || player.currentMediaItem != null) return@runOnMainSync
                    original = player.volume
                    player.volume = 0f
                    player.addListener(listener)
                }
                assumeTrue("No hay un reproductor disponible para la prueba.", original != null)
                val browserProbe = if (onScreen) BrowserPlayerProbe() else null
                for (i in 0 until samples.length()) {
                    val sample = samples.getJSONObject(i)
                    val name = sample.getString("name")
                    if (selected != null && name !in selected) continue
                    val link = sample.getString("url")
                    val started = SystemClock.elapsedRealtime()
                    val result = when {
                        link.isEmpty() -> "no sample"
                        resolved != null && name !in resolved -> "not resolved"
                        else -> {
                            require(linkIn(link) == link)
                            val item = Clip(link, name)
                            if (browserProbe == null) probe(activity, item) else {
                                val detected = browserProbe.find(activity, item)
                                val outcome = detected.item?.let { probe(activity, it) } ?: "not resolved"
                                "$outcome,stage=${detected.kind}"
                            }
                        }
                    }
                    report.appendText("$name\t$result\t${SystemClock.elapsedRealtime() - started}\n")
                    if (result == "audio" || result.startsWith("video=")) successful++
                }
            } finally {
                instrumentation.runOnMainSync {
                    val player = PlaybackService.instance?.player
                    player?.removeListener(listener)
                    if (player?.volume == 0f) original?.let { player.volume = it }
                    MediaController.releaseFuture(binding)
                    context.prefs.unregisterOnSharedPreferenceChangeListener(guard)
                    community.unregisterOnSharedPreferenceChangeListener(guard)
                }
            }
            assertTrue("Se modificaron las preferencias o el historial.", !changed.get())
        }
        assertTrue("No se pudo reproducir ninguna muestra pública.", successful > 0)
    }
}
