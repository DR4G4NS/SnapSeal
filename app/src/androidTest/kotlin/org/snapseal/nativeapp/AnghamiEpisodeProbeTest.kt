package org.snapseal.nativeapp

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Opt-in, fixed episode. Read the public HTML once. No player, feed or audio requests. */
@RunWith(AndroidJUnit4::class)
class AnghamiEpisodeProbeTest {
    /** Exercises the Android JSON/XML parsers and the saved selection without
     * opening a socket, starting playback or changing the user's settings. */
    @Test fun localEpisodeAndFeed() = runBlocking {
        val page = "https://play.anghami.com/episode/43051"
        val feed = "https://play.anghami.com/podcast/1600/feed"
        val origin = requireNotNull(NativeOpenMusic.link(page))
        val card = """<link rel="canonical" href="$page"><link rel="alternate" type="application/rss+xml" href="$feed">
            <script type="application/ld+json">{"@type":"PodcastEpisode","name":"Planeta","url":"$page"}</script>"""
        suspend fun media(name: String): Media {
            val track = "https://media.anghami.com/podcast/$name.mp3"
            val xml = """<rss version="2.0"><channel><item><link>$page</link><title>Planeta</title>
                <enclosure type="audio/mpeg" length="1234567" url="$track"/></item></channel></rss>"""
            val calls = mutableListOf<String>()
            val data = NativeOpenMusic.read(origin) { address, _, _, allow ->
                calls += address
                assertTrue(allow(address))
                when (address) {
                    page -> card
                    feed -> xml
                    else -> error("Unexpected request")
                }
            }
            assertEquals(listOf(page, feed), calls)
            val document = requireNotNull(data?.downloadDocument())
            val result = requireNotNull(NativeResolver(false, false).normalize(page, document, "native-public", 0))
            assertEquals(track, result.streams.single().url)
            return result
        }
        val old = media("invernadero")
        val choice = old.formats.single()
        assertTrue(choice.audio && old.nativePlan(choice, false) != null)
        assertNull(media("otro").nativePlan(choice, false))
    }

    @Test fun publicEpisodeFields() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("anghamiEpisode") == "true")
        val inst = InstrumentationRegistry.getInstrumentation()
        assumeTrue(inst.targetContext.unmeteredWifi())
        val address = inst.context.assets.open("additional_media.json").bufferedReader().use {
            JSONArray(it.readText()).items().single { row -> row.text("name") == "Anghami" }.text("url")
        }
        require(address == "https://play.anghami.com/episode/94161992")
        val origin = requireNotNull(NativeOpenMusic.link(address))
        val counts = try {
            runBlocking {
                withTimeoutOrNull(28_000) {
                    var current = origin
                    val html = NativeWeb.text(address, headers = mapOf("Accept" to "text/html,application/xhtml+xml")) {
                        current = NativeOpenMusic.follow(current, it)
                        true
                    }
                    fields(current, html)
                } ?: mapOf("timeout" to 1)
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: NativeHttpError) {
            mapOf("http" to error.status)
        } catch (_: ProtectedMedia) {
            mapOf("restricted" to 1)
        } catch (_: IOException) {
            mapOf("unavailable" to 1)
        } catch (_: Exception) {
            mapOf("parse-error" to 1)
        }
        assertTrue(counts.isNotEmpty() && counts.keys.all { it.matches(Regex("[a-z0-9-]+")) })
        val rows = counts.map { (key, n) -> "$key\t$n" }
        File(inst.targetContext.cacheDir, "anghami-episode.tsv").writeText(
            "field\tcount\n" + rows.joinToString("\n", postfix = "\n"))
    }

    private fun fields(page: OpenMusicLink, source: String): Map<String, Int> {
        val card = openMusicPage(page, source)
        val doc = Jsoup.parse(source, page.url)
        val canonical = doc.select("link[rel=canonical][href]").map { it.absUrl("href") }
        val graph = doc.select("meta[property=og:url],meta[name=og:url]").map { it.attr("content") }
        val title = doc.title().trim()
        val headings = doc.select("h1").filterNot(::hiddenMediaElement)
        val artist = doc.select("a[href*=/artist/]").filterNot(::hiddenMediaElement)
        val scripts = doc.select("script:not([src])")
        fun matches(raw: String) = page.identifies(NativeOpenMusic.link(raw))
        return linkedMapOf(
            "page" to 1,
            "card" to if (card != null) 1 else 0,
            "artist" to if (!card?.artist.isNullOrBlank()) 1 else 0,
            "seconds" to if ((card?.seconds ?: 0) > 0) 1 else 0,
            "formats" to (card?.downloads?.size ?: 0),
            "official-player" to if (card?.player == null) 0 else 1,
            "canonical" to canonical.size, "canonical-same" to canonical.count(::matches),
            "og-url" to graph.size, "og-url-same" to graph.count(::matches),
            "og-title" to doc.select("meta[property=og:title],meta[name=og:title]").size,
            "twitter-title" to doc.select("meta[name=twitter:title],meta[property=twitter:title]").size,
            "site-title" to if (title.contains("anghami", true)) 1 else 0,
            "headings" to headings.size,
            "heading-in-title" to headings.count { it.text().isNotBlank() && title.contains(it.text(), true) },
            "artist-links" to artist.size,
            "artist-labels" to artist.count { it.text().isNotBlank() },
            "id-scopes" to doc.select("[data-episode-id]").count { it.attr("data-episode-id") == page.id },
            "same-page-links" to doc.select("a[href],link[rel=alternate][href]").count { matches(it.absUrl("href")) },
            "jsonld" to doc.select("script[type=application/ld+json]").size,
            "json" to doc.select("script[type=application/json]").size,
            "episode-schema" to scripts.count { "PodcastEpisode" in it.data() },
            "structured-audio" to scripts.count { "AudioObject" in it.data() },
            "enclosure" to scripts.count { "enclosure" in it.data() },
            "content" to scripts.count { "contentUrl" in it.data() },
            "download-action" to scripts.count { "DownloadAction" in it.data() },
            "download-control" to doc.select("a[download][href]").size,
            "players" to doc.select("iframe[src],audio,video,meta[name=twitter:player]").size,
            "feed" to doc.select("link[type=application/rss+xml][href],a[type=application/rss+xml][href]").size,
            "data-object" to doc.select("script[type=application/json],script[type=application/ld+json]").count {
                page.id in it.data()
            },
            "time" to doc.select("time[datetime],[itemprop=duration],meta[property=music:duration]").size
        )
    }
}
