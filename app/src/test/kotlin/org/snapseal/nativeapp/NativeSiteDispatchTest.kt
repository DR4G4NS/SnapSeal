package org.snapseal.nativeapp

import java.net.URI
import org.junit.Assert.*
import org.junit.Test

/** Resolver routing only. None of the hosts below is opened. */
class NativeSiteDispatchTest {
    private val uuid = "21f2a3c4-a0c5-4f2b-ab43-cb727e3012d0"

    @Test fun noTimelineProfileOrSearchIsUsedAsAGenericArticle() {
        val routes = listOf(
            "x.com/home", "mobile.twitter.com/example", "X.COM/search?q=film",
            "instagram.com/explore", "www.tiktok.com/@sample", "m.facebook.com/watch/",
            "m.vk.com/videos", "ok.ru/feed", "pinterest.co.uk/search", "kwai.com/discover",
            "snackvideo.com/", "bsky.app/profile/sample.example", "www.threads.com/@example",
            "www.snapchat.com/spotlight", "www.youtube.com/feed/explore", "www.reddit.com/r/news",
            "artist.bandcamp.com/music", "www.palcomp3.com.br/busca", "soundcloud.com/artist/tracks",
            "www.mixcloud.com/discover", "www.4shared.com/account", "www.vidio.com/search",
            "www.bola.com/", "video.mthai.com/tag/demo", "funnyordie.com/category/demo"
        )
        for (route in routes) {
            val uri = URI("https://$route")
            assertTrue(route, NativeProviders.skipGeneric(uri))
            assertNull(route, NativeProviders.target(URI("https://${uri.host}/videos/watch/$uuid"), userLink = true))
        }
        for (host in SocialSite.entries.flatMap { it.origins } + manualArticleHosts) {
            assertTrue(host, NativeProviders.skipGeneric(URI("https://www.$host/search")))
        }
    }

    @Test fun aHistoricalNameCannotOpenANewOwnersFirstPlayer() {
        for (host in listOf("vine.co", "vine.com", "metacafe.com", "liveleak.com", "vid.me",
                "videos.sapo.pt", "musical.ly", "bit.ly", "goo.gl")) {
            val url = "https://$host/watch/123456"
            assertFalse(host, NativeEmbed.supports(url))
            assertTrue(host, NativeProviders.skipGeneric(URI(url)))
            assertNull(host, embedTarget(url))
        }
    }

    @Test fun explicitPostsAndIndependentHtmlPublishersKeepTheirOwnRoutes() {
        assertTrue(NativeSocial.supports("https://x.com/someone/status/1234567890123456789"))
        assertTrue(NativeEmbed.supports("https://www.4shared.com/video/Movie_01/Short.htm"))
        assertTrue(NativeMusic.supports("https://artist.bandcamp.com/track/open"))
        for (host in listOf("portfolio.example", "x.com.example", "myx.com", "blog.example.org",
                "www.icc-cricket.com", "www.metatube.com", "www.vevo.com")) {
            assertFalse(host, NativeProviders.skipGeneric(URI("https://$host/article")))
        }
        val custom = URI("https://public.example.org/videos/watch/$uuid")
        assertNull(NativeProviders.target(custom))
        assertEquals(EmbedService.PEER, NativeProviders.target(custom, userLink = true)?.service)
    }
}
