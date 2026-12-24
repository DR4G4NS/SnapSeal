package org.snapseal.nativeapp

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Opt-in metadata only. Never opens a player, a preview, a user account or a WebView. */
@RunWith(AndroidJUnit4::class)
class NativeOpenMusicProbeTest {
    @Test fun threePublicCardsWithoutAudio() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("openMusicProbe") == "true")
        val inst = InstrumentationRegistry.getInstrumentation()
        val samples = inst.context.assets.open("open_music.json").bufferedReader().use {
            JSONArray(it.readText()).items()
        }
        assertEquals(listOf("Shazam", "Deezer", "Spotify"), samples.map { it.getString("name") })
        val report = File(inst.targetContext.filesDir, "open-music-probe.tsv")
        report.writeText("service\tstatus\tartist\tduration\twidget\tpreview\tms\n")
        for (entry in samples) {
            val origin = checkNotNull(NativeOpenMusic.link(entry.getString("url")))
            require(origin.single && origin.service.displayName == entry.getString("name"))
            val started = System.nanoTime()
            val flags = IntArray(4)
            val status = runBlocking {
                withTimeoutOrNull(30_000) { inspect(origin, flags) } ?: "TIMEOUT"
            }
            val elapsed = (System.nanoTime() - started) / 1_000_000
            val row = listOf(origin.service.name, status) + flags.map(Int::toString) + elapsed.toString()
            require(row.all { it.matches(Regex("[A-Z0-9_]+")) })
            report.appendText(row.joinToString("\t") + "\n")
        }
    }

    private suspend fun inspect(origin: OpenMusicLink, flags: IntArray): String {
        return try {
            val card = NativeOpenMusic.load(origin) ?: return "NO_MATCH"
            check(origin.identifies(card.origin) && card.title.isNotBlank())
            flags[0] = if (card.artist.isNotBlank()) 1 else 0
            flags[1] = if (card.seconds > 0) 1 else 0
            flags[2] = if (card.player != null) 1 else 0
            flags[3] = if (card.preview != null) 1 else 0
            "CARD"
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: ProtectedMedia) {
            "RESTRICTED"
        } catch (failure: NativeHttpError) {
            "HTTP_" + failure.status
        } catch (_: NativeLimit) {
            "SIZE_LIMIT"
        } catch (_: IOException) {
            "IO_ERROR"
        } catch (_: Exception) {
            "PARSE_ERROR"
        }
    }
}
