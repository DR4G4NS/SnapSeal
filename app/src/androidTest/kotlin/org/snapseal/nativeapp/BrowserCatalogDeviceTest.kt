package org.snapseal.nativeapp

import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** All directory samples, using a synthetic video, audio or music preview in
 * an offline WebView. These results say nothing about the remote server. */
@RunWith(AndroidJUnit4::class)
class BrowserCatalogDeviceTest : BrowserPageHarness() {
    @Test fun eachOfThe42DirectorySamplesOffersTheRightAction() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val context = inst.targetContext
        val initial = context.app.queue.items.value
        val samples = listOf("public_media.json", "open_music.json").flatMap { asset ->
            inst.context.assets.open(asset).bufferedReader().use { reader ->
                JSONArray(reader.readText().removePrefix("\uFEFF")).items()
            }
        }
        assertEquals(sites.map { it.name }, samples.map { it.text("name") })
        assertEquals(42, samples.size)
        val report = File(context.cacheDir, "browser-catalog.tsv")
        report.writeText("site\tdocument\taction\n")
        for (sample in samples) {
            val name = sample.text("name")
            val url = sample.text("url")
            val card = NativeOpenMusic.link(url)
            val status = xPermalink(url)
            val article = playerPublication(url)
            assertEquals(name, 1, listOf(card, status, article).count { it != null })
            val player = when {
                card != null -> "card"
                status != null -> "x"
                article?.audio == true -> "audio"
                else -> "video"
            }
            val markup = when (player) {
                "card", "audio" -> """<audio controls preload="none" src="blob:sample"></audio>"""
                "x" -> article(checkNotNull(status).id, video("blob:sample"))
                else -> video("blob:sample")
            }
            val action = if (card != null) "Ver ficha" else "Descargar"
            fixture(url, markup) {
                waitFor("No se detectó el control para $name") {
                    val correct = if (card != null) nodes().any {
                        it.isClickable && it.contentDescription?.toString() == uiText(action)
                    } else badge() != null
                    correct && nodes().filterIsInstance<TextView>().any { it.text.toString() == uiText(action) && it.width > 0 }
                }
                if (card == null) {
                    val result = scan()
                    assertFalse(name, result.blocked)
                    val item = checkNotNull(result.media.singleOrNull()) { "Selección ambigua en $name" }
                    if (status == null) {
                        val published = playerPublication(item.item.url)
                        assertNotNull(name, published)
                        assertEquals(name, article?.site, published?.site)
                        assertEquals(name, article?.key, published?.key)
                        assertEquals(name, article?.audio, item.audio)
                    } else assertTrue(name, status.samePost(item.xVideo?.post))
                }
            }
            report.appendText("$name\t$player\t$action\n")
        }
        assertEquals(initial, context.app.queue.items.value)
    }
}
