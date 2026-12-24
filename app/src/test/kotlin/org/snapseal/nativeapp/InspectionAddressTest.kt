package org.snapseal.nativeapp

import org.junit.Assert.*
import org.junit.Test

class InspectionAddressTest {
    private val id = "a23b56C89_X"
    private val watch = "https://www.youtube.com/watch?v=$id"
    private val short = "https://www.youtube.com/shorts/$id"
    private val song = "https://music.youtube.com/watch?v=$id"

    @Test fun aSharedLinkAndSearchResultUseTheSamePublicWatchPage() {
        for (url in listOf(watch, "https://youtu.be/$id", "https://youtu.be/$id?si=Free-text_123",
                "https://m.youtube.com/watch?feature=shared&v=$id&t=1m3s",
                "https://youtube.com/watch?v=$id&start=8")) {
            assertEquals(watch, inspectionAddress(url))
        }
    }

    @Test fun referralsOnlyShareWithinTheSameSurface() {
        val statusShort = "https://www.youtube.com/shorts/status_1234"
        assertEquals(statusShort, inspectionAddress("$statusShort?si=shared"))
        for ((url, expected) in listOf(
            "$short?si=ref_1-2" to short,
            "https://m.youtube.com/shorts/$id?feature=share&si=one" to short,
            "https://youtube.com/shorts/$id/?feature=shared" to short,
            "$song&si=share-3" to song,
            "https://music.youtube.com/watch?feature=shared&v=$id" to song
        )) {
            assertEquals(url, expected, inspectionAddress(url))
            assertTrue(url, singleProgressivePage(url, 0))
            assertFalse(url, singleProgressivePage(url, 1))
            val item = Transfer("test", "Video", url, Format("Original", "one", false))
            for (page in listOf(watch, short, song))
                assertEquals(url, expected == page, item.samePublication(Clip(page, "Video")))
        }
    }

    @Test fun contextualOrAmbiguousShortsAndMusicLinksRetainTheirOriginalIdentity() {
        val params = listOf("t=30", "start=1", "index=3", "list=RD$id", "pp=abc", "s=abc",
            "feature=playlist", "si=one&si=two", "si=", "si=one%26two", "v=$id", "si=abc#track", "state=xyz")
        val inputs = params.flatMap { listOf("$short?$it", "$song&$it") } + listOf(
            "$short/extra?feature=shared", "https://music.youtube.com/shorts/$id?si=abc",
            "https://music.youtube.com/live/$id?si=abc", "https://music.youtube.com.e.test/watch?v=$id&si=abc",
            "https://www.youtube.com:401/shorts/$id?si=abc", "https://user@music.youtube.com/watch?v=$id&si=abc"
        )
        for (url in inputs) {
            assertEquals(url, url, inspectionAddress(url))
            assertFalse(url, singleProgressivePage(url, 0))
        }
    }

    @Test fun contextualAndSensitiveInputsNeverCollapseToAWatchPage() {
        for (url in listOf("$watch&list=abcdef", "$watch&pp=foo", "$watch&v=$id",
            "$watch#chapter", "$watch&si=x%26s=ignored", "$watch&state=ref",
            "https://music.youtube.com/watch?v=$id", "https://www.youtube.com/live/$id",
            "https://www.youtube.com/shorts/$id", "https://www.youtube.com/embed/$id",
            "https://www.youtube-nocookie.com/embed/$id", "https://youtu.be/$id?session=one",
            "https://youtu.be/$id?v=abc", "https://youtu.be:404/$id", "https://youtu.be/$id#fragment",
            "https://youtu.be.evil.example/$id", "https://example.org/watch?v=$id",
            "https://example.org/track.mp4", "not a url")) assertEquals(url, inspectionAddress(url))
    }

    @Test fun callerKeepsTheSharedUrlAndTrackIdentityWithoutMutatingTheCachedResult() {
        val item = Media(Clip(watch, "Public"), listOf(Format("Original", "one", false)),
            listOf(Source("https://example.org/track.mp4", emptyMap(), "https")))
        val result = item.copy(parts = listOf(item))
        val alias = "https://youtu.be/$id"
        val shared = result.requestedAt(alias)
        assertSame(result, result.requestedAt(watch))
        assertEquals(watch, result.parts.single().clip.url)
        assertEquals(alias, shared.clip.url)
        assertEquals(alias, shared.parts.single().clip.url)
        assertSame(result.streams, shared.streams)
        assertSame(result.formats, shared.formats)
    }
}
