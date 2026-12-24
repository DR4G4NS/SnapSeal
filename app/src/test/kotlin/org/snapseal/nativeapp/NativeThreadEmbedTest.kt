package org.snapseal.nativeapp

import java.net.URI
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NativeThreadEmbedTest {
    private val article = "https://blog.4shared.com/public/short-film"
    private val page = "https://www.threads.net/@Museum/post/Film_20"
    private val alias = "https://threads.com/@museum/post/Film_20"
    private val markup = """<blockquote data-text-post-permalink="$page"></blockquote>"""

    private fun videos(code: String = "Film_20", user: String = "museum"): String {
        fun row(id: Int) = JSONObject().put("media_type", 2).put("video_duration", 20)
            .put("video_versions", JSONArray().put(JSONObject().put("height", 720).put("width", 1280)
                .put("url", "https://media.fbcdn.net/$id.mp4?expires=42")))
        val post = JSONObject().put("user", JSONObject().put("username", user))
            .put("code", code).put("carousel_media", JSONArray().put(row(1))
                .put(JSONObject().put("media_type", 1)).put(row(3)))
        return """<script type="application/json">{"require":[$post]}</script>"""
    }

    @Test fun onlyExactPublicPostLinksCanEnterTheFrameReader() {
        val post = URI(page)
        assertTrue(ThreadMedia.isPost(post))
        assertTrue(ThreadMedia.samePost(post, URI("$alias/?utm_source=share")))
        assertFalse(ThreadMedia.samePost(post, URI(alias.replace("Film", "film"))))
        assertEquals(EmbedService.THREADS, embedTarget("$alias/embed/")?.service)
        for (raw in listOf("https://threads.net/", "https://threads.com/@museum", "https://www.threads.com/search",
                "https://shop.threads.net/@museum/post/Film_20", "$page/video/3", "$page/comments",
                page.replace("https:", "http:"), page.replace("net/", "net:8443/"),
                page.replace("/post/", "%2Fpost%2F"), page.replace("threads.net", "threads.net.example"))) {
            assertFalse(raw, ThreadMedia.isPost(URI(raw)))
            assertNull(raw, embedTarget(raw))
        }
        assertNull(embedTarget("$page?private=true"))
        assertNull(NativeEmbed.inspect(article, markup.replace(page, "https://youtu.be/Abcd_123456")))
    }

    @Test fun oneReadForFrameAndBlockquoteKeepsTheOriginalVideoPositions() = runBlocking {
        val doc = checkNotNull(NativeEmbed.inspect(article, markup +
            """<iframe src="$alias/embed"></iframe><aside><iframe src="$alias-other"></iframe></aside>"""))
        val player = doc.players.single()
        assertEquals(EmbedService.THREADS, player.service)
        assertEquals(page, player.url)
        var reads = 0
        val data = checkNotNull(NativeEmbed.resolve(doc, false) { target, _ ->
            ThreadMedia.embedded(target) { url ->
                reads++
                assertEquals(page, url)
                PageMedia.parse(videos(), url)
            }
        })
        assertEquals(1, reads)
        assertEquals(article, data.text("webpage_url"))
        val rows = data.getJSONArray("entries").items()
        assertEquals(listOf(1, 3), rows.map { it.optInt("playlist_index") })
        assertEquals(2, rows.mapNotNull { it.manualEmbedId() }.distinct().size)
        val result = Metadata.post(data, article, false)
        assertEquals(listOf(1, 3), result.parts.map { it.clip.itemIndex })
        assertTrue(result.parts.all { it.clip.url == article })
        assertEquals(20, rows.first().getInt("duration"))
        assertFalse(result.clip.encodeClip().toString().contains("expires"))
    }

    @Test fun wrongUserPostOrSlotNeverSelectsAnotherPlayer() = runBlocking {
        val target = checkNotNull(embedTarget(page))
        assertNull(ThreadMedia.embedded(target.copy(key = "other")) { error("unexpected read") })
        for (html in listOf(videos(user = "other"), videos(code = "Film_21"),
                videos().replace("media.fbcdn.net", "media.fbcdn.net.example"))) {
            assertNull(ThreadMedia.embedded(target) { PageMedia.parse(html, it) })
        }
        val source = PageMedia.parse(videos(), page).last()
        assertNull(ThreadMedia.embedded(target) { listOf(source.copy(position = 1)) })
        assertNull(ThreadMedia.embedded(target) { listOf(source, source) })
        val data = checkNotNull(ThreadMedia.embedded(target) { listOf(source) })
        assertEquals(3, Metadata.post(data, article, false, 3).clip.itemIndex)
    }

    @Test fun publishedSingleVideoUsesTheSameStableIdentityOnBothDomains() = runBlocking {
        val asset = "https://media.fbcdn.net/file.mp4"
        val source = PageSource("threads-0", asset, "Short film", "", "@museum", height = 720)
        suspend fun read(raw: String) = checkNotNull(ThreadMedia.embedded(checkNotNull(embedTarget(raw))) {
            listOf(source)
        })
        val data = read(page)
        assertFalse(data.has("entries"))
        assertNotNull(data.manualEmbedId())
        assertEquals(data.manualEmbedId(), read("$alias/embed").manualEmbedId())
        assertNotEquals(data.manualEmbedId(), read("$alias-other").manualEmbedId())
        assertEquals(asset, data.getJSONArray("formats").getJSONObject(0).text("url"))
    }
}
