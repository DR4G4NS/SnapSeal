package org.snapseal.nativeapp

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Optional on-device timing for a fixed public link. Requires an explicit test argument.
 * Only observes visible format controls. No downloads, sign-in, consent or ad interactions.
 * Emits dimensions and counts to the test runner, never window text or screenshots. */
@RunWith(AndroidJUnit4::class)
class PublicFormatComparisonTest {
    private val inst get() = InstrumentationRegistry.getInstrumentation()
    private val ui get() = inst.uiAutomation
    private val sample get() = if (InstrumentationRegistry.getArguments().getString("fresh") == "true")
        "https://www.youtube.com/watch?v=aqz-KE-bpKQ"
    else "https://www.youtube.com/watch?v=YE7VzlLtp-4"
    private val quality = Regex("""(?i)(?<![0-9])(144|240|360|480|720|1080|1440|2160|4320)p\b""")
    private val sound = Regex("""(?i)\b(mp3|m4a|opus|aac|webm)\b""")
    private val size = Regex("""(?i)\b[0-9]+(?:[.,][0-9]+)?\s*[kmgt]i?b\b""")
    private val pendingLabel by lazy { inst.targetContext.uiText("Buscando formatos…") }
    private val queueLabel by lazy { inst.targetContext.uiText("Añadir a la cola") }
    private val prompt by lazy { inst.targetContext.uiText("Verificaremos esta calidad antes de descargar.") }
    private val controls = Regex("""(?i)^(descargar|download|baixar|más formatos|more formats|mais formatos|audio|áudio|vídeo|video)\b""")
    private val resource = Regex("""(?i)(choose_format.*|format.*|.*download.*|.*quality.*|.*resolution.*|.*bitrate.*|.*media_title.*|.*format_select.*|.*format_header.*)""")
    private data class Visible(
        var video: Int = 0, var audio: Int = 0, var buttons: Int = 0, var scanned: Int = 0,
        var sizes: Int = 0, var pending: Boolean = false, var canQueue: Boolean = false,
        val marks: MutableSet<String> = linkedSetOf()
    )

    private fun observe(node: AccessibilityNodeInfo, target: String, state: Visible, level: Int = 0) {
        if (level > 32 || state.scanned++ > 450 || node.packageName?.toString() != target) return
        if (node.isVisibleToUser) {
            val label = node.text?.takeIf { it.length <= 90 }?.toString()?.trim().orEmpty()
            val id = node.viewIdResourceName?.substringAfter(":id/").orEmpty()
            if (size.containsMatchIn(label)) state.sizes++
            if (label == pendingLabel || label == queueLabel || label == prompt) state.pending = true
            if (label == queueLabel && node.isEnabled) state.canQueue = true
            val type = when {
                quality.containsMatchIn(label) -> { state.video++; "quality" }
                sound.containsMatchIn(label) -> { state.audio++; "sound" }
                controls.containsMatchIn(label) -> { state.buttons++; "control" }
                id.length in 2..60 && resource.matches(id) -> "option"
                else -> ""
            }
            if (type.isNotEmpty() && state.marks.size < 24) {
                val rect = Rect()
                node.getBoundsInScreen(rect)
                state.marks += "$type(${rect.left},${rect.top},${rect.width()},${rect.height()})"
            }
        }
        for (i in 0 until node.childCount) {
            if (state.scanned > 450) break
            val child = node.getChild(i) ?: continue
            observe(child, target, state, level + 1)
        }
    }

    @Test fun publicShareToVisibleOptions() {
        val option = InstrumentationRegistry.getArguments().getString("compareFormats")
        assumeTrue(option == "own" || option == "reference")
        measure(checkNotNull(option))
        if (option == "own" && InstrumentationRegistry.getArguments().getString("repeatOwn") == "true") {
            inst.waitForIdleSync()
            measure(option)
        }
    }

    private fun measure(option: String) {
        val target = if (option == "own") inst.targetContext.packageName else "com.snaptube.premium"
        val link = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            setPackage(target)
            putExtra(Intent.EXTRA_TEXT, sample)
        }
        val automation = ui
        val before = inst.targetContext.app.queue.items.value.map { it.id }
        ActivityScenario.launch(MainActivity::class.java).use { activity ->
            inst.waitForIdleSync()
            var start = 0L
            var shown = -1L
            var finished = -1L
            var ready = -1L
            var initialSizes = 0
            var estimates = -1L
            var queue = -1L
            var loading = Visible()
            activity.onActivity { a ->
                start = SystemClock.elapsedRealtime()
                a.startActivity(link)
            }
            while (SystemClock.elapsedRealtime() - start < 50000L) {
                SystemClock.sleep(80)
                val root = automation.rootInActiveWindow ?: continue
                if (root.packageName?.toString() != target) {
                    if (shown >= 0 || SystemClock.elapsedRealtime() - start > 4000) break
                    continue
                }
                if (shown < 0) shown = SystemClock.elapsedRealtime() - start
                val check = Visible()
                observe(root, target, check)
                loading = check
                if (check.video >= 1 && check.audio >= 1 || check.video >= 2 || check.audio >= 2 && check.buttons > 0) {
                    if (finished < 0) {
                        finished = SystemClock.elapsedRealtime() - start
                        initialSizes = check.sizes
                    }
                    if (check.canQueue && queue < 0) queue = SystemClock.elapsedRealtime() - start
                    if (check.sizes >= 2 && estimates < 0) estimates = SystemClock.elapsedRealtime() - start
                    if (option == "own" && !check.pending && check.sizes >= 2 || option == "reference" &&
                        (check.sizes >= 2 || InstrumentationRegistry.getArguments().getString("checkSizes") != "true")) {
                        ready = SystemClock.elapsedRealtime() - start
                        break
                    }
                }
            }
            inst.sendStatus(2, Bundle().apply {
                putString("comparison", "$option firstWindowMs=$shown formatsMs=$finished " +
                    "video=${loading.video} audio=${loading.audio} controls=${loading.buttons} nodes=${loading.scanned} " +
                    "initialSizes=$initialSizes sizes=${loading.sizes} estimateMs=$estimates queueMs=$queue settledMs=$ready")
                putString("layout", loading.marks.joinToString(" "))
            })
            if (finished >= 0 && automation.rootInActiveWindow?.packageName?.toString() == target) {
                if (option == "own") activity.onActivity { it.back() }
                else automation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
            }
            check(before == inst.targetContext.app.queue.items.value.map { it.id })
        }
    }
}
