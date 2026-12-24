package org.snapseal.nativeapp

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.snapseal.nativeapp.NativeYouTube.Purpose

class NativeYouTubeMusicTest {
    private val id = NativeYouTubeDocumentSamples.ID
    private val music = NativeYouTubeDocumentSamples.MUSIC
    private val watch = NativeYouTubeDocumentSamples.WATCH
    private val file = "https://media.googlevideo.com/public/audio.m4a?order=b%20a"
    private val card = """
        <head><link rel="canonical" href="$music">
        <meta property="og:site_name" content="YouTube Music">
        <meta property="og:type" content="video.other">
        <meta property="og:title" content="Letra &amp; música">
        <meta property="og:url" content="$music">
        <meta property="video:duration" content="180"></head>
    """.trimIndent()
    private val player = """
        <script>var ytInitialPlayerResponse={
          "videoDetails":{"videoId":"$id","title":"Letra & música","lengthSeconds":"180"},
          "playabilityStatus":{"status":"OK"},
          "streamingData":{"adaptiveFormats":[{"itag":140,"mimeType":"audio/mp4",
            "url":"$file","contentLength":"12345","averageBitrate":128000}]}
        };</script>
    """.trimIndent()

    private suspend fun read(
        first: String, next: String? = null, purpose: Purpose = Purpose.PLAYBACK,
        strict: Boolean = false, onPreview: ((YouTubePreview) -> Unit)? = null
    ): JSONObject? {
        val calls = mutableListOf<String>()
        val result = NativeYouTube.read("$music&feature=share", strict, purpose, onPreview) { url, _, headers, allow ->
            calls.add(url)
            assertTrue(allow(url))
            assertFalse(allow("https://www.youtube.com/watch?v=22222222222"))
            assertFalse(allow("https://example.org/watch?v=$id"))
            assertEquals(if (strict) "Strict" else null, headers["YouTube-Restrict"])
            if (calls.size == 1) {
                assertEquals(music, url)
                first
            } else {
                assertEquals(2, calls.size)
                assertEquals(watch, url)
                assertFalse(allow(music))
                assertFalse(allow("https://www.youtube.com/shorts/$id"))
                checkNotNull(next) { "Unexpected watch page" }
            }
        }
        assertEquals(if (next == null) listOf(music) else listOf(music, watch), calls)
        return result
    }

    @Test fun publicSongRequiresSameIdentityAndRetainsItsMusicAddress() = runBlocking {
        val seen = mutableListOf<YouTubePreview>()
        val data = checkNotNull(read(card, player) { seen.add(it) })
        assertEquals(12345L, seen.single().audioBytes)
        assertEquals(music, data.text("webpage_url"))
        assertEquals(id, data.text("id"))
        assertEquals("Letra & música", data.text("title"))
        assertEquals(180, data.optInt("duration"))
        val row = data.getJSONArray("formats").items().single()
        assertEquals(file, row.text("url"))
        assertEquals("m4a", row.text("ext"))
        assertEquals("none", row.text("vcodec"))
        val media = Metadata.read(data, music, true)
        assertTrue(media.formats.all { it.audio })
        assertEquals(file, media.streams.single().url)
    }

    @Test fun detailsAndCompleteMusicPlayersRemainSingleRequest() = runBlocking {
        val info = checkNotNull(read(card, purpose = Purpose.DETAILS))
        assertEquals("Letra & música", info.text("title"))
        assertNull(NativeYouTube.playable(info))
        assertNotNull(read(card + player))
        assertNull(read(card + player.replace("OK", "UNPLAYABLE")))
        assertNull(read(card + "<script>var ytInitialPlayerResponse=invalid();</script>"))
        assertNull(read(card + player.replace(id, "22222222222")))
    }

    @Test fun incompleteConflictingOrRestrictedCardsCannotRequestAnotherPage() = runBlocking {
        fun extra(line: String) = card.replace("</head>", "$line</head>")
        for (html in listOf(
            card.replace("canonical", "alternate"), card.replace("YouTube Music", "A playlist"),
            card.replace("video.other", "article"), card.replace("og:title", "title"), card.replace("180", "bad"),
            card.replaceFirst(id, "22222222222"), card.replace(id, "22222222222"),
            extra("""<meta property="og:restrictions:age" content="18+">"""),
            extra("""<meta property="og:url" content="$music">"""),
            extra("""<meta itemprop="isFamilyFriendly" content="false">"""),
            extra("""<link rel="canonical" href="$watch">""")
        )) assertNull(read(html))
        assertNull(read(card, strict = true))
        val safe = extra("""<meta itemprop="isFamilyFriendly" content="true">""")
        assertNotNull(read(safe, player, strict = true))
    }

    @Test fun differentRecordingOrIncompleteConfirmationNeverProducesAStreamOrHint() = runBlocking {
        for (html in listOf(
            card, player.replace(id, "22222222222"), player.replace("Letra & música", "En directo"),
            player.replace("180", "185"), player.replace("180", "0"),
            player.replace("OK", "UNPLAYABLE"),
            player.replace(""""title":""", """"isLive":true,"title":"""),
            player.replace(""""title":""", """"isUpcoming":true,"title":""")
        )) assertNull(read(card, html) { fail("No preview should be sent") })
        val descriptors = player.replace(""""url":"$file",""", "")
        assertNull(read(card, descriptors))
        val available = runCatching { read(card, descriptors, Purpose.SELECTOR) }.exceptionOrNull()
        assertEquals(listOf(watch), (available as? PublicPlayers)?.links)
    }

    @Test fun restrictionsApplyToTheCardAndConfirmedPageIncludingQueuedRequests() = runBlocking {
        val denied = player.replace("OK", "LOGIN_REQUIRED")
        val protected = player.replace(""""title":""", """"drmInfo":{},"title":""")
        for (purpose in listOf(Purpose.PLAYBACK, Purpose.CHECK_ACCESS)) {
            val fromMusic = runCatching { read(card + denied, purpose = purpose) }.exceptionOrNull()
            val fromWatch = runCatching { read(card, denied, purpose) }.exceptionOrNull()
            for (problem in listOf(fromMusic, fromWatch))
                assertSame(YouTubeRestriction.LOGIN, (problem as? YouTubeAccessDenied)?.reason)
            assertTrue(runCatching { read(card, protected, purpose) }.exceptionOrNull() is ProtectedMedia)
        }
        assertNull(read(card, player, Purpose.CHECK_ACCESS) { fail("Access checks must not publish metadata") })
    }
}
