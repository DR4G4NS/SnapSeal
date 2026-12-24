package org.snapseal.nativeapp

import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Synthetic HTML for the two renderings of the same public pin. No network or WebView. */
class NativeSocialPinterestTest {
    private val page = "https://www.pinterest.com/pin/56789/"
    private val alias = "https://pin.it/Public_Example"
    private val cdn = "https://v1.pinimg.com/example"
    private val registration = "window.__PWS_RELAY_REGISTER_COMPLETED_REQUEST__"
    private fun source(name: String, revision: String) = """
        {"url":"$cdn/$name?rev=$revision","width":1080,"height":1920,"duration":57700}""".trimIndent()
    private fun classic(revision: String) = """
        <script type="application/json">{"initialReduxState":{"pins":{"56789":{
          "id":"56789","title":"Ejemplo","is_video":false,"videos":{"video_list":{
          "V_720P":${source("file.mp4", revision)},
          "V_HLSV3_MOBILE":${source("master.m3u8", revision)},
          "V_HLSV4":${source("master.m3u8", revision)}}}
        }}}}</script>""".trimIndent()

    private fun compact(revision: String) = """
        <script type="text/javascript">$registration("%7Bfixture%7D", {"data":{"v3GetPinQueryv2":{"data":{
          "__typename":"Pin","entityId":"56789","id":"opaque","gridTitle":"Ejemplo","isVideo":false,
          "isViewerRestricted":false,"isHidden":false,"videoStatus":null,
          "pinner":{"fullName":"Editor"},"images_orig":{"url":"https://i.pinimg.com/example/cover.jpg"},
          "videos":{"videoList":{"__typename":"VideoList",
             "vHLSV4":${source("master.m3u8", revision)},
             "v720P":${source("file.mp4", revision)}
          }}
        }}}});</script>""".trimIndent()

    private fun html(body: String, url: String = page) = """
        <head><link rel="canonical" href="$url"><meta property="og:url" content="$url"></head>
        <body>$body</body>""".trimIndent()

    private fun detail(revision: String, mobile: Boolean): String {
        val card = compact(revision).replace("\"videos\":{",
            """"videos":{"id":"video-object","entityId":"24680","duration":57700,""")
        if (!mobile) return card
        val mirror = source("master.m3u8", revision).replace(",\"duration\":57700", "")
        return card.replace("\"vHLSV4\":", """"vHLSV3MOBILE":$mirror,"vHLSV4":""")
    }

    private suspend fun resolve(
        input: String, body: String, key: String = "", destination: String = page
    ): Media? {
        var pages = 0
        val doc = NativeSocial.read(input, false, null) { url, _, _, accept ->
            pages++
            assertTrue(accept(url))
            if (url == alias) assertTrue(accept(destination))
            html(body, destination)
        } ?: return null
        assertEquals(1, pages)
        val route = socialSelection(input, doc, key) ?: return null
        var manifests = 0
        val reader = NativeManifests { source ->
            manifests++
            assertTrue(source.url.startsWith("$cdn/master.m3u8?"))
            val revision = source.url.substringAfter("rev=")
            val data = """
                #EXTM3U
                #EXT-X-STREAM-INF:BANDWIDTH=350000,RESOLUTION=240x424,CODECS="avc1.4d401f,mp4a.40.2"
                low.m3u8?rev=$revision
                #EXT-X-STREAM-INF:BANDWIDTH=1200000,RESOLUTION=720x1280,CODECS="avc1.4d401f,mp4a.40.2"
                high.m3u8?rev=$revision
            """.trimIndent()
            parseNativeHls(data, source.url).formats(source.headers)
        }
        val media = NativeResolver(true, false, manifests = reader).normalize(input, doc, route, 0)
        assertEquals(1, manifests)
        return media
    }

    @Test fun publicLiteralHasTheSameFormatIdentitiesAndNoFalsePoster() {
        val before = checkNotNull(NativeSocial.parse(page, html(classic("a"))))
        val images = PostPictures()
        val after = checkNotNull(NativeSocial.parse(page, html(compact("b")), images))
        assertFalse(images.hasImages)
        assertEquals(57, after.getInt("duration"))
        assertEquals("Ejemplo", after.text("title"))
        assertEquals("Editor", after.text("uploader"))
        assertEquals("https://i.pinimg.com/example/cover.jpg", after.text("thumbnail"))
        fun formats(data: JSONObject) = data.getJSONArray("formats").items()
        val old = formats(before)
        val refreshed = formats(after)
        assertEquals(2, refreshed.size)
        // Two classic HLS labels point to one master. Expanded stream IDs are checked below.
        assertEquals(old.single { it.text("protocol") == "https" }.text("format_id"),
            refreshed.single { it.text("protocol") == "https" }.text("format_id"))
        assertEquals(setOf("https", "m3u8_native"), refreshed.map { it.text("protocol") }.toSet())
        assertTrue(refreshed.all { it.optInt("height") == 1920 && it.optInt("width") == 1080 })
    }

    @Test fun aPausedHlsOrDirectChoiceSurvivesEitherTemplateOrderAndRenewedQuery() = runBlocking {
        for (input in listOf(page, alias)) for ((before, after) in listOf(
                classic("a") to compact("b"), compact("a") to classic("b"))) {
            val original = checkNotNull(resolve(input, before))
            val renewed = checkNotNull(resolve(input, after, original.clip.pageSource))
            assertEquals(original.nativeStreams.keys, renewed.nativeStreams.keys)
            assertEquals(57, renewed.clip.seconds)
            assertEquals(original.clip.pageSource, renewed.clip.pageSource)
            val plans = (original.formats + original.additional).filterNot { it.audio }.mapNotNull {
                original.nativePlan(it, true)
            }
            assertTrue(plans.any { it.primary.direct })
            assertTrue(plans.any { it.primary.hls })
            for (plan in plans) {
                val transfer = Transfer(UUID.randomUUID().toString(), "Sample", input, plan.format)
                val saved = Transfer.decode(transfer.encode()).format
                val resumed = checkNotNull(renewed.nativePlan(saved, true))
                assertEquals(plan.primary.id, resumed.primary.id)
                assertEquals(plan.primary.height, resumed.primary.height)
                assertEquals(plan.primary.source.url.replace("rev=a", "rev=b"), resumed.primary.source.url)
            }
        }
    }

    @Test fun anotherPinCannotTakeOverEvenWhenTheFilesAndQualitiesAreIdentical() = runBlocking {
        val original = checkNotNull(resolve(alias, classic("a")))
        val other = page.replace("56789", "99999")
        val changed = compact("b").replace("56789", "99999")
        assertNull(resolve(alias, changed, original.clip.pageSource, other))
        assertNull(NativeSocial.parse(page, html(changed)))
        assertNull(NativeSocial.parse(page, html(compact("b"), other)))
        assertNull(NativeSocial.parse(page, compact("b")))
        assertNull(NativeSocial.parse(page, html(compact("b").replace("\"Pin\"", "\"Board\""))))
        assertNull(NativeSocial.parse(page, html(compact("b").replace("opaque", "99999"))))
    }

    @Test fun twoCardsMayDeclareTheExactSamePinAndVideoWithAnExtraMobileAlias() = runBlocking {
        val original = checkNotNull(resolve(page, classic("a")))
        val summary = detail("b", false)
        val detailed = detail("b", true)
        val options = (original.formats + original.additional).filterNot { it.audio }
        for (html in listOf(detailed + summary, summary + detailed)) {
            val renewed = checkNotNull(resolve(page, html, original.clip.pageSource))
            assertEquals(57, renewed.clip.seconds)
            assertEquals(original.nativeStreams.keys, renewed.nativeStreams.keys)
            assertEquals(1, renewed.nativeStreams.values.count { it.direct })
            assertEquals(2, renewed.nativeStreams.values.count { it.hls })
            for (saved in options) {
                val plan = checkNotNull(renewed.nativePlan(saved, true))
                assertTrue(plan.primary.source.url.endsWith("rev=b"))
            }
        }
    }

    @Test fun aRepeatedCardMustAgreeOnIdentifiersFilesSizesAndDuration() {
        val first = detail("a", false)
        val other = detail("a", true)
        val preview = """<meta property="og:video" content="$cdn/preview.mp4">"""
        for (different in listOf(
            other.replace("video-object", "other-video"),
            other.replace("24680", "11111"),
            other.replace("opaque", "other-pin"),
            other.replace("file.mp4", "other.mp4"),
            other.replaceFirst("master.m3u8", "another.m3u8"),
            other.replaceFirst("rev=a", "rev=b"),
            other.replace("width\":1080", "width\":720"),
            other.replace("height\":1920", "height\":1280"),
            other.replace("57700", "57701"),
            compact("a")
        )) {
            assertNull(NativeSocial.parse(page, html(preview + first + different)))
            assertNull(NativeSocial.parse(page, html(preview + different + first)))
        }
    }

    @Test fun anUndatedMobileAliasUsesOnlyTheExactSameTimedMasterInItsOwnCard() {
        val summary = detail("a", false)
        val main = detail("a", true)
        val marker = """"duration":57700,"videoList""""
        val noParentDuration = main.replace(marker, """"videoList"""")
        assertNotEquals(main, noParentDuration)
        for (other in listOf(noParentDuration, main.replace(marker, """"duration":57,"videoList""""))) {
            assertEquals(2, checkNotNull(NativeSocial.parse(page, html(other + summary))).getJSONArray("formats").length())
            assertEquals(2, checkNotNull(NativeSocial.parse(page, html(summary + other))).getJSONArray("formats").length())
            assertNull(NativeSocial.parse(page, html(summary + other.replaceFirst("master.m3u8", "wrong.m3u8"))))
            assertNull(NativeSocial.parse(page, html(summary + other.replaceFirst("\"height\":1920", "\"height\":720"))))
            val different = other.replaceFirst("\"vHLSV3MOBILE\":{", "\"vHLSV3MOBILE\":{\"duration\":57800,")
            assertNull(NativeSocial.parse(page, html(summary + different)))
            val noMaster = other.replace("\"vHLSV4\"", "\"vHLSV5\"")
            assertNull(NativeSocial.parse(page, html(summary + noMaster)))
        }
    }

    @Test fun aDenialInEitherCardOrThePageResponseBlocksPlayback() {
        val first = detail("a", false)
        val other = detail("a", true)
        val error = """<script>$registration("56789",{"data":{"v3GetPinQueryv2":{"data":null}},
            "errors":[{"extensions":{"code":"FORBIDDEN"}}]});</script>"""
        for (denied in listOf(
            other.replace("\"isViewerRestricted\":false", "\"isViewerRestricted\":true"),
            other.replace("\"videoStatus\":null", "\"videoStatus\":\"ACCESS_DENIED\""),
            other.replaceFirst("\"width\":1080", "\"allowDownload\":false"),
            error
        )) {
            assertThrows(ProtectedMedia::class.java) { NativeSocial.parse(page, html(first + denied)) }
            assertThrows(ProtectedMedia::class.java) { NativeSocial.parse(page, html(denied + first)) }
        }
    }

    @Test fun neverExecutesScriptExpressionsOrReadsUnrelatedFields() {
        val body = compact("a")
        for (invalid in listOf(
            body.replace(registration, "other"),
            body.replace("%7Bfixture%7D", "invalid\\\"argument"),
            body.replace("\"%7Bfixture%7D\"", "someFunction()"),
            body.replace(");</script>", ",{});</script>"),
            body.replace(");</script>", ");other();</script>"),
            body.replace("v3GetPinQueryv2", "recommendations"),
            body.replace("videoList", "adMoreVideos"),
            body.replace("v1.pinimg.com", "v1.pinimg.com.invalid"),
            body.replace("?rev=a", "?access_token=test"),
            body.replace("<script ", "<script src=\"https://other.invalid/js\" "),
            body.replace("\"isHidden\":false", "\"carouselData\":{}")
        )) assertNull(NativeSocial.parse(page, html(invalid)))
    }

    @Test fun restrictionsAlsoApplyWhenAClassicPreviewComesFirst() {
        val body = compact("a")
        for (invalid in listOf(
            body.replace("\"isViewerRestricted\":false", "\"isViewerRestricted\":true"),
            body.replace("\"isViewerRestricted\":false", "\"isViewerRestricted\":1"),
            body.replace("\"isHidden\":false", "\"isHidden\":true"),
            body.replace("\"videoStatus\":null", "\"videoStatus\":\"private\""),
            body.replace("\"fullName\":\"Editor\"", "\"isPrivate\":true"),
            body.replace("\"width\":1080", "\"allowDownload\":false"),
            body.replace("\"videos\":{", "\"videos\":{\"drm\":true,")
        )) {
            assertThrows(ProtectedMedia::class.java) { NativeSocial.parse(page, html(invalid)) }
            assertThrows(ProtectedMedia::class.java) { NativeSocial.parse(page, html(classic("a") + invalid)) }
            assertThrows(ProtectedMedia::class.java) { NativeSocial.parse(page, classic("a") + invalid) }
        }
    }
}
