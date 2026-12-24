package org.snapseal.nativeapp

import android.content.Context
import android.os.SystemClock
import android.view.View
import android.widget.EditText
import android.widget.Switch
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CommunityTest {
    private val inst get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = inst.targetContext
    private val store get() = context.getSharedPreferences("community", Context.MODE_PRIVATE)

    private fun MainActivity.typeInto(hint: String, text: String) {
        val field = window.decorView.match { it is EditText && it.hint.toString() == uiText(hint) } as EditText
        field.setText(text)
    }
    private fun ActivityScenario<MainActivity>.settle() {
        inst.waitForIdleSync()
        SystemClock.sleep(160)
        inst.waitForIdleSync()
    }

    @Test fun renameFilterReorderAndRemoveOnlyTestList() {
        val nonce = System.nanoTime()
        val before = "QA-$nonce"
        val after = "QA-2-$nonce"
        val key = "list:$before"
        val renamed = "list:$after"
        val first = Clip("https://example.org/test-one", "Beta-$nonce", "FirstTest")
        val second = Clip("https://example.org/test-two", "Alpha-$nonce", "SecondTest")
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { a ->
                    a.writeOnline(key, listOf(first, second))
                    a.showOnlineList(key)
                }
                scenario.settle()
                scenario.onActivity { a ->
                    a.press(a.uiFormat("Más opciones de {0}", first.title))
                    a.press(a.uiText("Bajar una posición"))
                    assertEquals(listOf(second.title, first.title), a.onlineItems(key).map { it.title })
                    a.press(a.uiText("Buscar en la lista"))
                    a.typeInto("Buscar en la lista", "FirstTest")
                }
                scenario.settle()
                scenario.onActivity { a ->
                    assertNotNull(a.controlNamed(first.title))
                    assertNull(a.controlNamed(second.title))
                    a.back()
                    a.press(a.uiText("Opciones de la lista"))
                    a.press(a.uiText("Cambiar nombre"))
                    a.typeInto("Nombre de la lista", after)
                    a.press(a.uiText("Guardar"))
                    assertFalse(store.contains(key))
                    assertEquals(2, a.onlineItems(renamed).size)
                    assertNotNull(a.controlNamed(after))
                }
                scenario.settle()
                scenario.onActivity { a ->
                    a.press(a.uiText("Opciones de la lista"))
                    a.press(a.uiFormat("Borrar {0}", after))
                    a.back()
                    assertTrue(store.contains(renamed))
                    a.press(a.uiText("Opciones de la lista"))
                    a.press(a.uiFormat("Borrar {0}", after))
                    a.press(a.uiText("Confirmar"))
                    assertFalse(store.contains(renamed))
                }
            }
        } finally {
            store.edit().remove(key).remove(renamed).commit()
        }
    }

    @Test fun unsubscribeRequiresExplicitConfirmation() {
        val previous = store.getString("subscriptions", null)
        val test = Clip("https://www.youtube.com/@SnapSealQA" + System.nanoTime(), "QA Channel")
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { a ->
                    a.subscription(test, true)
                    assertTrue(a.subscribed(test))
                    a.subscription(test, false)
                    a.press(a.uiText("Cancelar"))
                    assertTrue(a.subscribed(test))
                    a.subscription(test, false)
                    a.press(a.uiText("Darse de baja"))
                    assertFalse(a.subscribed(test))
                }
            }
        } finally {
            store.edit().putString("subscriptions", previous).commit()
        }
    }

    @Test fun contentLocalesAndPerItemLanguageChoices() {
        val saved = context.prefs.getString("videoLanguage", null)
        val src = Source("https://example.org/audio", emptyMap(), "https")
        val en = AudioTrack("en", "English", src, "test_en", "M4A")
        val fr = AudioTrack("fr", "French", src, "test_fr", "M4A")
        val texts = listOf("de", "ja", "es-419", "pt-BR", "fi", "sr-Latn", "pl").map {
            Subtitle(it, it, "https://example.org/$it.vtt", it != "ja")
        }
        val media = Media(Clip("https://example.org/item", "QA"), emptyList(), emptyList(),
            subtitles = texts, tracks = listOf(en, fr))
        var chosen: Pair<AudioTrack?, Subtitle?>? = null
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { a ->
                    a.languagePage()
                    a.press(a.uiText("Idioma de los vídeos"))
                    a.typeInto("Buscar", "es-419")
                }
                scenario.settle()
                scenario.onActivity { a ->
                    var result: View? = a.window.decorView.match {
                        it is TextView && it.text.startsWith(Metadata.languageName("es-419", a.uiLanguage))
                    }
                    assertNotNull(result)
                    while (result != null && !result.isClickable) result = result.parent as? View
                    assertTrue(result?.performClick() == true)
                    assertEquals("es-419", a.prefs.getString("videoLanguage", ""))
                    a.back()
                    a.videoLanguages(media, en, null) { audio, caption -> chosen = audio to caption }
                    val toggle = a.window.decorView.match { it is Switch && it.contentDescription == a.uiText("Subtítulos") }
                    (toggle as Switch).performClick()
                    assertTrue(toggle.isChecked)
                    a.press(a.uiText("Todos los idiomas"))
                    a.press(a.trackTitle("ja", "ja") + " · ja")
                    a.press(a.trackTitle("fr", "fr"))
                }
                scenario.settle()
                scenario.onActivity { a ->
                    if (InstrumentationRegistry.getArguments().getString("screenshots") == "true")
                        a.captureTestView("languages")
                    a.press(a.uiText("Aplicar"))
                    assertEquals(fr to texts[1], chosen)
                    a.videoLanguages(media, fr, texts[1]) { audio, caption -> chosen = audio to caption }
                    val toggle = a.window.decorView.match {
                        it is Switch && it.contentDescription == a.uiText("Subtítulos")
                    } as Switch
                    toggle.performClick()
                    assertFalse(toggle.isChecked)
                    a.press(a.uiText("Aplicar"))
                    assertEquals(fr to null, chosen)
                }
            }
        } finally {
            context.prefs.edit().putString("videoLanguage", saved).commit()
        }
    }
}
