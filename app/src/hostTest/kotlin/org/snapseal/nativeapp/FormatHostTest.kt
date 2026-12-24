package org.snapseal.nativeapp

import android.view.View
import android.widget.RadioButton
import android.widget.TextView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "es-w320dp-h640dp-port-night-xxhdpi")
class FormatHostTest {
    // Robolectric has no split APK or native library directory. Model a 4 KB device.
    @org.junit.Before fun prepareRuntimePaths() {
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        app.applicationInfo.nativeLibraryDir = app.cacheDir.absolutePath
        org.robolectric.shadows.ShadowOs.setSysconfValue(android.system.OsConstants._SC_PAGESIZE, 4096L)
    }

    private val sample = "https://example.org/watch/fixture"
    private fun MainActivity.tap(label: String) {
        var target: View = textView(label)
        while (!target.isClickable) target = target.parent as View
        assertTrue(target.performClick())
        render()
    }

    @Test fun detailsIncludeAccessibleSelectionAndReadableDimensionsAt320dp() = testScreen {
        val options = listOf(2160, 1080, 720, 480, 360).map {
            Format("${it}p · MP4", "v$it+a", false, bytes = 1200000)
        }
        val info = "1920×1080 · 60 fps · H.264 · AAC"
        val data = Media(Clip(sample, "Test"), options, emptyList(), details = mapOf(
            options[1].label to FormatDetails("FHD", info, true)))
        choose(sample, ready = data)
        render()
        assertFalse(window.decorView.nodes().any { it.contentDescription == "Audio y subtítulos" })
        tap("Más formatos")
        val detail = textView(info)
        assertTrue(detail.width > 0)
        assertEquals(0, detail.layout.getEllipsisCount(detail.lineCount - 1))
        assertTrue(textView("FHD").width >= dp(20))
        assertTrue(textView("≈ 1.1 MB").width > 0)
        val active = window.decorView.nodes().filterIsInstance<TextView>()
            .filter { it.text.toString() == "1080p · MP4" }.last()
        var target: View = active
        while (!target.isClickable) target = target.parent as View
        assertTrue(target.performClick())
        render()
        val choice = generateSequence<View>(textView(info)) { it.parent as? View }.first { it.isClickable }
        val node = choice.createAccessibilityNodeInfo()
        assertTrue(androidx.core.view.accessibility.AccessibilityNodeInfoCompat.wrap(node).isChecked)
        assertEquals(RadioButton::class.java.name, node.className)
        back()
        render()
        assertFalse(window.decorView.nodes().filterIsInstance<TextView>().any { it.text.toString() == info })
        assertTrue(generateSequence<View>(textView("1080p · MP4")) { it.parent as? View }
            .first { it.isClickable }.isSelected)
    }

    @Test fun visibleLanguageActionOpensAndAppliesTheSubtitleChoice() = testScreen {
        val option = Format("720p · MP4", "v+a", false)
        val data = Media(Clip(sample, "Sample"), listOf(option), emptyList(),
            subtitles = listOf(Subtitle("es", "Español", "https://example.org/es.vtt")))
        choose(sample, ready = data)
        render()
        val icon = window.decorView.nodes().first { it.contentDescription == "Audio y subtítulos" }
        assertTrue(icon.performClick())
        render()
        assertTrue(textView("Idioma del video").isShown)
        val toggle = window.decorView.nodes().filterIsInstance<android.widget.Switch>()
            .single { it.contentDescription == "Subtítulos" }
        toggle.isChecked = true
        render()
        tap("Aplicar")
        assertTrue(textView("Español").isShown)
    }
}
