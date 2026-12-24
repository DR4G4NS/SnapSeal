package org.snapseal.nativeapp

import android.view.WindowManager
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URI
import java.util.zip.GZIPInputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Optional public-fixture check. The report has a closed vocabulary, counts
 * and validated DNS names. No response bodies, headers, paths or query strings.
 */
@RunWith(AndroidJUnit4::class)
class NativeMusicProbeTest {
    private val names = setOf("SoundCloud", "Palco MP3", "Bandcamp", "Mixcloud")
    private val urlPattern = Regex("""https://[^\s"'<>\\]{1,8192}""", RegexOption.IGNORE_CASE)

    private class Report(val file: File, val site: String) {
        fun add(source: String, status: String, count: Int = 0, raw: List<String> = emptyList()) {
            val urls = raw.asSequence().mapNotNull { publicAsset(it) }
                .take(1000).map { URI(it) }.toList()
            val mp3 = urls.count { it.path.endsWith(".mp3", true) || "/mp3-128/" in it.path }
            val hls = urls.count { it.path.endsWith(".m3u8", true) }
            val domains = urls.map { it.host.lowercase() }.distinct()
                .filter { it.split('.').all { label -> label.length <= 40 } }.take(16)
            file.appendText(listOf(site, source, status, count, mp3, hls,
                domains.joinToString(",").ifEmpty { "-" }).joinToString("\t") + "\n")
        }
    }

    @Test fun publicAudioStructure() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("musicProbe") == "true")
        val inst = InstrumentationRegistry.getInstrumentation()
        val samples = JSONArray(inst.context.assets.open("public_media.json").bufferedReader()
            .use { it.readText() }).items().associate { it.text("name") to it.text("url") }
        assertEquals(names, samples.keys.intersect(names))
        val output = File(inst.targetContext.cacheDir, "music-probe.tsv")
        output.writeText("site\tstructure\tstatus\tcount\tmp3\thls\tdomains\n")
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { it.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
            runBlocking(Dispatchers.IO) {
                for (site in names) {
                    val report = Report(output, site)
                    try {
                        withTimeoutOrNull(40000) {
                            inspect(samples.getValue(site), report)
                            if (site == "SoundCloud") {
                                val tracks = NativeMusic.search("ambient", 0, 8)
                                report.add("search", if (tracks == null) "no-results" else "ok", tracks?.size ?: 0)
                            }
                            Unit
                        } ?: report.add("result", "timeout")
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: NativeHttpError) {
                        report.add("result", error.status.toString())
                    } catch (_: NativeLimit) {
                        report.add("result", "size-limit")
                    } catch (_: java.io.IOException) {
                        report.add("result", "io-error")
                    } catch (_: Exception) {
                        report.add("result", "parse-error")
                    }
                }
            }
        }
        assertEquals(names, output.readLines().drop(1).map { it.substringBefore('\t') }.toSet())
    }

    private suspend fun fetch(link: MusicLink, report: Report): String {
        val connection = NativeWeb.open(link.url, NativeMusic.pageHeaders(link.site)) { link.matches(it) }
        try {
            report.add("page", connection.responseCode.toString(), 1, listOf(connection.url.toString()))
            if (connection.contentLengthLong > 4_000_000) throw NativeLimit()
            val stream = when (connection.contentEncoding?.lowercase()) {
                null, "", "identity" -> connection.inputStream
                "gzip" -> GZIPInputStream(connection.inputStream)
                else -> throw java.io.IOException()
            }
            val output = ByteArrayOutputStream()
            stream.use {
                val chunk = ByteArray(16_384)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val n = it.read(chunk)
                    if (n < 0) break
                    if (n == 0 || output.size() + n > 4_000_000) throw NativeLimit()
                    output.write(chunk, 0, n)
                }
            }
            return output.toByteArray().toString(Charsets.UTF_8).removePrefix("\uFEFF")
        } finally {
            connection.disconnect()
        }
    }

    private fun assets(text: String): List<String> {
        val normalized = text.replace("\\/", "/").replace("\\u002f", "/", ignoreCase = true)
        return urlPattern.findAll(normalized).take(2500).map { it.value }
            .filter { candidate ->
                val path = candidate.substringBefore('?').lowercase()
                path.endsWith(".mp3") || path.endsWith(".m3u8") || path.endsWith(".m4a") ||
                    listOf("/mp3-128/", "/audio/", "/stream/", "/playlist/", "/music/", "/preview/")
                        .any { it in path }
            }.take(250).toList()
    }

    private suspend fun inspect(url: String, report: Report) {
        val link = requireNotNull(musicPageLink(url))
        val html = fetch(link, report)
        val dom = Jsoup.parse(html, link.url)
        val document = MusicDocument(link, dom)
        val canonical = dom.selectFirst("link[rel=canonical]")?.attr("href").orEmpty()
        val ogUrl = document.meta("og:url")
        for ((field, value) in listOf("canonical" to canonical, "og-url" to ogUrl)) {
            val status = when { value.isEmpty() -> "missing"; link.matches(value) -> "match"; else -> "other" }
            report.add(field, status, raw = listOf(value))
        }
        val audio = dom.select("audio[src],audio source[src]").map { it.absUrl("src") }
        report.add("audio", "ok", audio.size, audio)
        val og = listOf("og:audio", "og:audio:secure_url", "og:audio:url", "twitter:player:stream")
            .map(document::meta).filter { it.isNotBlank() }
        report.add("og-audio", "ok", og.size, og)
        val scripts = dom.select("script:not([src])")
        val types = mapOf(
            "json-ld" to scripts.filter { it.attr("type") == "application/ld+json" },
            "next" to scripts.filter { it.id() == "__NEXT_DATA__" },
            "palcoq" to scripts.filter { "_palcoq" in it.data() },
            "sc-hydration" to scripts.filter { "__sc_hydration" in it.data() },
            "cloudcast" to scripts.filter { "previewUrl" in it.data() }
        )
        for ((key, values) in types) if (values.isNotEmpty() || key in setOf("json-ld", "next"))
            report.add(key, "ok", values.size, values.flatMap { assets(it.data()) })
        val album = dom.select("[data-tralbum]")
        if (album.isNotEmpty()) report.add("tralbum", "ok", album.size, album.flatMap { assets(it.attr("data-tralbum")) })
        if (link.site == MusicSite.PALCO) {
            report.add("scripts", "ok", scripts.size, scripts.flatMap { assets(it.data()) })
            // Fixed selectors only. Do not evaluate any linked scripts or follow the discovered links.
            val rows = dom.select("#js-cnt-musicas li")
            val anchors = rows.flatMap { it.select("a[href]") }.map { it.absUrl("href") }
            report.add("song-rows", "ok", rows.size, anchors)
            report.add("matching-song", "ok", anchors.count { link.matches(it) })
            val downloads = dom.select("a[download][href],a[href]").map { it.absUrl("href") }
                .filter { it.substringBefore('?').endsWith(".mp3", true) }
            report.add("mp3-link", "ok", downloads.size, downloads)
            val player = dom.select("link[as=audio][href],link[rel=enclosure][href],meta[itemprop=contentUrl]")
                .map { it.absUrl(if (it.hasAttr("href")) "href" else "content") }
            report.add("media-link", "ok", player.size, player)
            val scriptsByHost = dom.select("script[src]").map { it.absUrl("src") }
            report.add("linked-scripts", "ok", scriptsByHost.size, scriptsByHost)
            report.add("anchor-count", "ok", dom.select("a[href]").size)
            report.add("noscript-count", "ok", dom.select("noscript").size)
            report.add("article-count", "ok", dom.select("article,main,h1").size)
            report.add("body-size", "ok", html.length)
            for (field in listOf("music", "musicas", "song", "songs", "artist", "slug", "dns", "mp3",
                "audio", "stream", "contentUrl", "downloadable", "isAccessibleForFree")) {
                val key = Regex(""""$field"\s*:""")
                report.add("field-$field", "ok", key.findAll(html).count())
            }
        }
        if (!document.readable()) {
            report.add("result", "excluded-page")
            return
        }
        val pageMedia = PageMedia.parse(html, link.url)
        report.add("PageMedia", "ok", pageMedia.size, pageMedia.map { it.url })
        val selected = document.recording()
        if (selected == null) {
            report.add("result", "no-source")
            return
        }
        report.add("NativeMusic", if (selected.preview) "preview" else "source", 1, listOf(selected.asset))
        if (selected.verifyMp3 && inspectMusicMp3(selected) == null) {
            report.add("result", "invalid-mp3")
            return
        }
        report.add("result", "ok")
    }
}
