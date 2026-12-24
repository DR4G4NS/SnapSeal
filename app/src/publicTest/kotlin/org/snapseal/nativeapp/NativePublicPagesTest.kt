package org.snapseal.nativeapp

import java.io.File
import java.io.IOException
import java.net.URI
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

/** Optional desktop checks. Compile with -PpublicTests=true. No WebView,
 * installed app, browser session, compatibility process or saved media. */
class NativePublicPagesTest {
    private val root = listOf(File("app"), File(".")).first { File(it, "src/androidTest/assets").isDirectory }
    private val directory = File(root, "build/reports/public").apply { mkdirs() }
    private val core = NativeResolver(true, false)

    private fun fixtures(name: String) =
        JSONArray(File(root, "src/androidTest/assets/$name.json").readText().removePrefix("\uFEFF")).items()

    /** Exercise the real direct reader with two small CC0 files. The parent
     * document is synthetic. Only the first probe range is inspected. */
    @Test fun flower() = runBlocking {
        val base = "https://interactive-examples.mdn.mozilla.net/media/cc0-videos/"
        val sample = """<video aria-label="Flower">
            <source type="video/mp4" src="${base}flower.mp4">
            <source type="video/webm" src="${base}flower.webm"></video>"""
        val page = "https://example.org/flower"
        val media = checkNotNull(core.declaredPage(page, PageMedia.parse(sample, page)))
        val choices = media.formats.filterNot { it.audio }
        val tracks = choices.map { checkNotNull(media.nativePlan(it, true)).primary }
        File(directory, "flower.tsv").writeText("ext\tbytes\tetag\n" + tracks.joinToString("") {
            "${it.ext}\t${it.size}\t${it.rangeTag != null}\n"
        })
        assertEquals(setOf("mp4", "webm"), tracks.map { it.ext }.toSet())
        assertEquals(1_128_375L, tracks.single { it.ext == "mp4" }.size)
        assertTrue(tracks.all { it.direct && it.size > 4096 })
    }

    /** Public catalog snapshots record outcomes, not a pass criterion for
     * third-party availability. Never treat a format as proof of a file. */
    @Test fun catalog() {
        val samples = fixtures("public_media") + fixtures("open_music")
        assertEquals(sites.map { it.name }, samples.map { it.getString("name") })
        val output = File(directory, "catalog.tsv")
        output.writeText("site\tresult\tvideos\taudio\tparts\tms\n")
        for (entry in samples) {
            val name = entry.getString("name")
            val link = entry.getString("url")
            require(publicAsset(link) == link && NativeMature.name(URI(link).host) == null)
            report(output, name, link)
        }
        assertEquals(43, output.readLines().size)
    }

    @Test fun alternateEditions() {
        val selected = fixtures("additional_media").filter { it.getString("name") in setOf("Youku", "iQIYI", "Tudou") }
        val file = File(directory, "alternate.tsv")
        file.writeText("site\tresult\tvideos\taudio\tparts\tms\n")
        assertEquals(3, selected.size)
        for (row in selected) {
            val name = row.getString("name")
            val page = row.getString("url")
            val source = checkNotNull(playerPublication(page))
            require(source.site in internationalVideoSites || source.site == "tudou.com")
            report(file, name, page)
        }
    }

    /** A native resolver table does not prove that the CDN serves an MP4.
     * Read at most its first probe, with no credentials or saved response. */
    @Test fun playback() {
        val list = fixtures("public_media").filter { it.text("name") in setOf(
            "YouTube", "YouTube Music", "YouTube Shorts"
        ) }
        assertEquals(3, list.size)
        playbackRows("playback", list)
    }

    @Test fun internationalPlayback() {
        val list = fixtures("public_media").filter { it.text("name") in setOf(
            "Tudou", "Funny or Die", "Bola", "ICC Cricket", "MThai"
        ) } + fixtures("additional_media").filter { it.text("name") in setOf("Youku", "iQIYI") }
        assertEquals(7, list.size)
        playbackRows("international-playback", list)
    }

    private fun playbackRows(name: String, list: List<org.json.JSONObject>) {
        val file = File(directory, "$name.tsv")
        file.writeText("site\tresult\tvideos\taudio\tparts\tms\n")
        for (row in list) report(file, row.text("name"), row.text("url"), playback = true)
    }

    private fun report(file: File, name: String, link: String, playback: Boolean = false) {
        val started = System.nanoTime()
        val counts = IntArray(3)
        val status = runBlocking { withTimeoutOrNull(35_000) { inspect(link, counts, playback) } ?: "TIMEOUT" }
        val ms = (System.nanoTime() - started) / 1_000_000
        require(status.matches(Regex("[a-zA-Z0-9_]+")))
        file.appendText((listOf(name, status) + counts.map(Int::toString) + ms.toString()).joinToString("\t") + "\n")
    }

    private suspend fun inspect(link: String, out: IntArray, playback: Boolean): String {
        return try {
            val song = NativeOpenMusic.link(link)
            if (song != null) {
                val card = NativeOpenMusic.load(song) ?: return "NO_CARD"
                check(card.title.isNotBlank() && song.identifies(card.origin))
                return "CARD"
            }
            val item = core.extract(link) ?: return "NO_MATCH"
            if (item.clip.live) return "LIVE"
            val all = item.parts.ifEmpty { listOf(item) }
            val options = all.flatMap { row ->
                row.formats.filter { !it.mp3 && it.conversion.isEmpty() && row.nativePlan(it, true) != null }
            }
            out[0] = options.count { !it.audio }
            out[1] = options.count { it.audio }
            out[2] = all.size
            if (playback && item.parts.isEmpty() && options.isNotEmpty()) {
                if (item.clip.pageSource == "native-youtube") {
                    if (item.readyProgressive(true, true, false) != null) return "PROGRESSIVE"
                } else if (browserHost(link).endsWith("funnyordie.com")) {
                    val stream = options.asSequence().mapNotNull { item.nativePlan(it, true)?.primary }
                        .firstOrNull { it.direct && it.video }
                    if (stream != null) {
                        val check = NativeFile().probe(stream.source, stream.ext)
                        if (check.kind == stream.playableKind) return "RANGE"
                    }
                }
            }
            when {
                options.isNotEmpty() -> "TABLE"
                item.photos.isNotEmpty() -> "PHOTOS"
                else -> "NO_PLAN"
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: NativeHttpError) {
            "HTTP_${e.status}"
        } catch (_: PublicPlayers) {
            "PLAYER"
        } catch (_: ProtectedMedia) {
            "RESTRICTED"
        } catch (_: NativeDriveConfirmation) {
            "CONFIRMATION"
        } catch (_: UnknownHostException) {
            "DNS"
        } catch (_: SSLException) {
            "TLS"
        } catch (_: IOException) {
            "IO"
        } catch (e: Exception) {
            e.javaClass.simpleName
        }
    }
}
