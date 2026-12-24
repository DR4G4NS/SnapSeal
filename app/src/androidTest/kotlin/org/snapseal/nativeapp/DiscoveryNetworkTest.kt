package org.snapseal.nativeapp

import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.URL
import javax.net.ssl.HttpsURLConnection

/** Public network probes only. Never read WebView data or a user's saved links. */
@RunWith(AndroidJUnit4::class)
class DiscoveryNetworkTest {
    private val inst get() = InstrumentationRegistry.getInstrumentation()
    private val args get() = InstrumentationRegistry.getArguments()
    private val engine get() = inst.targetContext.app.engine

    @Test fun searchFiltersListsAndPublicComments() {
        assumeTrue(args.getString("network") == "true")
        val log = File(inst.targetContext.cacheDir, "discovery.tsv")
        log.writeText("probe\tresult\tms\n")
        ActivityScenario.launch(MainActivity::class.java).use {
            runBlocking {
                suspend fun probe(name: String, run: suspend () -> String) {
                    val started = SystemClock.elapsedRealtime()
                    val result = runCatching { run() }.getOrElse { e ->
                        val spot = e.stackTrace.firstOrNull { it.className.startsWith("org.snapseal.nativeapp.") }
                        val code = (e as? NativeHttpError)?.let { it.status.toString() + (it.redirect?.name ?: "") }.orEmpty()
                        "error ${e.javaClass.simpleName}$code ${spot?.fileName}:${spot?.lineNumber}"
                    }
                    log.appendText("$name\t$result\t${SystemClock.elapsedRealtime() - started}\n")
                    // Pace the independent opt-in queries like manual navigation.
                    kotlinx.coroutines.delay(1200)
                }
                val query = "Blender open movie"
                var original = emptyList<Clip>()
                var channel: Clip? = null
                var playlist: Clip? = null
                for (category in Category.entries) {
                    probe(category.name) {
                        val clips = engine.search(query, QueryFilters(category), count = 5)
                        val valid = when (category) {
                            Category.ALL -> clips.filter { linkIn(it.url) == it.url }
                            Category.VIDEO -> { original = clips; clips.filterNot { it.playlist } }
                            Category.MUSIC -> clips.filterNot { it.playlist }
                            Category.SHORTS -> clips.filter { "/shorts/" in it.url }
                            Category.CHANNEL -> clips.filter { isChannelUrl(it.url) }.also { channel = it.firstOrNull() }
                            Category.PLAYLIST -> clips.filter { isCollectionUrl(it.url) && !isChannelUrl(it.url) }
                                .also { playlist = it.firstOrNull() }
                        }
                        "valid=${valid.size}/${clips.size}"
                    }
                }
                probe("next page") {
                    val clips = engine.search(query, page = 1, count = 5)
                    "new=${clips.count { item -> original.none { it.url == item.url } }}/${clips.size}"
                }
                probe("filter <4 min") {
                    val videos = engine.search(query, QueryFilters(duration = 1), count = 6)
                    check(videos.all { it.seconds in 1..239 && !it.live && !it.playlist })
                    "short=${videos.size}/${videos.size}"
                }
                probe("upload date, HD, subtitles") {
                    val clips = engine.search(query, QueryFilters(order = 2, hd = true, captions = true), count = 4)
                    "results=${clips.size}"
                }
                probe("channel") {
                    val url = channel?.url ?: "https://www.youtube.com/@BlenderOfficial"
                    val result = engine.collection(url.trimEnd('/') + "/videos", 1, 5)
                    "items=${result.clips.size}"
                }
                probe("playlist") {
                    val url = playlist?.url ?: return@probe "no playlist"
                    val result = engine.collection(url, 1, 5)
                    "items=${result.clips.size}"
                }
                probe("comments") {
                    val result = engine.comments("https://www.youtube.com/watch?v=aqz-KE-bpKQ", false)
                    "items=${result.size}"
                }
            }
        }
        val report = log.readLines().drop(1)
        assertEquals(Category.entries.size + 6, report.size)
        for (row in report) {
            val value = row.split('\t')[1]
            assertTrue("Sin resultados para ${row.substringBefore('\t')}: $value",
                Regex("^(valid|new|short|results|items)=[1-9][0-9]*(/[0-9]+)?$").matches(value))
        }
    }

    @Test fun audioResultsAndOptInSuggestions(): Unit = runBlocking {
        assumeTrue(args.getString("network") == "true")
        ActivityScenario.launch(MainActivity::class.java).use {
            val query = "creative commons music"
            val filter = QueryFilters(Category.MUSIC, provider = SearchProvider.SOUNDCLOUD)
            val first = engine.search(query, filter, count = 3)
            val next = engine.search(query, filter, page = 1, count = 3)
            assertEquals(3, first.size)
            assertTrue(first.all { it.url.startsWith("https://soundcloud.com/") && it.title.isNotBlank() })
            assertTrue(next.isNotEmpty() && next.none { later -> first.any { it.url == later.url } })
            val suggestions = searchSuggestions("Blender Open", "es")
            assertTrue(suggestions.isNotEmpty())
            File(inst.targetContext.cacheDir, "soundcloud.tsv")
                .writeText("first\tnext\tsuggestions\n${first.size}\t${next.size}\t${suggestions.size}\n")
        }
    }

    @Test fun restrictedSearchShowsPublicMedia() {
        assumeTrue(args.getString("network") == "true")
        val prefs = inst.targetContext.prefs
        val existed = prefs.contains("youtubeRestricted")
        val original = prefs.getBoolean("youtubeRestricted", false)
        try {
            prefs.edit().putBoolean("youtubeRestricted", true).commit()
            ActivityScenario.launch(MainActivity::class.java).use {
                runBlocking {
                    val videos = engine.search("Blender open movie", count = 3)
                    assertTrue(videos.isNotEmpty())
                    val shorts = engine.search("Blender open movie", QueryFilters(Category.SHORTS))
                    assertTrue(shorts.isNotEmpty())
                }
            }
        } finally {
            val edit = prefs.edit()
            if (existed) edit.putBoolean("youtubeRestricted", original) else edit.remove("youtubeRestricted")
            edit.commit()
        }
    }

    @Test fun shortsNextPage() {
        assumeTrue(args.getString("network") == "true")
        val query = "Blender open movie"
        val filters = QueryFilters(Category.SHORTS)
        ActivityScenario.launch(MainActivity::class.java).use {
            runBlocking {
                val first = engine.search(query, filters)
                val next = engine.search(query, filters, page = 1)
                assertTrue("The first page was empty", first.isNotEmpty())
                assertTrue("No new Shorts", next.isNotEmpty())
                assertTrue(next.all { item -> "/shorts/" in item.url && first.none { it.url == item.url } })
                assertEquals(next, engine.search(query, filters, page = 1))
                File(inst.targetContext.cacheDir, "shorts-check.tsv")
                    .writeText("first\tsecond\n${first.size}\t${next.size}\n")
            }
        }
    }

    @Test fun publicMedia() {
        assumeTrue(args.getString("extract") == "true")
        val rows = JSONArray(inst.context.assets.open(publicMediaAsset()).bufferedReader().use { it.readText() })
        val names = args.getString("subset").orEmpty().split(',').map { it.trim() }.filter { it.isNotBlank() }.toSet()
        val known = rows.items().map { it.getString("name") }.toSet()
        require(known.containsAll(names)) { "Sitios desconocidos: ${names - known}" }
        val delivery = args.getString("delivery") == "true"
        val filename = when {
            args.getString("additional") == "true" -> "media-additional.tsv"
            names.isEmpty() -> "media-check.tsv"
            else -> "media-subset.tsv"
        }
        val report = File(inst.targetContext.cacheDir, filename)
        report.writeText("site\tresult\tms\n")
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { it.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
            runBlocking {
                for (index in 0 until rows.length()) {
                    val item = rows.getJSONObject(index)
                    val name = item.getString("name")
                    if (names.isNotEmpty() && name !in names) continue
                    val url = item.getString("url")
                    if (url.isEmpty()) { report.appendText("$name\tno sample\t0\n"); continue }
                    require(webUrl(url) == url && linkIn(url) == url)
                    val started = SystemClock.elapsedRealtime()
                    val result = runCatching {
                        val metadata = engine.inspect(url)
                        val summary = "audio=${metadata.formats.count { it.audio }},video=${metadata.formats.count { !it.audio }},streams=${metadata.streams.size}"
                        if (!delivery) summary else {
                            val primary = metadata.streams.joinToString("+", transform = ::probeSource)
                            val failed = primary.contains("HTTP") || primary == "unavailable"
                            val other = if (failed) metadata.variants.flatMap { it.streams }
                                .filterNot { it in metadata.streams }.distinctBy { it.url }.take(2)
                                .joinToString("+", transform = ::probeSource) else ""
                            summary + ",delivery=" + primary + if (other.isNotEmpty()) ",alternative=$other" else ""
                        }
                    }.getOrElse { it.userMessage() }
                    report.appendText("$name\t$result\t${SystemClock.elapsedRealtime() - started}\n")
                }
            }
        }
        assertEquals((if (names.isEmpty()) rows.length() else names.size) + 1, report.readLines().size)
    }

    /** Read at most one KiB from public media. No credentials, payloads or URLs are logged. */
    private fun probeSource(source: Source): String {
        return try {
            var current = source.url
            repeat(5) {
                val address = URL(publicAsset(current) ?: return "invalid URL")
                val http = address.openConnection() as HttpsURLConnection
                try {
                    http.instanceFollowRedirects = false
                    http.connectTimeout = 10_000
                    http.readTimeout = 12_000
                    source.headers.forEach { (key, value) ->
                        if (key in setOf("User-Agent", "Referer", "Origin", "Accept", "Accept-Language"))
                            http.setRequestProperty(key, value)
                    }
                    http.setRequestProperty("Range", "bytes=0-1023")
                    when (val code = http.responseCode) {
                        301, 302, 303, 307, 308 -> {
                            val target = http.getHeaderField("Location") ?: return "missing redirect"
                            current = URL(address, target).toString()
                        }
                        200, 206 -> {
                            val bytes = ByteArray(1024)
                            val n = http.inputStream.use { it.read(bytes) }
                            if (n <= 0) return "empty"
                            val text = String(bytes, 0, n, Charsets.ISO_8859_1).trimStart()
                            val mime = http.contentType.orEmpty().substringBefore(';').lowercase()
                            return when {
                                text.startsWith("#EXTM3U") -> "HLS"
                                "<MPD" in text -> "DASH"
                                mime.contains("html") || text.startsWith("<") -> "HTML"
                                text.substring(4.coerceAtMost(text.length)).startsWith("ftyp") -> "MP4"
                                text.startsWith("ID3") -> "MP3"
                                text.startsWith("OggS") -> "OGG"
                                mime.startsWith("audio/") -> "audio"
                                mime.startsWith("video/") -> "video"
                                else -> "binary"
                            }
                        }
                        else -> return "HTTP $code"
                    }
                } finally { http.disconnect() }
            }
            "redirect loop"
        } catch (_: Exception) {
            "unavailable"
        }
    }
}
