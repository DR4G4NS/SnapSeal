package org.snapseal.nativeapp

import java.net.URI
import org.junit.Assert.*
import org.junit.Test

class PostPicturesTest {
    private val instagram = "https://www.instagram.com/p/Film_10/"
    private val firstPicture = "https://img.cdninstagram.com/public/the-photo.jpg"
    private val secondPicture = "https://gallery.fbcdn.net/photo.png"
    private val video = """{"media_type":2,"image_versions2":{"candidates":[{"url":"https://cover.fbcdn.net/video.jpg"}]},
             "video_versions":[{"url":"https://media.fbcdn.net/source.mp4","height":720}]}"""
    private val picture = """{"media_type":1,"image_versions2":{"candidates":[
         {"width":600,"url":"https://img.cdninstagram.com/small.jpg"},
         {"width":2400,"url":"https://advert.example/large.jpg"},
         {"width":1280,"url":"$firstPicture"}]}}"""
    private val album = """{"code":"Film_10","user":{"username":"camara"},"caption":{"text":"Cortometraje"},
        "carousel_media":[$video,$picture,null,{"media_type":1,"display_url":"$secondPicture"}]}"""
    private fun parse(page: String, raw: String): Media? {
        val pictures = PostPictures()
        val html = """<script type="application/json">$raw</script>"""
        val result = NativeSocial.parse(page, html, pictures)
        return pictures.attach(result?.let { Metadata.post(it, page, true) })
    }

    @Test fun mixedCarouselSharesOnePageAndPreservesTheOriginalSlotNumbers() {
        val result = checkNotNull(parse(instagram, album))
        assertEquals(1, result.clip.itemIndex)
        assertTrue(result.formats.any { it.label.startsWith("720p") })
        assertEquals(listOf(2, 4), result.photos.map { it.itemIndex })
        assertEquals(listOf(firstPicture, secondPicture), result.photos.map { it.cover })
        assertEquals("Cortometraje - 4", result.photos[1].pictureName(1, 2))
        assertTrue(result.photos.all { it.pictureLink == instagram && it.author == "camara" })
        assertTrue(result.nativeStreams.values.none { it.source.url.endsWith(".jpg") })
    }

    @Test fun photoOnlyGraphPrefersTheLargestAllowedImageAndIgnoresRelatedPosts() {
        val body = """{"recommendations":[$album],"shortcode":"Film_10","edge_sidecar_to_children":{"edges":[
            {"node":{"__typename":"GraphImage","display_resources":[
            {"config_width":1080,"src":"$firstPicture"},{"config_width":480,"src":"$secondPicture"}]}},
            {"node":{"is_video":false,"display_url":"$firstPicture"}}]}}"""
        val result = checkNotNull(parse(instagram, body))
        assertTrue(result.formats.isEmpty())
        assertTrue(result.streams.isEmpty())
        assertEquals(firstPicture, result.photos.single().cover)
        assertEquals(instagram, result.photos.single().url)
        assertNull(parse(instagram, """{"shortcode":"Film_10","thumbnail_src":"$firstPicture"}"""))
        assertNull(parse(instagram, album.replace("Film_10", "Other_1")))
    }

    @Test fun privatePostsBlockedItemsAndNonImagesCannotBecomeDownloads() {
        for (raw in listOf(album.replace("\"camara\"", "\"camara\",\"is_private\":true"),
            album.replace("\"width\":600", "\"width\":600,\"downloadAllowed\":false"),
            album.replace("\"media_type\":1", "\"media_type\":1,\"is_private\":true"))) {
            assertThrows(ProtectedMedia::class.java) { parse(instagram, raw) }
        }
        for (image in listOf("https://img.cdninstagram.com/film.mp4", "https://img.cdninstagram.com/photo.zip",
                "https://img.cdninstagram.com/file.apk", "https://img.cdninstagram.com/private/file.jpg",
                "$firstPicture?token=not-public", "https://foreign.example/img.jpeg")) {
            assertNull(parse(instagram, """{"code":"Film_10","media_type":1,"display_url":"$image"}"""))
        }
    }

    @Test fun threadsAcceptsOnlyTheRightAccountAndReusesItsCarouselWithoutASecondLookup() {
        val page = "https://www.threads.net/@camara/post/Film_10"
        val script = """<script type="application/json">{"require":[[$album]]}</script>"""
        val images = PostPictures()
        val files = PageMedia.parse(script, page, images)
        val result = checkNotNull(images.attach(ThreadMedia.carousel(files, page, 0, true)))
        assertEquals(listOf(2, 4), result.photos.map { it.itemIndex })
        assertEquals(firstPicture, result.photos.first().cover)
        assertEquals(1, result.clip.itemIndex)
        assertEquals("threads-0", result.clip.pageSource)
        val expected = URI(page.replace("threads.net", "threads.com"))
        assertTrue(ThreadMedia.samePost(URI(page), expected))
        assertFalse(ThreadMedia.samePost(URI(page.replace("camara", "otro")), expected))
        val wrong = PostPictures()
        assertTrue(PageMedia.parse(script, page.replace("camara", "otro"), wrong).isEmpty())
        assertFalse(wrong.hasImages)
        assertThrows(ProtectedMedia::class.java) {
            PageMedia.parse(script.replace("\"camara\"", "\"camara\",\"is_private\":true"), page, PostPictures())
        }
    }

    @Test fun tiktokUsesTheActualPhotoArrayAndNeverDownloadsSlideThumbnails() {
        val link = "https://www.tiktok.com/@album/photo/7654321"
        val raw = """{"itemStruct":{"id":"7654321","author":{"uniqueId":"album"},"desc":"Viaje",
            "imagePost":{"images":[{"imageURL":{"urlList":["https://bad.example/image.jpeg",
            "https://p.tiktokcdn.com/a.jpeg"]},"thumbnail":{"urlList":["https://p.tiktokcdn.com/small.jpeg"]}},
            {"imageURL":{"urlList":["https://p.tiktokcdn.com/b.webp"]}}]}}}"""
        val result = checkNotNull(parse(link, raw))
        assertEquals(listOf("a.jpeg", "b.webp"), result.photos.map { it.cover.substringAfterLast('/') })
        assertTrue(result.formats.isEmpty())
        assertNull(parse(link, raw.replace("7654321", "7654322")))
        assertThrows(ProtectedMedia::class.java) { parse(link, raw.replace("\"images\"", "\"allowDownload\":false,\"images\"")) }
    }

    @Test fun anExplicitXPhotoOrVideoSlotCannotReturnANeighbour() {
        val link = "https://x.com/album/status/7654321"
        val raw = """{"id_str":"7654321","extended_entities":{"media":[
            {"type":"photo","media_url_https":"https://pbs.twimg.com/media/album1.jpg"},
            {"type":"video","media_url_https":"https://pbs.twimg.com/media/poster.jpg","video_info":{"variants":[
                {"content_type":"video/mp4","url":"https://video.twimg.com/clip/video.mp4"}]}},
            {"type":"photo","media_url_https":"https://pbs.twimg.com/media/album2.jpg"}]}}"""
        val mixed = checkNotNull(parse(link, raw))
        assertEquals(2, mixed.clip.itemIndex)
        assertEquals(listOf(1, 3), mixed.photos.map { it.itemIndex })
        val single = checkNotNull(parse("$link/photo/3", raw))
        assertEquals(3, single.photos.single().itemIndex)
        assertTrue(single.formats.isEmpty())
        assertNull(parse("$link/photo/2", raw))
        assertNull(parse("$link/video/1", raw))
        assertTrue(checkNotNull(parse("$link/video/2", raw)).photos.isEmpty())
        assertNull(parse("$link/photo/3", raw.replace("/media/", "/profile_images/")))
    }

    @Test fun pinterestPreservesOnlyOriginalCarouselImages() {
        val raw = """{"initialReduxState":{"pins":{"7654321":{"id":"7654321","title":"Paisajes",
            "carousel_data":{"carousel_slots":[{"images":{"orig":{"url":"https://i.pinimg.com/a.jpg"}}},
            {"is_video":true,"images":{"orig":{"url":"https://i.pinimg.com/thumbnail.jpg"}}},
            {"images":{"orig":{"url":"https://i.pinimg.com/c.jpg"}}}]}}}}}"""
        val data = checkNotNull(parse("https://www.pinterest.com/pin/7654321/", raw))
        assertEquals(listOf(1, 3), data.photos.map { it.itemIndex })
        assertEquals("Paisajes", data.photos.first().title)
    }

    @Test fun kwaiAndSnackUseOnlyGalleryPicturesFromTheRequestedRecord() {
        val raw = """{"photoId":"7654321","caption":"Viaje","coverUrl":"https://img.kwai.net/cover.jpg",
            "galleryInfo":{"galleryPictures":[{"pictureCdnUrls":[{"url":"https://img.kwai.net/one.webp"}]},
            {"pictureCdnUrls":["https://img.kwai.net/two.jpg"]}]}}"""
        for (service in listOf("kwai", "snackvideo")) {
            val data = checkNotNull(parse("https://www.$service.com/@album/video/7654321", raw))
            assertEquals(listOf("one.webp", "two.jpg"), data.photos.map { it.cover.substringAfterLast('/') })
        }
    }
}
