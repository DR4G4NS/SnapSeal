package org.snapseal.nativeapp

import org.junit.Assert.*
import org.junit.Test

class XAddressTest {
    private val post = "https://x.com/Sample/status/1234567890123456789"
    @Test fun sharingThePostKeepsItsSlotButDropsTheShareParams() {
        for (suffix in listOf("", "/video", "/video/1", "/video/4", "/photo/2")) {
            val page = "$post$suffix"
            for (base in listOf("x.com", "twitter.com", "mobile.twitter.com", "www.x.com")) {
                val shared = page.replace("x.com", base) + "?s=46&t=not-a-session_1"
                assertEquals(page, cleanXShare(shared))
                assertEquals(page, screenAsset(shared))
                assertTrue(screenPageAllowed(shared))
                assertEquals(page, rememberedUrl(shared))
                assertEquals(page, socialPost(shared)?.url)
                assertEquals(page, inspectionAddress(shared))
                assertFalse(shareablePage(shared))
            }
        }
        assertEquals("https://x.com/i/web/status/12345/video/1",
            cleanXShare("https://x.com/i/web/status/12345/video/1?s=20"))
        assertEquals(1, xPermalink("$post/video/1?s=20")?.slot)
        assertTrue(xPermalink("$post/photo/1?s=20")!!.photo)
    }

    @Test fun aNumberedVideoAndAPlainShareIdentifyTheSameInspectionOnlyAtThatSlot() {
        for (number in 1..4) {
            val page = "$post/video/$number"
            val shared = inspectionAddress("$page?s=20")
            assertEquals(number, inspectionIndex(shared, 0))
            assertEquals(number, inspectionIndex(page, number))
            assertEquals(5 - number, inspectionIndex(page, 5 - number))
        }
        for (page in listOf(post, "$post/video", "$post/photo/1", "$post/video/5",
            "$post/video/1?token=hidden", "$post/video/1#secret",
            "https://video.example.org/Author/status/1234/video/2", "https://www.tiktok.com/@name/video/3")) {
            assertEquals(page, 0, inspectionIndex(page, 0))
            assertEquals(page, 2, inspectionIndex(page, 2))
        }
    }

    @Test fun sharingDoesNotOpenOtherPathsCredentialsOrUntrustedDomains() {
        for (bad in listOf("$post?s=a", "$post?s=20&s=21", "$post?s=20#session=abc", "$post?s=20&token=demo",
            "$post?s=20&%74oken=demo", "$post?%73=20&key=abc", "$post?s=1&sessionid=other",
            "$post/video/5?s=20", "$post/analytics?s=1", "https://x.com/messages/status/12345?s=20",
            "https://x.com/login/status/123?s=20", "https://x.com/home?s=20",
            "https://example.org/other/status/123456?s=20", "https://user@x.com/post/status/1234?s=20",
            "https://other.x.com/post/status/1234?s=20", "https://x.com:8888/post/status/1234?s=20")) {
            assertNull(bad, xPermalink(bad))
            assertNull(bad, screenAsset(bad))
            assertEquals(bad, bad, cleanXShare(bad))
        }
    }

    @Test fun nonTrackingUrlsRetainTheirOwnAddress() {
        val normal = post.replace("x.com", "twitter.com")
        assertEquals(normal, screenAsset(normal))
        assertEquals(normal, inspectionAddress(normal))
        assertTrue(xPage(normal))
        assertFalse(xPage("https://notx.com/status/1234"))
        assertFalse(xPage("https://x.com.example.org/"))
    }
}
