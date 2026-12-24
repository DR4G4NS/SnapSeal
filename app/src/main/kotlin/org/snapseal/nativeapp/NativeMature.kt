package org.snapseal.nativeapp

import java.net.URI
import org.json.JSONObject
import org.jsoup.Jsoup

/** These twelve public domains are separate from the historical addresses and short links.
 * Only an explicit selection opens a page. The directory itself performs no requests. */
internal object NativeMature {
    val homes = linkedMapOf(
        "Beeg" to "https://beeg.com/",
        "EPorner" to "https://www.eporner.com/",
        "Erome" to "https://www.erome.com/",
        "Pornhub" to "https://www.pornhub.com/",
        "Redtube" to "https://www.redtube.com/",
        "SpankBang" to "https://spankbang.com/",
        "Thumbzilla" to "https://www.thumbzilla.com/",
        "Tube8" to "https://www.tube8.com/",
        "XHamster" to "https://xhamster.com/",
        "XNXX" to "https://www.xnxx.com/",
        "XVideos" to "https://www.xvideos.com/",
        "YouPorn" to "https://www.youporn.com/"
    )
    private val byHost = homes.entries.associate { URI(it.value).host.removePrefix("www.") to it.key }
    fun name(host: String): String? = byHost.entries.firstOrNull {
        host.equals(it.key, true) || host.endsWith("." + it.key, true)
    }?.value

    suspend fun extract(url: String): JSONObject? {
        val post = maturePost(url) ?: return null
        val html = NativeWeb.text(url, headers = mapOf("Accept" to "text/html,application/xhtml+xml"),
            allow = post::accepts)
        return parse(url, html)
    }

    /** Static HTML only. This entry point also serves the independent, offline test fixtures. */
    fun parse(url: String, html: String): JSONObject? {
        val post = maturePost(url) ?: return null
        if (html.length !in 1..4_000_000 || '<' !in html) return null
        val doc = Jsoup.parse(html, url)
        checkMatureAccess(doc, html)
        return MatureDocument(post, doc).read()
    }
}
