package org.snapseal.nativeapp

import java.io.File
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

/** Opt-in desktop diagnostic. Never write page text, signed streams or personal data. */
class PublicMusicCheck {
    private val base = listOf(File("app"), File(".")).first { File(it, "src/androidTest/assets").isDirectory }
    private fun sample(asset: String, name: String) = JSONArray(
        File(base, "src/androidTest/assets/$asset.json").readText().removePrefix("\uFEFF")
    ).items().single { it.text("name") == name }.text("url")

    @Test fun publicSongAndPreview(): Unit = runBlocking {
        val file = File(base, "build/reports/public/music-cards.tsv")
        file.parentFile?.mkdirs()
        file.writeText("fixture\tresult\tpreview\tseconds\n")
        suspend fun report(name: String, inspect: suspend () -> String) {
            val result = try {
                inspect()
            } catch (failure: NativeHttpError) {
                "HTTP_${failure.status}\t0\t0"
            } catch (_: ProtectedMedia) {
                "RESTRICTED\t0\t0"
            } catch (_: IOException) {
                "IO\t0\t0"
            }
            file.appendText("$name\t$result\n")
        }
        val shazam = sample("open_music", "Shazam")
        for ((tag, address) in listOf("Shazam-original" to shazam,
            "Shazam-alternate" to "https://www.shazam.com/song/6783768916/freaked-out")) {
            report(tag) {
                val song = checkNotNull(NativeOpenMusic.link(address))
                val body = NativeWeb.text(address, 4_000_000, mapOf("Accept" to "text/html,application/xhtml+xml")) {
                    song.identifies(NativeOpenMusic.link(it))
                }
                val page = openMusicPage(song, body) ?: run {
                    val refs = org.jsoup.Jsoup.parse(body, address).select("link[rel=canonical][href]").map { it.absUrl("href") }
                    return@report when {
                        refs.any { !song.identifies(NativeOpenMusic.link(it)) } -> "MISMATCH\t0\t0"
                        refs.isEmpty() -> "NO_CANONICAL\t0\t0"
                        else -> "NO_CARD\t0\t0"
                    }
                }
                assertTrue(song.identifies(page.origin))
                assertTrue(page.title.isNotBlank())
                "CARD\t${if (page.preview != null) 1 else 0}\t${page.seconds}"
            }
        }
        report("Mixcloud") {
            val url = sample("public_media", "Mixcloud")
            val link = checkNotNull(musicPageLink(url))
            val body = NativeWeb.text(url, 4_000_000, NativeMusic.pageHeaders(link.site)) { link.matches(it) }
            val parsed = NativeMusic.document(url, body) ?: return@report "NO_DOCUMENT\t0\t0"
            val item = parsed.recording() ?: return@report "NO_RECORDING\t0\t0"
            assertTrue(item.link.matches(url))
            assertTrue(item.preview)
            val audio = inspectMusicMp3(item) ?: return@report "NO_HEADER\t1\t0"
            "MP3_HEADER\t1\t${audio.seconds}"
        }
        assertEquals(4, file.readLines().size)
    }
}
