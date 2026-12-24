package org.snapseal.nativeapp

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BrowserInternationalDeviceTest : BrowserPageHarness() {
    @Test fun aVideoInTheInternationalPlayerFollowsOnlyTheCurrentPublicArticle() {
        val iq = "https://www.iq.com/short/the-earth-4-elements-2b93ub90lsk"
        val youku = "https://www.youku.tv/v/v_show/id_XNjM2NjY1MDM5Mg%3D%3D.html"
        val tudou = "https://play.tudou.com/v_show/id_XNTIwNDY0MjkwOA%3D%3D.html"
        for ((url, expected) in listOf(youku to youku, iq to iq, tudou + "?showid=dfada0047cd146c1b66a" to tudou)) {
            fixture(url, video("blob:play")) {
                waitFor("Falta la acción para $url") { badge() != null }
                assertEquals(expected, scan().media.single().item.url)
                evaluate("""document.body.setAttribute('data-paywall','true');""")
                assertTrue(scan().blocked)
                waitFor("El acceso de pago dejó activa la selección") { badge(false) == null }
            }
        }
    }

    @Test fun metadataCanIdentifyTheYoukuArticleWithoutLoadingItsPosterOrMedia() {
        val page = "https://www.youku.tv/v/v_show/id_XNjM2NjY1MDM5Mg%3D%3D.html"
        val html = """<link rel="canonical" href="$page">
            <script type="application/ld+json">{"@graph":[{"@type":"VideoObject","name":"Prueba",
              "thumbnailUrl":"https://m.ykimg.com/cover.jpg","uploadDate":"2025-02-01"}]}</script>"""
        fixture(page, html) {
            waitFor("Una publicación identificada quedó sin acción") { badge() != null }
            assertEquals(page, scan().media.single().item.url)
            evaluate("""history.pushState({},'', '/v/v_show/id_XNTIwNDY0MjkwOA%3D%3D.html');""")
            waitFor("Una recomendación se quedó con los datos del vídeo anterior") { badge() == null }
            assertTrue(scan().media.isEmpty())
        }
    }
}
