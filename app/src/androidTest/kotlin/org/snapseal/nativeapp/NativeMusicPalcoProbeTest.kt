package org.snapseal.nativeapp

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.net.URI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.jsoup.Jsoup
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** One approved public **page** only. No WebView, media request, script, second page,
 * API or storage access. The TSV contains a closed vocabulary and numeric counters.
 */
@RunWith(AndroidJUnit4::class)
class NativeMusicPalcoProbeTest {
    @Test fun publicArtist() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("palcoArtist") == "true")
        val inst = InstrumentationRegistry.getInstrumentation()
        val owner = "https://www.palcomp3.com.br/ciadavaneira/"
        val list = runBlocking(Dispatchers.IO) {
            withTimeoutOrNull(35_000) { NativeMusic.collection(owner, 1, 30) }
        }
        val clips = list?.clips.orEmpty()
        File(inst.targetContext.cacheDir, "palco-artist.tsv").writeText(
            "count\treceived\tpublic\tmatches\n" +
                "${list?.count}\t${list?.received}\t${clips.size}\t${clips.count { it.url == owner + "cuida-bem-dela/" }}\n")
        assertTrue(clips.isNotEmpty() && clips.all { it.url.startsWith(owner) })
    }

    @Test fun publicDeclarations() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("palcoPublic") == "true")
        val inst = InstrumentationRegistry.getInstrumentation()
        val sample = inst.context.assets.open(publicMediaAsset()).bufferedReader().use {
            JSONArray(it.readText()).items().single { item -> item.text("name") == "Palco MP3" }.text("url")
        }
        require(sample == "https://www.palcomp3.com.br/maiaraemaraisaoficial/nossas-composicoes-cuida-bem-dela/" ||
            sample == "https://www.palcomp3.com.br/ciadavaneira/cuida-bem-dela/")
        val link = requireNotNull(musicPageLink(sample))
        val output = File(inst.targetContext.cacheDir, "palco-public.tsv")
        val rows = try {
            runBlocking(Dispatchers.IO) { withTimeoutOrNull(35_000) {
                val html = NativeWeb.text(sample, headers = NativeMusic.pageHeaders(link.site)) { link.matches(it) }
                inspect(link, html)
            } } ?: mapOf("timeout" to 1)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: NativeHttpError) {
            mapOf("http" to error.status)
        } catch (_: ProtectedMedia) {
            mapOf("restricted" to 1)
        } catch (_: NativeLimit) {
            mapOf("length-limit" to 1)
        } catch (_: java.io.IOException) {
            mapOf("unavailable" to 1)
        } catch (_: Exception) {
            mapOf("parse-error" to 1)
        }
        assertTrue(rows.keys.all { it.matches(Regex("[a-z0-9-]+")) })
        output.writeText("field\tcount\n" + rows.entries.joinToString("\n", postfix = "\n") { (key, n) -> "$key\t$n" })
    }

    private fun inspect(link: MusicLink, body: String): Map<String, Int> {
        if (body.isBlank()) return mapOf("empty" to 1)
        if ('<' !in body) return mapOf("non-html" to 1, "characters" to body.length)
        val html = Jsoup.parse(body, link.url)
        val page = MusicDocument(link, html)
        PageAccess(URI(link.url), link).check(html)
        if (html.selectFirst("form[action*=challenge],form[action*=captcha],#challenge-form,[data-paywall=true]") != null ||
            Regex("(?i)^(access denied|just a moment|security check|captcha|verificação|acesso negado|login)")
                .containsMatchIn(html.title().trim())) throw ProtectedMedia()
        val anchors = html.select("a[href],link[href]")
        val paths = anchors.mapNotNull { tag ->
            val url = publicAsset(tag.absUrl("href")) ?: return@mapNotNull null
            val uri = URI(url)
            if (uri.host !in setOf("www.palcomp3.com.br", "palcomp3.com.br", "m.palcomp3.com.br",
                    "palcomp3.com", "www.palcomp3.com", "m.palcomp3.com")) return@mapNotNull null
            uri.path.trim('/').lowercase()
        }
        val fields = linkedMapOf("page" to 1, "characters" to body.length,
            "owner-mentions" to Regex(Regex.escape(link.owner)).findAll(body).count(),
            "slug-mentions" to Regex(Regex.escape(link.slug)).findAll(body).count(),
            "title-has-song" to if (html.title().contains("cuida bem dela", true)) 1 else 0,
            "artist-links" to paths.count { it == link.owner },
            "song-links" to paths.count { it == link.owner + "/" + link.slug },
            "same-owner" to paths.count { it.startsWith(link.owner + "/") },
            "album-links" to paths.count { it.contains("/album/") || it.contains("/albuns/") },
            "playlist-links" to paths.count { it.startsWith("playlists/") || it.startsWith("playlist/") },
            "episode-links" to paths.count { it.startsWith("podcast/") },
            "feed-links" to paths.count { it.endsWith(".rss") || it.endsWith(".xml") ||
                it.endsWith("/rss") || it.endsWith("/feed") || it.startsWith("rss/") },
            "mp3-references" to Regex("(?i)[.]mp3(?:$|[^a-z0-9])").findAll(body).count(),
            "hls-references" to Regex("(?i)[.]m3u8(?:$|[^a-z0-9])").findAll(body).count(),
            "queue-references" to Regex("_palcoq").findAll(body).count())
        for ((key, selector) in mapOf(
            "canonical" to "link[rel=canonical],meta[property=og:url]",
            "official-alternates" to "link[rel=alternate][href]",
            "feed-declarations" to "link[rel=alternate][type*=rss],link[rel=alternate][type*=atom],link[rel=alternate][type*=feed]",
            "podcast-enclosures" to "link[rel=enclosure],enclosure",
            "json-alternates" to "link[rel=alternate][type*=json]",
            "open-graph" to "meta[property^=og:]",
            "og-audio" to "meta[property^=og:audio]",
            "oembed" to "link[type*=oembed]",
            "amp" to "link[rel=amphtml]",
            "data-rows" to "[data-music-id],[data-musica-id],[data-dns],[data-slug],[data-song-id]",
            "microdata" to "[itemscope],[itemprop]",
            "item-lists" to "[itemprop=track],[itemprop=itemListElement]",
            "json-ld" to "script[type=application/ld+json]",
            "json" to "script[type=application/json]",
            "audio" to "audio[src],audio source[src],a[download][href]",
            "player-frames" to "iframe[src]",
            "media" to "link[as=audio],meta[itemprop=contentUrl],[data-mp3],[data-audio]",
            "no-script-links" to "noscript a[href]",
            "app-shell" to "#app,#root,#__next",
            "main-links" to "main a[href],article a[href]"
        )) fields[key] = html.select(selector).size
        for ((name, raw) in listOf("canonical" to html.selectFirst("link[rel=canonical]")?.attr("href").orEmpty(),
                "open-graph" to page.meta("og:url"))) {
            if (raw.isBlank()) continue
            val ref = runCatching { URI(link.url).resolve(raw.trim()) }.getOrNull()
            val path = ref?.path?.trim('/').orEmpty()
            val host = ref?.host?.lowercase()
            val origin = URI(link.url)
            val pieces = path.split('/')
            val checks = mapOf("accepted" to link.matches(raw), "relative" to raw.startsWith('/'),
                "http" to ref?.scheme.equals("http", true), "https" to ref?.scheme.equals("https", true),
                "host" to (host == origin.host), "palco" to (host in setOf("www.palcomp3.com.br",
                    "palcomp3.com.br", "m.palcomp3.com.br", "palcomp3.com", "www.palcomp3.com", "m.palcomp3.com")),
                "root" to path.isEmpty(), "owner" to (pieces.firstOrNull() == link.owner),
                "slug" to (pieces.lastOrNull() == link.slug), "contains-slug" to path.contains(link.slug),
                "artist" to (path == link.owner), "same-path" to path.equals(origin.path.trim('/'), true),
                "same-song" to (pieces.firstOrNull().equals(link.owner, true) &&
                    pieces.lastOrNull().equals(link.slug, true)),
                "slug-ends-like-title" to path.lowercase().endsWith("cuida-bem-dela"),
                "query" to (ref?.query != null), "fragment" to (ref?.fragment != null))
            for ((field, matched) in checks) fields["$name-$field"] = if (matched) 1 else 0
            fields["$name-path-parts"] = pieces.count { it.isNotBlank() }
        }
        fields["identity"] = if (page.readable()) 1 else 0
        if (fields["identity"] == 1) fields["selected"] = if (page.recording() == null) 0 else 1
        return fields
    }
}
