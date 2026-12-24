package org.snapseal.nativeapp

import java.io.File
import java.io.IOException
import java.net.URI
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.junit.Test

/** Optional desktop diagnosis of the fixed public cards. Only flags and
 * counts leave the process. There are no media, API or script requests. */
class NativeInternationalPublicTest {
    private val root = listOf(File("app"), File(".")).first { File(it, "src/androidTest/assets").isDirectory }
    private val headers = mapOf("Accept" to "text/html,application/xhtml+xml", "Accept-Language" to "es,en;q=0.8")

    /** Two projects linked by the public studio. Inspect the articles only,
     * leaving the embedded provider and every media file untouched. */
    @Test fun publicStudio() = runBlocking {
        val report = File(root, "build/reports/public/international-studio.tsv")
        report.parentFile?.mkdirs()
        report.writeText("sample\tfield\tvalue\n")
        for ((sample, path) in listOf("film" to "film/weird-the-al-yankovic-story", "tv" to "television/no-activity")) {
            val url = "https://funnyordie.com/studio/$path/"
            val page = checkNotNull(embedArticle(url))
            fun tally(field: String, value: Int) = report.appendText("$sample\t$field\t$value\n")
            fun flag(field: String, yes: Boolean) = tally(field, if (yes) 1 else 0)
            try {
                val raw = NativeWeb.text(url, headers = headers, allow = page::accepts)
                val result = embeddedPage(page, raw, keepPublicVidio = true)
                val doc = Jsoup.parse(raw, url)
                tally("entry", doc.select("article.single-entry.status-publish").size)
                tally("hero", doc.select(".wp-block-nk-awb.hero .nk-awb-wrap[data-awb-type=yt_vm_video]").size)
                flag("trailer", result != null && result.studio?.matches(result) == true)
                flag("youtube", result?.players?.singleOrNull()?.service == EmbedService.YOUTUBE)
                flag("timed", result?.studio?.clipped == true)
                tally("formats", result?.direct?.optJSONArray("formats")?.length() ?: 0)
            } catch (_: ProtectedMedia) { tally("denied", 1) }
            catch (e: NativeHttpError) { tally("http", e.status) }
            catch (_: IOException) { tally("io", 1) }
        }
    }

    /** One public page and, only if the publisher identifies it, one
     * matching official iframe. No generated URLs or media requests. */
    @Test fun publicIqFrame() = runBlocking {
        val report = File(root, "build/reports/public/international-frame.tsv")
        report.parentFile?.mkdirs()
        report.writeText("site\tfield\tvalue\n")
        fun tally(field: String, value: Int) = report.appendText("iQIYI\t$field\t$value\n")
        fun flag(field: String, yes: Boolean) = tally(field, if (yes) 1 else 0)
        val rows = JSONArray(File(root, "src/androidTest/assets/additional_media.json").readText().removePrefix("\uFEFF"))
        val source = rows.items().single { it.text("name") == "iQIYI" }.text("url")
        val page = checkNotNull(embedArticle(source)).also { require(it.domain == "iq.com" && !it.iqWidget()) }
        try {
            val raw = NativeWeb.text(source, headers = headers, allow = page::accepts)
            val entry = embeddedPage(page, raw, keepPublicVidio = true)
            flag("confirmed-source", entry?.confirmedRegionalPlayer() == true)
            if (entry?.confirmedRegionalPlayer() != true) return@runBlocking
            val url = Jsoup.parse(raw, source).declaredVideos().singleOrNull()?.video.socialValue("embedUrl")
            val widget = embedArticle(url)?.takeIf { it.iqWidget() && it.key == page.key }
            flag("matching-widget", widget != null)
            if (widget == null) return@runBlocking
            val html = NativeWeb.text(widget.url, headers = headers, allow = { it == widget.url })
            val doc = Jsoup.parse(html, widget.url)
            tally("root", doc.select("div#root").size)
            val literals = doc.publisherData("const spaData")
            tally("literals", literals?.size ?: 0)
            val data = literals?.singleOrNull()
            val info = data?.optJSONObject("resInfo")
            flag("id", info.socialValue("qipuIdStr") == page.key)
            flag("numeric-id", info != null && info.socialValue("qipuId") == data.socialValue("decodeId"))
            flag("len", info.socialSeconds("len") > 0)
            flag("state", widget.regionalState(doc)?.card != null)
            val result = embeddedPage(widget, html, keepPublicVidio = true)
            flag("player", result?.confirmedRegionalPlayer() == true)
            tally("formats", result?.direct?.optJSONArray("formats")?.length() ?: 0)
        } catch (_: ProtectedMedia) { tally("denied", 1) }
        catch (e: NativeHttpError) { tally("http", e.status) }
        catch (_: IOException) { tally("io", 1) }
    }

    @Test fun publicCards() = runBlocking {
        val report = File(root, "build/reports/public/international-cards.tsv")
        report.parentFile?.mkdirs()
        report.writeText("site\tfield\tvalue\n")
        for ((name, file) in listOf("Funny or Die" to "public_media", "iQIYI" to "additional_media")) {
            val rows = JSONArray(File(root, "src/androidTest/assets/$file.json").readText().removePrefix("\uFEFF"))
            val url = rows.items().single { it.text("name") == name }.text("url")
            val page = checkNotNull(embedArticle(url)).also { require(it.domain in setOf("funnyordie.com", "iq.com")) }
            fun tally(field: String, value: Int) = report.appendText("$name\t$field\t$value\n")
            fun flag(field: String, yes: Boolean) = tally(field, if (yes) 1 else 0)
            try {
                val raw = NativeWeb.text(url, headers = headers, allow = page::accepts)
                val item = embeddedPage(page, raw, keepPublicVidio = true)
                tally("formats", item?.direct?.optJSONArray("formats")?.length() ?: 0)
                flag("player", item?.officialPlayer == url)
                val doc = Jsoup.parse(raw, url)
                val base = URI(url)
                fun same(value: String): Boolean {
                    val absolute = runCatching { base.resolve(value).toString() }.getOrNull() ?: return false
                    return page.accepts(absolute)
                }
                val cards = doc.select("link[rel=canonical][href]").map { it.attr("href") } +
                    doc.select("meta[property=og:url]").map { it.attr("content") }
                tally("page-refs", cards.size)
                flag("same-page", cards.isNotEmpty() && cards.all(::same))
                if (page.domain == "funnyordie.com") {
                    flag("comments-closed", doc.body().hasClass("comment-hidden"))
                    doc.body().removeClass("comment-hidden")
                    tally("studio-blocks", doc.select("[data-awb-video]").size)
                    flag("preview", page.studioPreview(doc, doc.title()) != null)
                    continue
                }
                val state = page.regionalState(doc)
                flag("state-valid", state != null)
                flag("state-title", state?.card?.title?.isNotBlank() == true)
                val data = doc.select("script#__NEXT_DATA__[type=application/json]:not([src])")
                tally("scripts", data.size)
                val text = data.singleOrNull()?.data()?.trim().orEmpty()
                flag("balanced", musicStructureEnd(text, 0) == text.length)
                val next = socialJson(text) as? JSONObject
                flag("parsed", next != null)
                val query = next?.optJSONObject("query").socialValue("id")
                flag("id", query == page.key || query.endsWith("-" + page.key))
                val play = next?.optJSONObject("props")?.optJSONObject("initialState")?.optJSONObject("play")
                val selected = play?.optJSONObject("curVideoInfo")
                val alternate = play?.optJSONObject("videoInfo")
                for ((prefix, info) in listOf("current" to selected, "copy" to alternate)) {
                    flag("$prefix-id", info.socialValue("qipuIdStr") == page.key)
                    flag("$prefix-url", same(info.socialValue("locUrl")))
                    flag("$prefix-name", info.socialValue("name").isNotBlank())
                    flag("$prefix-date", info.socialValue("isoUploadDate").isNotBlank())
                    flag("$prefix-poster", page.regionPoster(info.socialValue("schemaVideoImage")) != null)
                    flag("$prefix-duration", info.socialSeconds("isoDuration") > 0)
                }
                flag("twins", listOf("name", "vid", "tvId", "isoDuration").all {
                    selected.socialValue(it) == alternate.socialValue(it)
                })
                val ld = doc.declaredVideos()
                tally("schema", ld.size)
                flag("same-schema", ld.all { it.identity(page.key, ::same, pageOnly = true) != false })
                val image = ld.firstOrNull()?.video?.let {
                    it.optJSONArray("thumbnailUrl")?.optString(0) ?: it.socialValue("thumbnailUrl")
                }.orEmpty()
                flag("schema-poster", page.regionPoster(image) != null)
                flag("raw-card", page.internationalPlayer(doc, true) != null)
            } catch (_: ProtectedMedia) { tally("denied", 1) }
            catch (e: NativeHttpError) { tally("http", e.status) }
            catch (_: IOException) { tally("io", 1) }
        }
    }
}
