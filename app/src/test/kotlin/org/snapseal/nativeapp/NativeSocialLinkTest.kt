package org.snapseal.nativeapp

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class NativeSocialLinkTest {
    private val pin = "https://pin.it/TEST_01"
    private val target = "https://www.pinterest.com/pin/7654321/"
    private val album = """<script type="application/json">{"initialReduxState":{"pins":{
        "7654321":{"id":"7654321","title":"Post","images":{"orig":{"url":"https://i.pinimg.com/one.jpg"}}}}}}
        </script>"""

    @Test fun readsTheRedirectResponseOnceForTheRequestedPublication(): Unit = runBlocking {
        var requests = 0
        val pictures = PostPictures()
        val result = NativeSocial.read(pin, false, pictures) { url, _, _, accept ->
            requests++
            assertEquals(pin, url)
            assertTrue(accept(url))
            assertTrue(accept(target))
            album
        }
        assertNull(result)
        assertEquals(1, requests)
        assertEquals(target, pictures.photos.single().url)
        assertEquals("https://i.pinimg.com/one.jpg", pictures.photos.single().cover)
    }

    @Test fun acceptsOnlyServiceControlledSharedPathsAndTheirCanonicalPublication() {
        for ((alias, page) in listOf(
            pin to target,
            "https://fb.watch/test0123/" to "https://m.facebook.com/watch/?v=987654",
            "https://www.facebook.com/share/r/test0123/" to "https://www.facebook.com/reel/987654/",
            "https://vm.tiktok.com/EXAMPLE/" to "https://www.tiktok.com/@sample/video/12345",
            "https://www.tiktok.com/t/EXAMPLE" to "https://www.tiktok.com/@sample/photo/12345",
            "https://www.instagram.com/share/reel/EXAMPLE/" to "https://www.instagram.com/reel/ABC_12/"
        )) {
            assertTrue(alias, NativeSocial.supports(alias))
            val route = SocialRedirect(alias, checkNotNull(socialAlias(alias)))
            assertTrue(route.check(alias))
            assertTrue(route.check(page))
            assertEquals(socialPost(page), route.publication())
        }
        for (url in listOf("https://fb.watch/", "https://pin.it.evil.example/EXAMPLE", "https://pin.it/login",
                "https://vm.tiktok.com/a/another", "https://pin.it/../EXAMPLE", "$pin?url=https://other.example/",
                "$pin?authorization=example", "https://fb.watch:8080/EXAMPLE", "https://pin.it/a%2Fb"))
            assertNull(url, socialAlias(url))
    }

    @Test fun refusesCrossSiteOrChangedIdentityAndDoesNotUseAnUnverifiedLandingPage(): Unit = runBlocking {
        for (unsafe in listOf("https://pinterest.com/", "https://other.example/pin/7654321",
                "https://www.facebook.com/reel/7654321", "https://pin.it/redirect?target=example",
                "http://www.pinterest.com/pin/7654321/", "https://www.pinterest.com/pin/7654321/?token=example")) {
            val route = SocialRedirect(pin, SocialSite.PINTEREST)
            route.check(pin)
            assertThrows(SocialLinkError::class.java) { route.check(unsafe) }
        }
        val route = SocialRedirect(pin, SocialSite.PINTEREST)
        assertTrue(route.check(pin))
        assertTrue(route.check(target))
        assertThrows(SocialLinkError::class.java) { route.check(target.replace("7654321", "1234567")) }
        assertThrows(ProtectedMedia::class.java) { route.check("https://www.pinterest.com/login/") }
        val pictures = PostPictures()
        val failure = runCatching {
            NativeSocial.read(pin, false, pictures) { url, _, _, accept -> accept(url); album }
        }.exceptionOrNull()
        assertTrue(failure is SocialLinkError)
        assertFalse(pictures.hasImages)
    }
}
