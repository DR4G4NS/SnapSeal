package org.snapseal.nativeapp

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Local documents, with the same ID repeated in the summary and the full publication. */
class NativeSocialRecordTest {
    private val instagram = "https://www.instagram.com/reel/Example_1/"
    private val facebook = "https://www.facebook.com/watch/?v=56789"
    private val tiktok = "https://www.tiktok.com/@example/video/56789"
    private val fbVideo = "https://media.fbcdn.net/sample.mp4"
    private val igVideo = "https://media.cdninstagram.com/sample.mp4"
    private val ttVideo = "https://media.tiktokcdn.com/sample.mp4"
    private fun script(data: String) = """<script type="application/json">$data</script>"""
    private fun page(url: String, body: String) = NativeSocial.parse(url,
        """<head><link rel="canonical" href="$url"></head><body>$body</body>""")
    private fun formats(item: JSONObject?) = checkNotNull(item).getJSONArray("formats").items()

    @Test fun facebookIgnoresEmptyDeliveryRecordsAndReadsBothPublishedLayersOfTheSamePost() {
        val placeholder = script("""{"id":"56789","videoDeliveryLegacyFields":{},"progressive_urls":[]}""")
        val actual = script("""{"video_id":"56789","progressive_urls":[],"playable_url_quality_hd":"$fbVideo",
            "videoDeliveryLegacyFields":{"progressive_urls":[{"progressive_url":"$fbVideo?sd","height":360}]}}""")
        val rows = formats(page(facebook, placeholder + actual))
        assertEquals(setOf(fbVideo, "$fbVideo?sd"), rows.map { it.text("url") }.toSet())
        assertEquals(360, rows.first { it.text("url").endsWith("?sd") }.getInt("height"))
        assertFalse(rows.first { it.text("url") == fbVideo }.has("height"))
        assertNull(page(facebook, placeholder + actual.replace("56789", "99999")))
        val restricted = placeholder.replace("{}", """{"allow_download":false}""")
        assertThrows(ProtectedMedia::class.java) { page(facebook, restricted + actual) }
        assertThrows(ProtectedMedia::class.java) { page(facebook, actual + restricted) }
    }

    @Test fun anInstagramSummaryCannotHideACarouselOrChangeItsAttachmentNumbers() {
        val summary = script("""{"shortcode":"Example_1","video_versions":[],"carousel_media":[],
            "edge_sidecar_to_children":{"edges":[]},"video_url":""}""")
        val clip = script("""{"code":"Example_1","video_url":"$igVideo?first"}""")
        val carousel = script("""{"shortcode":"Example_1","carousel_media":[
            {"media_type":1,"display_url":"https://media.cdninstagram.com/photo.jpg"},
            {"media_type":2,"video_url":"$igVideo?second"}]}""")
        assertEquals("$igVideo?first", formats(page(instagram, summary + clip)).single().text("url"))
        val item = checkNotNull(page(instagram, summary + clip + carousel))
        val attachment = item.getJSONArray("entries").items().single()
        assertEquals(2, attachment.getInt("playlist_index"))
        assertEquals("$igVideo?second", formats(attachment).single().text("url"))
        val unavailable = script("""{"shortcode":"Example_1","dash_info":{"is_private":true}}""")
        assertThrows(ProtectedMedia::class.java) { page(instagram, unavailable + clip) }
    }

    @Test fun tiktokSelectsOnePermittedMirrorPerDeclaredQualityAfterAnEmptySummary() {
        val summary = script("""{"itemStruct":{"id":"56789","video":{}}}""")
        val actual = script("""{"ItemModule":{"56789":{"id":"56789","video":{
            "playAddr":{"urlList":["$ttVideo?token=private","$ttVideo"]},
            "bitrateInfo":[{"qualityType":4,"codecType":"h264","bitrate":528000,
            "playAddr":{"width":1280,"height":720,"dataSize":194321,
            "urlList":["https://other.invalid/sample.mp4","$ttVideo","$ttVideo?mirror"]}}],
            "downloadAddr":{"UrlList":["$ttVideo?sd"]}}}}}""")
        val rows = formats(page(tiktok, summary + actual))
        assertEquals(listOf(ttVideo, "$ttVideo?sd"), rows.map { it.text("url") })
        assertEquals(720, rows.first().getInt("height"))
        assertEquals(528, rows.first().getInt("tbr"))
        assertEquals(194321L, rows.first().getLong("filesize"))
        assertEquals("h264", rows.first().text("vcodec"))
        assertNull(page(tiktok, summary + actual.replace("56789", "99999")))
        val blocked = actual.replace("\"width\":1280", "\"downloadAllowed\":false")
        assertThrows(ProtectedMedia::class.java) { page(tiktok, summary + blocked) }
    }

    @Test fun publicVideoElementsNeedAPostIdentifierAndARecognizedSource() {
        for ((url, identity, video) in listOf(
            Triple(facebook, """data-video-id="56789"""", fbVideo),
            Triple(instagram, """data-shortcode="Example_1"""", igVideo),
            Triple(tiktok, """data-item-id="56789"""", ttVideo)
        )) {
            val player = """<article $identity><video>
                <source type="video/mp4" src="$video" label="720p">
                <source type="video/mp4" src="https://other.invalid/wrong.mp4">
                <source type="video/mp4" src="$video?access_token=test">
                <source type="video/mp4" src="blob:sample"></video></article>"""
            val row = formats(page(url, player)).single()
            assertEquals(video, row.text("url"))
            assertEquals(720, row.getInt("height"))
            assertNull(NativeSocial.parse(url, player))
            assertNull(page(url, player.replace(identity, "")))
            assertNull(page(url, player.replace(identity, identity.replace("1", "2").replace("5", "4"))))
            assertNull(page(url, player + player))
            assertNull(page(url, """<div class="recommended">$player</div>"""))
            assertNull(page(url, """<div class="teaser">$player</div>"""))
            assertNull(page(url, """<div aria-hidden="true">$player</div>"""))
            for (barrier in listOf("""controlslist="nodownload"""", """data-allow-download="false"""", """data-drm="true""""))
                assertThrows(ProtectedMedia::class.java) { page(url, player.replace("<video>", "<video $barrier>")) }
        }
    }

    @Test fun liveUnavailableOrPhotoPostsNeverFallBackToAPreview() {
        fun preview(video: String) = """<meta property="og:video" content="$video">"""
        val live = script("""{"id":"56789","is_live_streaming":true}""")
        assertNull(page(facebook, live + preview(fbVideo) + script("""{"id":"56789","playable_url":"$fbVideo"}""")))
        val photo = script("""{"shortcode":"Example_1","is_video":false}""")
        assertNull(page(instagram, photo + preview(igVideo)))
        val photos = script("""{"itemStruct":{"id":"56789","imagePost":{"images":[]}}}""")
        assertNull(page(tiktok, photos + preview(ttVideo)))
        val unavailable = script("""{"__DEFAULT_SCOPE__":{"webapp.video-detail":{"statusCode":100,
            "statusMsg":"not available","itemId":"56789"}}}""")
        assertNull(page(tiktok, unavailable + preview(ttVideo)))
        assertThrows(ProtectedMedia::class.java) {
            page(tiktok, unavailable.replace("not available", "login required") + preview(ttVideo))
        }
    }

    @Test fun tiktokPageNoticesWithoutAnItemIdStillOverrideEarlierPreviewData() {
        val preview = script("""{"itemStruct":{"id":"56789","video":{"playAddr":"$ttVideo"}}}""") +
            """<meta property="og:video" content="$ttVideo">"""
        val unavailable = script("""{"__DEFAULT_SCOPE__":{"webapp.video-detail":{
            "statusCode":100,"statusMsg":"not available"}}}""")
        assertNotNull(page(tiktok, preview))
        assertNull(page(tiktok, preview + unavailable))
        for (notice in listOf(
            unavailable.replace("not available", "login required"),
            unavailable.replace("not available", "private video"),
            script("""{"__DEFAULT_SCOPE__":{"webapp.video-detail":{"downloadAllowed":false}}}""")
        )) {
            assertThrows(ProtectedMedia::class.java) { page(tiktok, preview + notice) }
            assertThrows(ProtectedMedia::class.java) { page(tiktok, notice + preview) }
        }
    }
}
