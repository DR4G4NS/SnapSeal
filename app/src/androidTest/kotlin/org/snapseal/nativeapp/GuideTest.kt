package org.snapseal.nativeapp

import android.content.res.Configuration
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GuideTest {
    private val inst get() = InstrumentationRegistry.getInstrumentation()
    private val capture get() = InstrumentationRegistry.getArguments().getString("screenshots") == "true"

    private fun ActivityScenario<MainActivity>.frame(name: String) {
        SystemClock.sleep(500)
        inst.waitForIdleSync()
        if (capture) onActivity { it.captureTestView(name) }
    }

    @Test fun helpForEverySocialPlatformAndLightTheme() {
        val prefs = inst.targetContext.prefs
        val wasSet = prefs.contains("theme")
        val theme = prefs.getInt("theme", 0)
        try {
            prefs.edit().putInt("theme", Configuration.UI_MODE_NIGHT_NO).commit()
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.frame("home_light")
                scenario.onActivity { a ->
                    assertFalse(a.dark)
                    a.paste(socials[0])
                    a.press(a.uiText("Cómo descargar"))
                }
                scenario.frame("guide")
                for (site in socials) {
                    scenario.onActivity { it.press(it.uiFormat("Guía de {0}", site.name)) }
                    SystemClock.sleep(485)
                    scenario.onActivity { a ->
                        val button = a.controlNamed(a.uiFormat("Guía de {0}", site.name))
                        assertTrue(button?.isSelected == true)
                        assertNotNull(a.controlNamed(a.uiFormat("Abre {0} y toca Compartir.", site.name)))
                    }
                }
                scenario.onActivity { a ->
                    a.press(a.uiText("Cerrar guía"))
                    assertNotNull(a.controlNamed(a.uiText("Pegar y descargar")))
                    a.back()
                    a.socialGuideDetail(socials[1])
                    assertNotNull(a.controlNamed(a.uiFormat("Abrir {0}", socials[1].name)))
                }
                scenario.frame("guide_steps")
                scenario.onActivity { it.back() }
            }
        } finally {
            val edit = prefs.edit()
            if (wasSet) edit.putInt("theme", theme) else edit.remove("theme")
            edit.commit()
        }
    }
}
