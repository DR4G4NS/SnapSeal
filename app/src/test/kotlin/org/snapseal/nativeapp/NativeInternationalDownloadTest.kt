package org.snapseal.nativeapp

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class NativeInternationalDownloadTest {
    private val regional = "https://play.tudou.com/v_show/id_Tutorial123==.html"
    private val vidio = "https://www.vidio.com/watch/123456-forest"
    private val article = "https://www.bola.com/video/865432/example"

    private fun document(url: String, controls: String) = """<title>Forest</title>
        <link rel="canonical" href="$url"><main data-video-id="${embedArticle(url)!!.key}">$controls</main>"""
    private fun file(url: String) = "https://media.${embedArticle(url)!!.domain}/videos/forest.mp4"
    private fun link(url: String) = """<a href="${file(url)}" type="video/mp4" download data-quality="720p">HD</a>"""
    private fun button(url: String) = """<button type="button" data-download-url="${file(url)}"
        data-download-enabled=true data-type="video/mp4" data-quality="480p">SD</button>"""

    @Test fun aNamedPublicationCanOfferAPublicDownloadWithoutAnInlinePlayer() = runBlocking {
        for (site in listOf(regional, vidio)) {
            val small = file(site).replace("forest","small")
            val controls = link(site) + button(site).replace(file(site), small) + link(site)
            val doc = checkNotNull(NativeEmbed.inspect(site, document(site, controls)))
            val data = checkNotNull(NativeEmbed.resolve(doc, false, { error("Unexpected player") }) { _, _ ->
                error("Do not request additional pages")
            })
            val rows = data.getJSONArray("formats").items()
            assertEquals(listOf(file(site), small), rows.map { it.text("url") })
            assertEquals(listOf(720,480), rows.map { it.getInt("height") })
            assertEquals(2, rows.map { it.text("format_id") }.distinct().size)
            assertNotNull(data.manualEmbedId())
        }
    }

    @Test fun articleDelegationRetainsTheIdentityOfTheVidioDownload() = runBlocking {
        val outer = checkNotNull(NativeEmbed.inspect(article, """<iframe src="$vidio"></iframe>"""))
        val inner = checkNotNull(NativeEmbed.inspect(vidio, document(vidio, link(vidio))))
        val data = checkNotNull(NativeEmbed.resolve(outer, false) { target, _ ->
            assertEquals(vidio, target.url)
            NativeEmbedVidio.reply(inner)
        })
        assertEquals(article, data.text("webpage_url"))
        assertEquals(inner.direct?.manualEmbedId(), data.manualEmbedId())
        assertEquals(file(vidio), data.getJSONArray("formats").getJSONObject(0).text("url"))
    }

    @Test fun incompleteButtonsOrUnrelatedAndImplicitOwnersCannotDesignateFiles() {
        for (site in listOf(regional, vidio)) {
            val action = link(site)
            val id = embedArticle(site)!!.key
            val html = document(site, action)
            for (body in listOf(html.replace("data-video-id","data-test-id"),
                    html.replace("""data-video-id="$id"""","""data-video-id="Other""""),
                    document(site, """<section data-video-id="Other"><span data-video-id="$id">$action</span></section>"""),
                    document(site, """<section data-live=true>$action</section>"""),
                    document(site, """<div class="recommended">$action</div>"""),
                    document(site, "<form>$action</form>"), document(site, "<aside>$action</aside>"),
                    document(site, button(site).replace("data-download-enabled","data-enabled")),
                    document(site, button(site).replace("<button","<button onclick='return false'")),
                    html.replace(" download ", " "), html.replace("video/mp4","image/jpeg"),
                    html.replace("<a href", """<a data-download-url="/videos/other.mp4" href"""))) {
                assertNull(body, NativeEmbed.inspect(site, body)?.direct)
            }
        }
    }

    @Test fun controlsMustPointToDirectPublicFilesOfThePublisher() {
        for (site in listOf(regional, vidio)) {
            val asset = file(site)
            val html = document(site, link(site))
            for (candidate in listOf(asset.replace("media.", "api."), asset.replace("media.", "accounts."),
                    asset.replace("videos","api"), asset.replace("videos","%2E%2E"),
                    asset.replace("videos","videos/../api"), "../videos/forest.mp4",
                    asset.replace("https:", "http:"), asset.replace(".com/",".com.example/"),
                    "https://other.example.org/videos/forest.mp4", "$asset?token=sample",
                    "$asset?redirect=another", "$asset#fragment", asset.replace("forest","ad"),
                    asset.replace("videos","hidden%2Fvideos"), asset.replace(".mp4",".html"))) {
                assertNull(candidate, NativeEmbed.inspect(site, html.replace(asset, candidate))?.direct)
            }
        }
    }

    @Test fun aDisabledOrRestrictedControlStopsVisiblePlaybackAsWell() {
        for (site in listOf(regional, vidio)) {
            val html = document(site, button(site) + """<video src="${file(site)}"></video>""")
            for (attribute in listOf("disabled", "aria-disabled=true", "data-login-required=true",
                    "data-drm=true", "data-private=true", "data-requires-subscription=true")) {
                assertThrows(attribute, ProtectedMedia::class.java) {
                    NativeEmbed.inspect(site, html.replace("<button","<button $attribute"))
                }
            }
        }
    }

    @Test fun conflictingSourceAttributesCannotReplaceTheFixedPublication() {
        for (site in listOf(regional, vidio)) {
            val movie = file(site)
            val html = document(site, """<video src="$movie" data-src="$movie"></video>""")
            assertNotNull(NativeEmbed.inspect(site, html)?.direct)
            assertNull(NativeEmbed.inspect(site, html.replaceFirst("forest.mp4","other.mp4"))?.direct)
        }
    }
}
