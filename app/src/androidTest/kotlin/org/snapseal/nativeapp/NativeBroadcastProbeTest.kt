package org.snapseal.nativeapp

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.IOException
import java.net.URI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Optional public HTML check. Only fixed samples and the unique declared
 * Vidio publication are eligible. The report contains counters, never page data. */
@RunWith(AndroidJUnit4::class)
class NativeBroadcastProbeTest {
    private val expected = mapOf(
        "Twitch" to "https://www.twitch.tv/videos/6528877",
        "Vimeo" to "https://vimeo.com/76979871",
        "Bola" to "https://www.bola.com/indonesia/read/8254977/" +
            "usaha-keras-john-herdman-bisa-segera-lancar-berbahasa-indonesia-rutin-lontarkan-kosakata-baru-di-konferensi-pers"
    )
    private val headers = mapOf("Accept" to "text/html,application/xhtml+xml", "Accept-Language" to "es,en;q=0.8")
    private val rows = mutableListOf<String>()

    @Test fun publicDeclarations() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("broadcastPublic") == "true")
        val onlyVimeo = args.getString("broadcastOnlyVimeo") == "true"
        val inst = InstrumentationRegistry.getInstrumentation()
        val samples = inst.context.assets.open("public_media.json").bufferedReader().use {
            JSONArray(it.readText()).items()
        }
        val output = File(inst.targetContext.cacheDir, "broadcast-public.tsv")
        runBlocking(Dispatchers.IO) {
            for ((name, address) in expected) {
                if (onlyVimeo && name != "Vimeo") continue
                val record = samples.single { it.text("name") == name }
                require(record.text("url") == address)
                if (name == "Bola") {
                    var player: EmbedTarget? = null
                    val complete = probe("bola") {
                        val article = requireNotNull(embedArticle(address))
                        val body = NativeWeb.text(article.url, headers = headers, allow = article::accepts)
                        val result = embeddedPage(article, body, false)
                        player = result?.players?.singleOrNull()?.takeIf { it.service == EmbedService.VIDIO }
                        counts(address, body, result?.direct, false, player) +
                            mapOf("declared-vidio" to if (player == null) 0 else 1)
                    }
                    if (!complete) continue
                    val selected = player ?: continue
                    probe("vidio") {
                        require(embedTarget(selected.url) == selected)
                        val page = requireNotNull(embedArticle(selected.url))
                        require(page.domain == "vidio.com" && page.key == selected.key)
                        val body = NativeWeb.text(page.url, headers = headers, allow = page::accepts)
                        val result = embeddedPage(page, body, true)
                        counts(page.url, body, result?.direct, result != null && result.direct == null, selected)
                    }
                } else probe(name.lowercase()) {
                    val route = requireNotNull(broadcastRoute(address))
                    val body = NativeWeb.text(route.page, 3_000_000, headers, route::redirect)
                    val page = NativeBroadcast.verified(address, NativeBroadcast.inspect(address, body))
                    counts(address, body, page, page?.optJSONArray("formats")?.length() == 0)
                }
            }
        }
        val line = Regex("""(?:twitch|vimeo|bola|vidio)\t[a-z0-9-]+\t[0-9]+""")
        assertTrue(rows.isNotEmpty() && rows.all(line::matches))
        output.writeText("site\tfield\tcount\n" + rows.joinToString("\n", postfix = "\n"))
    }

    private suspend fun probe(name: String, read: suspend () -> Map<String, Int>): Boolean {
        val result = try {
            withTimeoutOrNull(35_000) { read() } ?: mapOf("timeout" to 1)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: NativeHttpError) {
            mapOf("http" to error.status)
        } catch (_: ProtectedMedia) {
            mapOf("restricted" to 1)
        } catch (_: NativeLimit) {
            mapOf("limit" to 1)
        } catch (_: IOException) {
            mapOf("unavailable" to 1)
        } catch (_: Exception) {
            mapOf("parse-error" to 1)
        }
        for ((key, value) in result) rows.add("$name\t$key\t$value")
        return result["page"] == 1
    }

    private fun counts(address: String, html: String, data: JSONObject?, playerOnly: Boolean,
                       vidio: EmbedTarget? = null): Map<String, Int> {
        val doc = Jsoup.parse(html, address)
        val formats = data?.optJSONArray("formats").items()
        val inline = doc.select("script:not([src])")
        val route = broadcastRoute(address)
        val page = URI(address)
        fun same(raw: String): Boolean {
            if (route != null) return route.references(raw)
            val url = runCatching { page.resolve(raw.trim()).toString() }.getOrNull() ?: return false
            val target = embedTarget(url) ?: return false
            return vidio != null && target.service == EmbedService.VIDIO && target.key == vidio.key
        }
        val videos = doc.declaredVideos()
        val ids = videos.map { it.identity(route?.id ?: vidio?.key.orEmpty(), ::same) }
        val fields = videos.mapNotNull { it.video.socialValue("contentUrl").takeIf(String::isNotBlank) }
        val samePage = fields.count(::same)
        val files = fields.count { url ->
            if (same(url)) return@count false
            val asset = screenAsset(url) ?: return@count false
            mediaUrl(asset) != null && publicVideoPath(URI(asset))
        }
        val summary = linkedMapOf(
            "page" to 1, "player-only" to if (playerOnly) 1 else 0,
            "formats" to formats.size,
            "progressive" to formats.count { it.text("protocol") == "https" },
            "hls" to formats.count { it.text("protocol") == "m3u8_native" },
            "dash" to formats.count { it.text("protocol") == "dash" },
            "direct-elements" to doc.select("video[src],video source[src],video[data-src]").size,
            "video-identities" to doc.select("[data-video-id],[data-clip-id]").size,
            "download-controls" to doc.select("[download],[data-download-url]").size,
            "json-ld" to doc.select("script[type=application/ld+json]").size,
            "json" to doc.select("script[type=application/json]").size,
            "video-objects" to inline.count { "VideoObject" in it.data() },
            "actions" to inline.count { "DownloadAction" in it.data() },
            "player-config" to inline.count { "playerConfig" in it.data() },
            "content-fields" to inline.count { "contentUrl" in it.data() },
            "parsed-videos" to videos.size,
            "exact-identity" to ids.count { it == true },
            "ambiguous-identity" to ids.count { it == null },
            "other-identity" to ids.count { it == false },
            "content-publication" to samePage,
            "content-file" to files,
            "content-other" to fields.size - samePage - files,
            "content-array" to videos.count { it.video.optJSONArray("contentUrl") != null },
            "content-object" to videos.count { it.video.optJSONObject("contentUrl") != null },
            "encoding" to videos.count { it.video.has("encoding") },
            "allows-download" to videos.count { it.video.authorizesDownload() }
        )
        if (route?.kind == BroadcastKind.VIMEO) {
            // A mismatch in an ID, a different page and a non-page schema label
            // are different outcomes. Never write a field or address to the report.
            val names = mapOf("identifier" to "identifier", "videoId" to "video-id", "video_id" to "id-field",
                "url" to "url", "embedUrl" to "embed", "mainEntityOfPage" to "main", "@id" to "node")
            val canonical = doc.select("link[rel=canonical][href]").map { it.attr("href") } +
                doc.select("meta[property=og:url][content],meta[name=og:url][content]").map { it.attr("content") }
            summary["canonical"] = canonical.size
            summary["same-canonical"] = canonical.count(::same)
            for (declared in videos) {
                for ((type, row) in listOf("video" to declared.video, "parent" to declared.page)) {
                    if (row == null) continue
                    for ((field, tag) in names) {
                        if (!row.has(field) || row.isNull(field)) continue
                        val value = row.optJSONObject(field)?.socialValue("value", "@id", "url")
                            ?: row.socialValue(field)
                        val address = runCatching { page.resolve(value.trim()).toString() }.getOrNull().orEmpty()
                        val result = when {
                            value.isEmpty() -> "empty"
                            value.startsWith('#') -> "fragment"
                            value == route.id || same(value.substringBefore('#')) -> "same"
                            value.all(Char::isDigit) -> "other-number"
                            broadcastRoute(address) != null -> "other-video"
                            route.same(broadcastRoute(address.substringBefore('?').substringBefore('#'))) -> "query"
                            value.startsWith("https://") -> "other-page"
                            else -> "label"
                        }
                        val key = "$type-$tag-$result"
                        summary[key] = (summary[key] ?: 0) + 1
                    }
                }
            }
        }
        return summary
    }
}
