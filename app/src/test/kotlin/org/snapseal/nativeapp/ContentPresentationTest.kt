package org.snapseal.nativeapp

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ContentPresentationTest {
    @Test fun artworkRespectsCellDensityAndBounds() {
        assertEquals(128, artBucket(82, 64))
        assertEquals(512, artBucket(310, 490))
        assertEquals(1280, artBucket(2160, 3840))
        assertEquals(8, artSample(1280, 720, 128))
        assertEquals(1, artSample(200, 165, 256))
        assertEquals(4, artSample(3000, 4000, 1280))
        assertTrue(Int.MAX_VALUE / artSample(Int.MAX_VALUE, Int.MAX_VALUE, 128) < 193)
    }

    @Test fun recommendationsRespectTheUsersLanguageAndExplicitOverride() {
        assertEquals("videos populares en español", discoveryTerm("Todo", false, "", "es"))
        assertEquals("popular videos in English", discoveryTerm("Todo", false, "", "en"))
        assertEquals("Sucessos música em português", discoveryTerm("Éxitos", true, "", "pt-BR"))
        assertEquals("Science in Japanese", discoveryTerm("Ciencia", false, "ja", "pt-BR"))
        assertEquals("Sports in English", discoveryTerm("Deportes", false, "en", "es"))
    }

    @Test fun creatorPortraitIsDistinctFromTheCoverAndNotPersisted() {
        val video = JSONObject().put("title", "Open animation").put("url", "https://example.org/movie")
            .put("channel_url", "https://www.youtube.com/@BlenderOfficial")
            .put("thumbnail", "https://example.org/movie.jpg")
            .put("channel_thumbnail", "file:///tmp/no-avatar")
            .put("uploader_avatar", "https://example.org/author.jpg")
        val clip = Metadata.results(JSONObject().put("entries", JSONArray().put(video))).single()
        assertEquals("https://example.org/author.jpg", clip.avatar)
        assertEquals(clip.avatar, clip.channel()?.cover)
        assertEquals("https://example.org/movie.jpg", clip.cover)
        assertEquals("", decodeClip(clip.encodeClip()).avatar)
    }

    @Test fun groupsRepliesPreservingOrderWithoutDuplicates() {
        val data = JSONArray()
        fun comment(id: String, parent: String = "root") {
            data.put(JSONObject().put("id", id).put("parent", parent).put("text", id)
                .put("author_url", "https://www.youtube.com/@BlenderOfficial")
                .put("author_thumbnail", "https://invalid.example/image?access_token=private")
                .put("is_favorited", true))
        }
        comment("reply-2", "creator")
        comment("creator")
        comment("reply-3", "creator")
        comment("reply-3", "creator")
        comment("orphan", "unavailable")
        comment("solo", "solo")
        data.put(JSONObject().put("text", "   "))
        val threads = commentThreads(parseComments(JSONObject().put("comments", data)))
        assertEquals(listOf("creator", "orphan", "solo"), threads.map { it.parent.id })
        assertEquals(listOf("reply-2", "reply-3"), threads.first().children.map { it.id })
        assertTrue(threads.first().parent.heart)
        assertEquals("", threads.first().parent.avatar)
        assertTrue(isChannelUrl(threads.first().parent.channel))
    }
}
