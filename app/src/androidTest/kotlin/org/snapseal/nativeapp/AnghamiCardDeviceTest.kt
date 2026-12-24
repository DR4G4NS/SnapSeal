package org.snapseal.nativeapp

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Optional public metadata only. No playback, preview or file transfer. */
@RunWith(AndroidJUnit4::class)
class AnghamiCardDeviceTest {
    @Test fun metadataAndOnlyTheSitesOwnOfferedActions() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("anghamiCard") == "true")
        val inst = InstrumentationRegistry.getInstrumentation()
        val ctx = inst.targetContext
        assumeTrue(ctx.unmeteredWifi())
        val report = File(ctx.cacheDir, "anghami-card.tsv")
        report.writeText("type\tstatus\ttitle\tduration\tplayer\tformats\tms\n")
        for (asset in listOf("public_media.json", "additional_media.json")) {
            val raw = inst.context.assets.open(asset).bufferedReader().use {
                JSONArray(it.readText()).items().single { row -> row.text("name") == "Anghami" }.text("url")
            }
            val origin = checkNotNull(NativeOpenMusic.link(raw))
            assertEquals(OpenMusicService.ANGHAMI, origin.service)
            val start = System.nanoTime()
            var end = false
            val status = try {
                runBlocking {
                    withTimeoutOrNull(28000) {
                        val card = NativeOpenMusic.load(origin) ?: return@withTimeoutOrNull "empty"
                        assertTrue(origin.identifies(card.origin))
                        listOf("card", card.title.isNotBlank(), card.seconds > 0, card.player != null,
                            card.downloads.size).joinToString("\t")
                    } ?: "timeout"
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: NativeHttpError) {
                end = e.status in setOf(401, 403, 406, 429, 451)
                "http${e.status}"
            } catch (_: ProtectedMedia) {
                end = true
                "restricted"
            } catch (_: java.io.IOException) { "io" }
            val result = if ('\t' in status) status else "$status\t-\t-\t-\t-"
            val elapsed = (System.nanoTime() - start) / 1_000_000
            report.appendText("${origin.kind}\t$result\t$elapsed\n")
            if (end) break
        }
    }
}
