package org.snapseal.nativeapp

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** No network calls. These are the same variant, chooser and queue functions used by the app. */
class NativeWixTest {
    private val page = "https://www.vevo.com/"
    private val article = "https://www.bola.com/news/read/123456/story"
    private val resolver = NativeResolver(false, false)
    private val levels = listOf(2160, 1080, 720, 480, 360)

    private fun url(id: String, height: Int) = "https://video.wixstatic.com/video/$id/${height}p/mp4/file.mp4"

    private fun player(id: String, heights: List<Int> = levels, source: String = ""): String {
        val qualities = JSONArray()
        for (height in heights) qualities.put(JSONObject().put("quality", "${height}p")
            .put("url", "video/$id/${height}p/mp4/file.mp4"))
        val data = JSONObject().put("videoId", id).put("videoFormat", "mp4").put("qualities", qualities)
        return """<wix-video data-video-info='$data'><video aria-label="Film $id"$source></video></wix-video>"""
    }

    private suspend fun resolved(body: String, key: String = ""): Media? {
        val pages = PageMedia.parse(body, page)
        check(pages.all { it.wix.isNotEmpty() })
        return resolver.declaredPage(page, pages, key)
    }

    @Test fun playerAndDownloadMenuCanChooseEveryQualityOfOnePublication() = runBlocking {
        val media = requireNotNull(resolved(player("film_001", levels.reversed() + 480)))
        val primary = media.streams.single()
        assertEquals(url("film_001", 1080), primary.url)
        val choices = media.variants.separateSources(primary)
        assertEquals(levels, choices.map { it.height })
        val formats = (media.formats + media.additional).distinctBy { it.label }
        val collapsed = standardSections(formats, false, null).single().options
        assertEquals(listOf("1080p", "720p", "360p"), collapsed.map { it.label.substringBefore(' ') })
        val menu = standardSections(formats, true, null).single().options
        assertEquals(levels.size, menu.size)
        for (height in levels) {
            val expected = url("film_001", height)
            assertEquals(expected, choices.forHeight(height)?.streams?.single()?.url)
            val choice = menu.single { it.label.startsWith("${height}p ") }.forClip(media.clip)
            assertEquals(expected, media.nativePlan(choice, false)?.primary?.source?.url)
            assertEquals(height, media.nativePlan(choice, false)?.primary?.height)
            assertTrue(standardSections(formats, false, choice).single().options.contains(choice))
        }
    }

    @Test fun persistedChoiceUsesTheSameVideoAfterReorderingAndFailsClosedOnRemoval() = runBlocking {
        val first = player("film_001")
        val second = player("film_002")
        val media = requireNotNull(resolved(first + second))
        val choice = media.formats.first { it.label.startsWith("480p ") }.forClip(media.clip)
        val transfer = Transfer("818e0ba9-5fb7-4991-a354-942123456789", media.clip.title, page, choice)
        val saved = transfer.encode()
        assertFalse(saved.toString().contains("wixstatic"))
        val renewed = Transfer.decode(saved).format
        assertEquals(choicesKey(media), renewed.pageSource)
        assertEquals(choicesKey(media), decodeClip(media.clip.encodeClip()).pageSource)
        val offers = NativeOffers(scope = null)
        offers.remember(media, false)
        assertEquals(url("film_001", 480), offers.take(page, renewed, false)
            ?.nativePlan(renewed, false)?.primary?.source?.url)
        val fresh = requireNotNull(resolved(second + player("film_001", levels.reversed()), renewed.pageSource))
        assertEquals(url("film_001", 480), fresh.nativePlan(renewed, false)?.primary?.source?.url)
        assertNull(resolved(second, renewed.pageSource))
        assertNull(resolved(second)?.nativePlan(renewed, false))
        assertNull(resolved(player("film_001", levels - 480), renewed.pageSource)?.nativePlan(renewed, false))
    }

    private fun choicesKey(media: Media): String = media.clip.pageSource.also {
        assertTrue(it.matches(Regex("native-wix-[0-9a-f]{16}")))
    }

    @Test fun duplicatePlayersAndOpenGraphDoNotOverwriteTheQualityTable() {
        val file = url("film_001", 360)
        val html = """<meta property="og:video" content="$file">""" +
            player("film_001", listOf(360, 720), """ src="$file"""") +
            player("film_001", listOf(720, 1080)) + player("film_002", listOf(480))
        val sources = PageMedia.parse(html, page)
        assertEquals(2, sources.size)
        assertEquals(listOf(1080, 720, 360), sources.first().wix.map { it.height })
        assertEquals(listOf(480), sources.last().wix.map { it.height })
        assertNotEquals(sources.first().key, sources.last().key)
    }

    @Test fun onlyPublicQualitiesOfTheExactVisiblePlayerAreAccepted() {
        // Android's JSON writer may escape '/' as '\/'. Work on the same path
        // spelling on both runtimes so each invalid variant changes the fixture.
        val html = player("film_001", listOf(720)).replace("\\/", "/")
        assertTrue("video/film_001/720p/" in html)
        for (bad in listOf(html.replace("video/film_001", "video/different"),
            html.replace("/720p/", "/360p/"), html.replace("file.mp4", "file.mp4?private=1"),
            html.replace("aria-label", "hidden aria-label"), html.replace("aria-label", "data-label"),
            html.replace("aria-label", "style='visibility: hidden' aria-label"),
            """<div style="display:none !important">$html</div>""",
            html.replace("<wix-video", "<wix-video aria-hidden=true"))) {
            assertTrue(PageMedia.parse(bad, page).isEmpty())
        }
        for (bad in listOf(html.replace("aria-label", "controlslist=nodownload aria-label"),
            html.replace(""""videoId":""", """"allowDownload":false,"videoId":"""))) {
            assertThrows(ProtectedMedia::class.java) { PageMedia.parse(bad, page) }
        }
    }

    @Test fun anArticleWithTwoWixPlayersKeepsSeparatePublicationPositions() = runBlocking {
        val html = player("film_001", listOf(1080, 360)) + player("film_002", listOf(720, 480))
        val parsed = requireNotNull(NativeEmbed.inspect(article, html)?.direct)
        val media = requireNotNull(resolver.normalize(article, parsed, "native-embed", 0))
        assertEquals(listOf(1, 2), media.parts.map { it.clip.itemIndex })
        assertEquals(listOf("1080p", "360p"), media.parts[0].variants.map { it.label })
        assertEquals(listOf("720p", "480p"), media.parts[1].variants.map { it.label })
        val choice = media.parts[1].formats.first { it.label.startsWith("480p ") }
        assertEquals(url("film_002", 480), media.parts[1].nativePlan(choice, false)?.primary?.source?.url)
        assertNull(media.parts[0].nativePlan(choice, false))
        assertEquals(choicesKey(media.parts[1]), choice.pageSource)
        val replaced = player("film_001", listOf(1080, 360)) + player("film_003", listOf(720, 480))
        val changed = requireNotNull(NativeEmbed.inspect(article, replaced)?.direct)
        val reloaded = requireNotNull(resolver.normalize(article, changed, "native-embed", 2))
        assertNull(reloaded.nativePlan(choice, false))
    }
}
