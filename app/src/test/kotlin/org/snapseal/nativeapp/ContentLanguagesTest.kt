package org.snapseal.nativeapp

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ContentLanguagesTest {
    @Test fun discoveryOnlyUsesSupportedTags() {
        assertEquals(88, contentLanguageCodes.distinct().size)
        assertEquals(83, discoveryLanguageCodes.distinct().size)
        for (code in discoveryLanguageCodes) assertEquals(code, discoveryLanguage(code))
        assertEquals("pt", discoveryLanguage("pt-BR"))
        assertEquals("pa", discoveryLanguage("pa-PK"))
        assertEquals("iw", discoveryLanguage("he"))
        for (tag in listOf(null, "", "invalid", "en;config", "en--", "ku", "tg", "tk"))
            assertNull(discoveryLanguage(tag))
        assertEquals("espanol", "  ESPAÑOL ".languageSearchKey())
        assertEquals("portugues", "Português".languageSearchKey())
        assertEquals("Spanish", Metadata.languageName("es", "en"))
        assertEquals("Francés", Metadata.languageName("fr-orig"))
        assertEquals("Espanhol", Metadata.languageName("es", "pt-BR"))
    }

    @Test fun oldAndModernTrackNamesAgree() {
        val tracks = listOf("in", "he", "es", "es-419", "pt")
        assertEquals("he", tracks.forPlaybackLanguage("iw") { it })
        assertEquals("in", tracks.forPlaybackLanguage("id") { it })
        assertEquals("es-419", tracks.forPlaybackLanguage("ES_419") { it })
    }

    private val page = "https://example.org/page"
    private fun source(id: Int, restricted: Any) = JSONObject()
        .put("title", "Video $id").put("format_id", "f$id")
        .put("vcodec", "h264").put("acodec", "aac").put("height", 480)
        .put("ext", "mp4").put("url", "https://example.org/$id.mp4").put("has_drm", restricted)

    @Test fun restrictedEntriesDoNotBecomePublicFallbackCandidates() {
        for (flag in listOf(true, 1, "maybe", "unknown", "true")) {
            val blocked = source(1, flag)
            val batch = JSONObject().put("entries", JSONArray().put(blocked))
            for (data in listOf(blocked, batch, JSONObject().put("formats", JSONArray().put(blocked)))) {
                val error = runCatching { Metadata.post(data, page, true) }.exceptionOrNull()
                assertEquals("Este contenido está protegido.", error?.message)
            }
            batch.getJSONArray("entries").put(source(2, false))
            val allowed = Metadata.post(batch, page, true)
            assertEquals(2, allowed.clip.itemIndex)
            assertEquals("https://example.org/2.mp4", allowed.streams.first().url)
            assertEquals("Este contenido está protegido.",
                runCatching { Metadata.post(batch, page, true, 1) }.exceptionOrNull()?.message)
        }
    }
}
