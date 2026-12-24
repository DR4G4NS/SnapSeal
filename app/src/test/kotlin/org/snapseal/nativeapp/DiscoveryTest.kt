package org.snapseal.nativeapp

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.net.URI

class DiscoveryTest {
    @Test fun suggestionsLimitRequestsAndNeverReplaceTypedTerms() {
        assertTrue(suggestible("Música clásica"))
        for (text in listOf("https://example.org", "a@b.com", "a/b", "www.page", "a", "12345",
            "private=true", "x:y", "https:", "name\nabc", "l".repeat(101))) assertFalse(suggestible(text))
        val sample = """["music",["music"," Música ","Música","https://example.org",null,1,"música rock"]]"""
        assertEquals(listOf("Música", "música rock"), parseSuggestions(sample, "music"))
        assertTrue(parseSuggestions(sample, "canción").isEmpty())
    }

    @Test fun restrictedModeAppliesOnlyToYouTubeTargets() {
        assertTrue(youtubeRequest("ytsearch15:música"))
        assertTrue(youtubeRequest("https://music.youtube.com/watch?v=song"))
        assertTrue(youtubeRequest("https://youtu.be/id"))
        assertFalse(youtubeRequest("https://youtube.com.example.org/?url=https://www.youtube.com"))
        assertFalse(youtubeRequest("https://other.example/watch?v=abc"))
    }

    @Test fun sharedLinksAndPlaylistDispatch() {
        val watch = "https://www.youtube.com/watch?v=abc&list=PL-efg_789"
        val collection = "https://www.youtube.com/playlist?list=PL-efg_789"
        assertEquals(listOf(watch, collection), linksIn("$watch. $watch\n$collection"))
        assertEquals(collection, watch.listLink())
        assertFalse(isCollectionUrl(watch))
        assertTrue(isCollectionUrl(collection))
        assertTrue(isChannelUrl("https://m.youtube.com/@BlenderOfficial/shorts"))
        assertTrue(isCollectionUrl("https://band.bandcamp.com/album/public"))
        assertTrue(isCollectionUrl("https://soundcloud.com/project/sets/music"))
        assertFalse(isChannelUrl("https://fakeyoutube.com/@spoof"))
        assertNull("https://example.com/watch?list=invalid".listLink())
    }

    @Test fun filtersAreDistinctAndEncoded() {
        val term = "piano + jazz & blues"
        val variants = Category.entries.map { QueryFilters(it).url(term) }
        assertEquals(Category.entries.size, variants.toSet().size)
        for (url in variants) {
            assertTrue(webUrl(url) != null)
            assertEquals(2, URI(url).rawQuery.split('&').size)
        }
        val clips = parseShorts("""{"shortsLockupViewModel":{"entityId":"shorts-shelf-item-abc_def-123","overlayMetadata":{"primaryText":{"content":"Vídeo corto"}}}}""")
        assertEquals("Vídeo corto", clips.single().title)
        assertTrue(clips.single().url.endsWith("/shorts/abc_def-123"))
    }

    @Test fun shortsCursorRequiresOfficialSearchContinuation() {
        val text = """{"continuationItemRenderer":{"continuationEndpoint":{
          "commandMetadata":{"webCommandMetadata":{"apiUrl":"/youtubei/v1/search"}},
          "continuationCommand":{"token":"next-page","request":"CONTINUATION_REQUEST_TYPE_SEARCH"}
        }}}"""
        assertEquals("next-page", searchCursor(text))
        assertNull(searchCursor(text.replace("SEARCH", "COMMENTS")))
        assertNull(searchCursor(text.replace("/youtubei/v1/search", "https://other.example/")))
        assertNull(searchCursor(text.replace("next-page", "")))
        assertNull(searchCursor(text.take(90)))
    }

    @Test fun formatOverridesDoNotClaimIncompatibleTracks() {
        val track = AudioTrack("es", "Español", Source("https://media.example/audio", emptyMap(), "https"), "140-1", "M4A")
        val sub = Subtitle("pt", "Portugués", "https://example.org/cc", true)
        val video = Format("1080p · MP4", "137+140", false)
        val choice = checkNotNull(video.withOptions(track, sub))
        assertEquals("137+140-1", choice.selector)
        assertEquals("pt", choice.subtitle)
        assertTrue(choice.autoSubtitle)
        assertEquals("es", choice.audioLanguage)
        assertNull(video.copy(selector = "18").withOptions(track, sub))
        assertNull(video.copy(label = "1080p · WEBM").withOptions(track, sub))
        val music = Format("MP3 · 128 kbps", "ba/b", true, mp3 = true, bitrate = 128)
        val audio = checkNotNull(music.withOptions(track, sub))
        assertEquals("140-1", audio.selector)
        assertTrue(audio.subtitle.isEmpty())
    }

    @Test fun localCutAndQueueRoundTrip() {
        assertEquals(76500L, parseTimestamp("1:16.50"))
        assertEquals(3723004L, parseTimestamp("1:02:03,004"))
        assertNull(parseTimestamp("-1"))
        assertNull(parseTimestamp("60:90"))
        assertNull(parseTimestamp("1:2:3:4"))
        assertTrue(Cut(1250, 2800).valid(3000))
        assertFalse(Cut(500, 250).valid(3000))
        val task = Transfer(java.util.UUID.randomUUID().toString(), "Prueba", "https://example.org/file",
            Format("Custom", "137+140-1", false, bitrate = 320, audioLanguage = "es", subtitle = "pt",
                autoSubtitle = true, selectedAudio = "140-1"), privateDownload = true)
        val restored = Transfer.decode(JSONObject(task.encode().toString()))
        assertEquals(task.format, restored.format)
        assertTrue(restored.privateDownload)
        assertEquals(Stage.PAUSED, restored.stage)
    }
}
