package org.snapseal.nativeapp

import org.junit.Assert.*
import org.junit.Test

class SpotlightTest {
    private val post = "ABCDEFGH1234"
    private val page = "https://www.snapchat.com/spotlight/$post"
    private val mp4 = "https://cf-st.sc-cdn.net/d/asset?mo=1&uc=2"
    private val html = """
        <link rel="canonical" href="https://www.snapchat.com/@user/spotlight/$post">
        <meta property="og:url" content="$page">
        <meta property="og:video:secure_url" content="${mp4.replace("&", "&amp;")}">
        <meta property="og:video:type" content="video/mp4">
        <meta property="og:video:height" content="960">
        <meta property="og:title" content="A video on Snapchat">
        <video src="https://example.com/next.mp4"></video>
        <video src="$mp4"></video>
    """.trimIndent()

    @Test fun matchesOnlyTheDeclaredMovieAndStoresAStablePostKey() {
        val result = PageMedia.parse(html, page).single()
        assertEquals("spotlight-$post", result.key)
        assertEquals(mp4, result.url)
        assertEquals(960, result.height)
        assertEquals("A video on Snapchat", result.title)
        assertEquals(post, Spotlight.id("https://snapchat.com/@artist/spotlight/$post/"))
        assertNull(Spotlight.id("https://snapchat.com.example/spotlight/$post"))
        assertNull(Spotlight.id("$page?token=ABC"))
    }

    @Test fun refusesAMismatchedCanonicalUrlHiddenOrUnrelatedVideo() {
        for (bad in listOf(
            html.replace("@user/spotlight/$post", "@user/spotlight/0123456789ABC"),
            html.replace("cf-st.sc-cdn.net", "example.org"),
            html.replace("video/mp4", "text/html"),
            html.replace("<video", "<video hidden"),
            html.replace(mp4, "https://example.org/other.mp4")
        )) assertTrue(PageMedia.parse(bad, page).isEmpty())
        for (denied in listOf(
            html.replace("<video", "<video controlslist='nodownload'"),
            html + "<input type=password>"
        )) assertThrows(ProtectedMedia::class.java) { PageMedia.parse(denied, page) }
    }
}
