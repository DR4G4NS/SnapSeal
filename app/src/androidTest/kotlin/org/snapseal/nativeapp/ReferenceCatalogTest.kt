package org.snapseal.nativeapp

import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.net.InetAddress
import java.net.URL
import java.util.zip.ZipInputStream
import javax.net.ssl.HttpsURLConnection
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import javax.net.ssl.SSLException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReferenceCatalogTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    @Test fun allTextEntriesResolveOnlyAnExplicitSubmission() {
        val context = instrumentation.targetContext
        val catalog = context.referenceCatalog()
        val sample = "https://interactive-examples.mdn.mozilla.net/media/cc0-videos/flower.mp4"
        val modules = mutableSetOf<String>()
        val bundled = context.app.engine.hasCompatibility
        if (bundled) {
            val stream = context.assets.open("extractor.pyz").buffered()
            // The upstream executable starts with a short Python shebang, before the ZIP header.
            stream.mark(128)
            if (stream.read() == '#'.code) {
                var remaining = 126
                while (remaining-- > 0 && stream.read() != 10) Unit
                require(remaining > 0)
            } else stream.reset()
            ZipInputStream(stream).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (entry.name.contains("yt_dlp/extractor/") && entry.name.endsWith(".py")) {
                        modules += entry.name.substringAfterLast('/').removeSuffix(".py")
                    }
                }
            }
        }
        val report = File(context.cacheDir, "reference-check.tsv")
        report.writeText("name\taccess\tform\tmoduleByName\n")
        assertEquals(45, catalog.entries.size)
        assertTrue(!bundled || "youtube" in modules || "vimeo" in modules)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            for (entry in catalog.entries) {
                assertTrue(entry in catalog.search(entry.name, entry.access))
                scenario.onActivity { a ->
                    var result: String? = null
                    a.referenceSheet(entry, catalog, sample, { fail("No deben abrirse alternativas solas") }) {
                        result = it
                    }
                    assertNotNull(a.controlNamed(entry.name))
                    assertNull(result)
                    a.press(a.uiText("Ver formatos"))
                    assertEquals(sample, result)
                    var browser: String? = null
                    a.referenceSheet(entry, catalog, sample, { fail("Alternativa inesperada") },
                        { browser = it }) { fail("Acción inesperada") }
                    assertNull(browser)
                    a.press(a.uiText("Abrir en el navegador"))
                    assertEquals(sample, browser)
                }
                report.appendText("${entry.name}\t${entry.access.code}\tOK\t${siteSearchKey(entry.name) in modules}\n")
            }
        }
        assertEquals(46, report.readLines().size)
    }

    // Opt-in compatibility check of the exact legacy HTTPS roots. No session, landing page,
    // cross-site redirect or media is loaded. Never execute JavaScript or visit short links.
    @Test fun manualHttpsHeaders(): Unit = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("legacyHeaders") == "true")
        val context = instrumentation.targetContext
        val names = context.referenceCatalog().entries.filter { it.access == SiteAccess.MANUAL }
        val adult = InstrumentationRegistry.getArguments().getString("adultHeaders") == "true"
        val hosts = if (adult) NativeMature.homes.values.map(::browserHost) else listOf("wapking.com", "freshmaza.info", "yumvideo.com", "m.vuclip.com", "dailytube.in",
            "hotsouth.net", "mirchifun.com", "animeflv.net", "mp4mania.com", "m.elanimeonline.com",
            "animalog.com.br", "www.animeq.com.br", "www.animeyt.tv", "www.atozmp3.co", "djpunjab.com",
            "www.tubetamil.com", "www.filmywap.com", "videoming.com", "live.cima4u.tv", "jkanime.net",
            "joymovies.com", "indianmoviepro.com", "yevideo.com", "yovideo.in")
        val report = File(context.cacheDir, if (adult) "adult-head.tsv" else "reference-head.tsv")
        val completed = if (InstrumentationRegistry.getArguments().getString("remaining") == "true" && report.exists())
            report.readLines().drop(1).mapNotNull { it.split('\t').getOrNull(1) }.toSet().intersect(hosts.toSet())
            else emptySet()
        if (completed.isEmpty()) report.writeText("name\thost\tHEAD\n")
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            // Keep the test foregrounded. Some devices suspend idle, windowless test processes.
            scenario.onActivity { it.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
            val workers = Dispatchers.IO.limitedParallelism(3)
            val results = hosts.filterNot { it in completed }.map { host ->
                val entry = names.single { it.matchesHost(host) }
                async(workers) {
                    // connectTimeout is per address on some Android versions, not per host. Bound the
                    // entire check, including resolver and certificate negotiation, independently.
                    val request = FutureTask {
                        try { head(host) }
                        catch (_: java.net.UnknownHostException) { "no DNS" }
                        catch (_: java.net.SocketTimeoutException) { "timeout" }
                        catch (_: SSLException) { "TLS" }
                        catch (_: Exception) { "unavailable" }
                    }
                    Thread(request, "SnapSeal-Head").apply { isDaemon = true; start() }
                    val status = try { request.get(14, TimeUnit.SECONDS) }
                        catch (_: TimeoutException) { request.cancel(false); "timeout" }
                    val line = "${entry.name}\t$host\t$status\n"
                    synchronized(report) { report.appendText(line) }
                    line
                }
            }.awaitAll()
            assertEquals(if (adult) 12 else 24, hosts.size)
            assertEquals(hosts.size, results.size + completed.size)
            assertEquals(hosts.size + 1, report.readLines().size)
        }
    }

    private fun head(host: String): String {
        if (InetAddress.getAllByName(host).any {
                it.isLoopbackAddress || it.isSiteLocalAddress || it.isLinkLocalAddress || it.isAnyLocalAddress ||
                    it.isMulticastAddress || it.address.size == 16 && (it.address[0].toInt() and 0xfe) == 0xfc
            }) return "nonpublic"
        val page = URL("https://$host/").openConnection() as HttpsURLConnection
        return try {
            page.requestMethod = "HEAD"
            page.instanceFollowRedirects = false
            page.useCaches = false
            page.connectTimeout = 6000
            page.readTimeout = 6000
            page.setRequestProperty("User-Agent", "SnapSeal/0.2 Android site compatibility")
            page.setRequestProperty("Accept", "text/html")
            val status = page.responseCode
            val redirect = page.getHeaderField("Location")
            val detail = if (status !in 300..399 || redirect == null) "" else {
                val next = URL(page.url, redirect)
                val base = host.removePrefix("www.").removePrefix("m.")
                if (next.protocol == "https" && (next.host == base || next.host.endsWith(".$base")))
                    " same-domain" else " external"
            }
            "$status$detail"
        } finally { page.disconnect() }
    }
}
