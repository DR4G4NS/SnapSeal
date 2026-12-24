package org.snapseal.nativeapp

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class NativeInternationalTest {
    private val youku = "https://www.youku.tv/v/v_show/id_XNjM2NjY1MDM5Mg%3D%3D.html"
    private val iq = "https://www.iq.com/short/the-earth-4-elements-2b93ub90lsk"
    private val tudou = "https://play.tudou.com/v_show/id_XNTIwNDY0MjkwOA%3D%3D.html"

    private fun document(url: String, logo: String, reference: String = url): String =
        """<title>Example Film</title><link rel="canonical" href="$url">
           <script type="application/ld+json">{"@context":"https://schema.org","@graph":[
           {"@type":"VideoObject","name":"Example Film","thumbnailUrl":["https://$logo/demo.jpg"],
            "url":"$reference","uploadDate":"2025-01-01"}]}</script>"""

    @Test fun publicPlayerKeepsTheRegionalLinkIncludingEncodedPadding() {
        val article = embedArticle(youku)!!
        assertEquals("XNjM2NjY1MDM5Mg==", article.key)
        assertEquals(youku, playerPublication(youku)!!.url)
        assertTrue(article.accepts(youku.replace("%3D", "=")))
        assertFalse(article.accepts(youku.replace("www.youku.tv/v/", "v.youku.com/")))
        assertEquals("2b93ub90lsk", playerPublication(iq)!!.key)
        assertTrue(embedArticle(iq)!!.accepts(iq.replace("/short/", "/play/") + "?lang=es_mx"))
        assertEquals(tudou, playerPublication(tudou + "?showid=dfada0047cd146c1b66a")!!.url)
        for (url in listOf("https://www.iq.com/", "https://www.iq.com/play/film", iq + "?token=x",
            iq + "?vid=other", iq + "#next", iq.replace("www.", "x."), youku.replace("%3D", "%253D"),
            youku.replace("%3D", "%2F"), youku.replace("/id_", "/redirect/"), youku + "?private=1",
            "https://www.youku.tv/browse", tudou + "?showid=a&showid=b")) {
            assertNull(url, playerPublication(url))
        }
    }

    @Test fun aCanonicalCardOffersOnlyTheSameOfficialPage() = runBlocking {
        for ((url, body) in listOf(youku to document(youku, "m.ykimg.com"),
            iq to document(iq, "pic9.iqiyipic.com", iq.replace("/short/", "/play/") + "?lang=en_us"))) {
            val item = checkNotNull(NativeEmbed.inspect(url, body))
            assertEquals(url, item.officialPlayer)
            var offered = emptyList<String>()
            val response = NativeEmbed.resolve(item, false, { offered = it }) { _, _ ->
                error("No se debe abrir otro proveedor")
            }
            assertNull(response)
            assertEquals(listOf(url), offered)
            assertNull(NativeEmbed.inspect(url, body.replace("canonical", "alternate")))
            assertNull(NativeEmbed.inspect(url, body.replace(".com/demo.jpg", ".com.example/demo.jpg")))
            assertThrows(ProtectedMedia::class.java) {
                NativeEmbed.inspect(url, body.replace("\"name\":", "\"isAccessibleForFree\":false,\"name\":"))
            }
        }
        val changed = iq.replace("2b93ub90lsk", "2b93ub90yyy")
        assertNull(NativeEmbed.inspect(iq, document(changed, "pic9.iqiyipic.com")))
        assertNull(NativeEmbed.inspect(iq, document(iq, "pic9.iqiyipic.com", changed)))
    }

    @Test fun onlyADeclaredMediaFileCanCreateAFormat() {
        val html = document(youku, "m.ykimg.com") +
            """<video><source src="https://media.youku.tv/sample.mp4" label="720p" type="video/mp4"></video>"""
        val file = NativeEmbed.inspect(youku, html)!!.direct!!.getJSONArray("formats").getJSONObject(0)
        assertEquals("https://media.youku.tv/sample.mp4", file.getString("url"))
        assertEquals(720, file.getInt("height"))
        assertNull(NativeEmbed.inspect(youku, html.replace("media.youku.tv", "media.youku.tv.example"))!!.direct)
        assertThrows(ProtectedMedia::class.java) {
            NativeEmbed.inspect(youku, html.replace("<video>", "<video controlslist='nodownload'>"))
        }
    }
}
