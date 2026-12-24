package org.snapseal.nativeapp

import android.app.SearchManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

internal fun View.match(test: (View) -> Boolean): View? {
    if (visibility != View.VISIBLE) return null
    if (test(this)) return this
    if (this is ViewGroup) for (i in childCount - 1 downTo 0) {
        getChildAt(i)?.match(test)?.let { return it }
    }
    return null
}

internal fun MainActivity.controlNamed(name: String): View? = window.decorView.match {
    it.contentDescription?.toString() == name || (it is TextView && it.text.toString() == name)
}

internal fun MainActivity.press(name: String) {
    var view = checkNotNull(controlNamed(name)) { "No se encontró $name" }
    while (!view.isClickable && view.parent is View) view = view.parent as View
    check(view.performClick()) { "El control $name no responde" }
}

internal fun MainActivity.captureTestView(name: String) {
    val root = findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
    check(root.isLaidOut && root.width > 0 && root.height > 0)
    val width = 540
    val height = (root.height - root.paddingTop - root.paddingBottom) * width / root.width
    val output = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(output)
    canvas.scale(width.toFloat() / root.width, width.toFloat() / root.width)
    canvas.translate(0f, -root.paddingTop.toFloat())
    root.draw(canvas)
    File(cacheDir, "$name.png").outputStream().use { output.compress(Bitmap.CompressFormat.PNG, 100, it) }
    output.recycle()
}

@RunWith(AndroidJUnit4::class)
class UiJourneyTest {
    private val inst get() = InstrumentationRegistry.getInstrumentation()
    private val args get() = InstrumentationRegistry.getArguments()

    private fun ActivityScenario<MainActivity>.shot(name: String) {
        if (args.getString("screenshots") != "true") return
        SystemClock.sleep(380)
        inst.waitForIdleSync()
        onActivity { it.captureTestView(name) }
    }

    private fun ActivityScenario<MainActivity>.waitFor(label: String, condition: (MainActivity) -> Boolean) {
        val end = SystemClock.elapsedRealtime() + 65_000
        var result = false
        while (!result && SystemClock.elapsedRealtime() < end) {
            SystemClock.sleep(100)
            onActivity { result = condition(it) }
        }
        assertTrue("No apareció $label", result)
    }

    @Test fun languageSettingsAndVerbatimTitles() {
        assumeTrue(args.getString("locale") == "true")
        val settings = inst.targetContext.prefs
        val original = settings.getString("uiLanguage", null)
        val previous = settings.getInt("limitKiB", 0)
        val present = settings.contains("limitKiB")
        try {
            settings.edit().putString("uiLanguage", "es").commit()
            ActivityScenario.launch(MainActivity::class.java).use { s ->
                s.onActivity {
                    it.select(2)
                    it.press("Idioma")
                    it.press("Idioma de la aplicación")
                    it.press("English")
                }
                s.waitFor("Tools") { it.uiLanguage == "en" && it.controlNamed("Tools") != null }
                s.shot("tools_en")
                s.onActivity {
                    assertEquals("en", it.resources.configuration.locales[0].language)
                    assertNotNull(it.controlNamed("Settings"))
                    assertEquals("Buscar", it.label("Buscar").text)
                    it.select(0)
                }
                s.waitFor("Search or paste link") { it.controlNamed("Search or paste link") != null }
                s.onActivity {
                    it.choose("https://example.org/movie.mp4", ready = Media(
                        Clip("https://example.org/movie.mp4", "Descargar"),
                        listOf(Format("720p · MP4", "video", false)), emptyList()))
                    assertNotNull(it.controlNamed("Descargar"))
                    assertNotNull(it.controlNamed("Download"))
                    it.back()
                    it.select(2)
                    it.languagePage()
                    it.press("App language")
                    it.press("Português (Brasil)")
                }
                s.waitFor("Ferramentas") { it.uiLanguage == "pt-BR" && it.controlNamed("Ferramentas") != null }
                s.onActivity {
                    assertEquals("pt", it.resources.configuration.locales[0].language)
                    assertNotNull(it.controlNamed("Reproduzir"))
                    it.select(0)
                }
                s.waitFor("Pesquisar ou colar link") { it.controlNamed("Pesquisar ou colar link") != null }
                s.shot("home_pt")
                s.onActivity {
                    it.languagePage()
                    it.press("Idioma do app")
                    it.press("Español")
                }
                s.waitFor("Herramientas") { it.uiLanguage == "es" && it.controlNamed("Herramientas") != null }
                s.onActivity {
                    it.select(2)
                    it.press("Ajustes")
                    it.press("Descargas")
                    it.press("Límite de velocidad")
                    val slider = it.controlNamed("Límite de velocidad de descarga") as android.widget.SeekBar
                    slider.progress = 0
                    assertNotNull(it.controlNamed("128 Kbps"))
                }
                s.shot("speed_limit")
                s.onActivity {
                    it.press("Cancelar")
                    assertEquals(previous, settings.getInt("limitKiB", 0))
                    it.press("Límite de velocidad")
                    val slider = it.controlNamed("Límite de velocidad de descarga") as android.widget.SeekBar
                    slider.progress = 4
                    it.press("Aceptar")
                    assertEquals(640, settings.getInt("limitKiB", 0))
                }
            }
        } finally {
            val edit = settings.edit()
            if (original == null) edit.remove("uiLanguage") else edit.putString("uiLanguage", original)
            if (present) edit.putInt("limitKiB", previous) else edit.remove("limitKiB")
            edit.commit()
        }
    }

    @Test fun fullFormatsKeepSelectionOnBack() {
        val clip = Clip("https://example.org/sample.mp4", "Cortometraje")
        val videos = listOf(144, 240, 360, 480, 720, 1080, 1440).map {
            Format("${it}p · MP4", "video-$it", false, it * 24000L)
        }
        val audio = listOf(128, 192, 256).map {
            Format("MP3 · $it kbps", "audio-$it", true, it * 3000L, mp3 = true, bitrate = it)
        }
        val previous = inst.targetContext.app.queue.items.value.map { it.id }
        ActivityScenario.launch(MainActivity::class.java).use { screen ->
            screen.onActivity { it.choose(clip.url, ready = Media(clip, videos + audio, emptyList())) }
            screen.onActivity {
                it.press("Más formatos")
                assertNotNull(it.controlNamed("Todos los formatos"))
                it.press("1440p · MP4")
            }
            screen.shot("all_formats")
            screen.onActivity {
                it.back()
                assertNull(it.controlNamed("Todos los formatos"))
                val selected = checkNotNull(it.controlNamed("1440p · MP4"))
                val option = generateSequence(selected) { it.parent as? View }.first { it.isClickable }
                assertTrue(option.isSelected)
                val info = androidx.core.view.accessibility.AccessibilityNodeInfoCompat.wrap(option.createAccessibilityNodeInfo())
                assertTrue(info.isCheckable && info.isChecked)
                it.back()
            }
        }
        assertEquals(previous, inst.targetContext.app.queue.items.value.map { it.id })
    }

    @Test fun primaryTabsAndTools() {
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            s.onActivity { it.press("Herramientas") }
            s.shot("tools")
            s.onActivity {
                assertNotNull(it.controlNamed("Cuenta de YouTube"))
                assertNull(it.controlNamed("Limpiador"))
                it.press("Ajustes")
            }
            s.shot("settings")
            s.onActivity { it.press("Descargas") }
            s.shot("download_settings")
            s.onActivity {
                assertNotNull(it.controlNamed("Máx. de tareas de descarga"))
                it.back()
                it.press("Reproducción")
                assertNotNull(it.controlNamed("Modo imagen en imagen"))
                it.back()
                it.press("Apariencia")
                assertNotNull(it.controlNamed("Mostrar Suscripciones"))
                it.back()
                it.press("Privacidad e historial")
                assertNotNull(it.controlNamed("Borrar historial"))
                it.back()
                it.back()
                it.press("Idioma")
                assertNotNull(it.controlNamed("Subtítulos"))
                it.back()
                it.press("Comentarios")
                assertNotNull(it.controlNamed("Copiar"))
                it.back()
                it.press("Cuenta de YouTube")
                assertNotNull(it.controlNamed("Suscripciones"))
                assertNotNull(it.controlNamed("Listas de YouTube"))
                assertNotNull(it.controlNamed("Historial de YouTube"))
                assertNotNull(it.controlNamed("Modo restringido"))
                assertNotNull(it.controlNamed("Ver más tarde en YouTube"))
                assertNotNull(it.controlNamed("Cambiar cuenta"))
                it.press("Cerrar sesión")
                assertNotNull(it.controlNamed("Abre el menú del perfil de YouTube y selecciona Cerrar sesión."))
                it.back()
                it.back()
                it.press("Reproducir")
                assertNotNull(it.controlNamed("Descargado"))
            }
            if (inst.targetContext.app.queue.items.value.isEmpty()) {
                var empty = false
                s.onActivity { empty = it.files.storage.all().isEmpty() }
                if (empty) s.shot("library")
            }
            s.onActivity { it.select(0); it.press("Más") }
            SystemClock.sleep(620)
            s.shot("more")
            s.onActivity { it.browseSites() }
            s.shot("directory")
            s.onActivity {
                assertNotNull(it.controlNamed("Instagram"))
                it.back()
                it.select(2)
            }
            val settings = inst.targetContext.prefs
            if (!settings.contains("statusTree") && !settings.contains("businessTree")) {
                s.onActivity { it.press("Descargador de estados") }
                s.shot("statuses")
                s.onActivity { assertNotNull(it.controlNamed("Seleccionar carpeta")); it.back() }
            }
        }
    }

    @Test fun multipleSharedLinksAndFormatsDoNotAutoDownload() {
        val links = "https://example.org/video-1.mp4\nhttps://example.org/video-2.mp4"
        val context = inst.targetContext
        val before = context.app.queue.items.value.map { it.id }
        val request = Intent(context, MainActivity::class.java)
            .setAction(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, links)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ActivityScenario.launch<MainActivity>(request).use { s ->
            s.shot("multiple")
            s.onActivity {
                it.press("Desmarcar todo")
                assertNotNull(it.controlNamed("Seleccionar todo"))
                it.press("Seleccionar todo")
                it.press("Descargar (2)")
                assertNotNull(it.controlNamed("Hasta 720p"))
            }
            s.shot("batch_formats")
            s.onActivity {
                it.press("Hasta 1080p")
                it.back()
                it.back()
                val page = "https://example.org/post"
                val media = (1..3).map { n ->
                    Media(Clip(page, "Vídeo $n", itemIndex = n),
                        listOf(Format("720p · MP4 · Sin audio", "$n", false, playlistIndex = n)), emptyList())
                }
                it.choose(page, ready = media[0].copy(parts = media))
                it.press("Vídeo 3")
                assertNotNull(it.controlNamed("Vídeo 3"))
                it.press("Descargar varios")
                assertNotNull(it.controlNamed("Descargar (3)"))
                it.back()
                it.back()
                assertEquals(before, it.app.queue.items.value.map { file -> file.id })
            }
        }
    }

    @Test fun searchFiltersOnPublicVideo() {
        assumeTrue(args.getString("network") == "true")
        val ctx = inst.targetContext
        val history = ctx.prefs.getString("searches", null)
        val intent = Intent(ctx, MainActivity::class.java).setAction(Intent.ACTION_SEARCH)
            .putExtra(SearchManager.QUERY, "Blender Open Movie").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            ActivityScenario.launch<MainActivity>(intent).use { s ->
                s.onActivity { activity ->
                    val text = activity.window.decorView.match { it is EditText } as EditText
                    text.onEditorAction(EditorInfo.IME_ACTION_SEARCH)
                }
                s.waitFor("resultados") { it.controlNamed("Descargar varios") != null }
                SystemClock.sleep(1200)
                s.shot("search")
                s.onActivity {
                    for (tab in listOf("Listas", "Google", "Instagram", "TikTok", "Facebook", "Canales", "SoundCloud"))
                        assertNotNull(it.controlNamed(tab))
                    it.press("Duración")
                }
                s.shot("search_filter")
                s.onActivity { it.press("Menos de 4 min") }
                s.waitFor("vídeos filtrados") { it.controlNamed("Descargar varios") != null }
                s.onActivity { it.press("Todos"); it.press("Shorts") }
                s.waitFor("Shorts") { it.controlNamed("Descargar varios") != null }
                SystemClock.sleep(1100)
                s.shot("shorts")
                s.onActivity {
                    it.press("Descargar varios")
                    assertNotNull(it.controlNamed("Desmarcar todo"))
                    it.back()
                    it.back()
                }
            }
        } finally {
            ctx.prefs.edit().putString("searches", history).commit()
        }
    }
}
