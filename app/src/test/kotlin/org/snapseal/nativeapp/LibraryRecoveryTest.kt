package org.snapseal.nativeapp

import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class LibraryRecoveryTest {
    private val id = "aBcDef12_34"
    private val watch = "https://www.youtube.com/watch?v=$id"
    private var allowed = true
    private var raw = ""
    private fun store() = DeletedSourceStore({ allowed }, { raw }, { raw = it })
    private fun saved(index: Int = 0, page: String = watch) = DeletedSource(UUID.randomUUID().toString(), page, index)
    private fun task() = Transfer(UUID.randomUUID().toString(), "A local name", watch,
        Format("720p", "native", false), stage = Stage.DONE, uri = "content://media/external/downloads/15")

    @Test fun canonicalPagesDropReferralsButKeepTheExactPublication() {
        val pairs = listOf(
            "https://youtu.be/$id?si=tracking&t=7" to watch,
            "https://m.youtube.com/watch?feature=share&v=$id" to watch,
            "https://youtube.com/shorts/$id?si=sharing" to "https://www.youtube.com/shorts/$id",
            "https://www.instagram.com/author/reel/AbC_123/?igsh=tracking" to "https://www.instagram.com/reel/AbC_123/",
            "https://twitter.com/author/status/123456789/video/2" to "https://x.com/i/web/status/123456789/video/2",
            "https://m.soundcloud.com/artist/title?utm_medium=tracking" to "https://soundcloud.com/artist/title",
            "https://player.vimeo.com/video/1234567" to "https://vimeo.com/1234567",
            "https://player.twitch.tv/?video=v1234567" to "https://www.twitch.tv/videos/1234567",
            "https://vk.com/video_ext.php?oid=-123&id=456" to "https://vk.com/video-123_456",
            "https://www.reddit.com/r/example/comments/abcdef/example_title/" to "https://www.reddit.com/comments/abcdef/"
        )
        for ((original, normalized) in pairs) {
            assertEquals(original, normalized, recoveryPage(original))
            assertEquals(normalized, normalized, recoveryPage(normalized))
        }
    }

    @Test fun noMediaCredentialsPersonalOrUnstableSources() {
        val forbidden = listOf(
            "", "content://media/external/downloads/15", "file:///storage/video", "http://youtu.be/$id",
            "https://localhost/video/$id", "https://127.0.0.1/$id", "https://private.local/$id",
            "$watch#sensitive", " $watch", "$watch&v=$id", "https://other.example/watch?v=$id",
            "$watch&id=123456", "https://youtu.be/$id?v=other000000", "https://vimeo.com/1234567?video=7654321",
            "https://www.instagram.com/p/AbC_123/?id=54321", "https://vk.com/video_ext.php?oid=-123&id=456&v=789",
            "https://user:pass@youtube.com/watch?v=$id", "https://youtube.com:3000/watch?v=$id",
            "https://youtu.be/$id?X-Amz-Signature=123", "https://vimeo.com/1234567?h=hidden",
            "https://soundcloud.com/login/track", "https://soundcloud.com/%70rivate/track",
            "https://soundcloud.com/artist/track/s-123456", "https://soundcloud.com/a/%252fprivate",
            "https://example.org/file.mp4", "https://www.instagram.com/p/image.jpg/",
            "https://www.twitch.tv/streamer", "https://www.youtube.com/playlist?list=PLsecret",
            "https://instagram.com/inbox/reel/AbC_123/", "https://www.pornhub.com/view_video.php?viewkey=abc",
            "https://m.xvideos.com/video123456/a", "https://foo.x.com/login/status/12345",
            "https://drive.google.com/file/d/secret/view", "https://www.instagram.com/p/AbC_123/?unknown=1",
            "https://example.org/player.m3u8", "https://instagram.com/p/abc/?url=https://private.local"
        ) + listOf("access_token", "session", "key", "cookie", "contact", "private", "signature", "expires",
            "email", "personal", "next", "redirect", "secret", "token", "profile").map { "$watch&$it=value" }
        forbidden.forEach { assertNull(it, recoveryPage(it)) }
    }

    @Test fun onlyAnOwnedCompletedNonPrivateDownloadWithASavedPageCanQualify() {
        val source = task()
        assertEquals(watch, source.recoveryPageIfOwned(true))
        assertNull(source.recoveryPageIfOwned(false))
        val invalid = Stage.entries.filter { it != Stage.DONE }.map { source.copy(stage = it) } + listOf(
            source.copy(privateDownload = true), source.copy(sealedInput = "sealed"),
            source.copy(url = ""), source.copy(uri = "file:///local/media"),
            source.copy(format = source.format.copy(playlistIndex = -1)))
        invalid.forEach { assertNull(it.recoveryPageIfOwned(true)) }
    }

    @Test fun consentCannotCrossStoresOrSurviveHistoryClearing() {
        val history = store()
        val original = saved()
        val ticket = history.offer()
        history.remember(null, listOf(original))
        history.remember(store().offer(), listOf(original))
        assertTrue(history.entries().isEmpty())
        history.remember(ticket, listOf(original))
        assertEquals(original, history.resolve(original))
        history.clear()
        history.remember(ticket, listOf(original))
        assertNull(history.resolve(original))
        assertEquals("", raw)
        assertTrue(store().entries().isEmpty())
    }

    @Test fun switchingOffRevokesInFlightWorkAndNeverResurrectsSources() {
        val history = store()
        val grant = history.offer()
        history.remember(grant, listOf(saved()))
        allowed = false
        assertNull(history.offer())
        assertTrue(history.entries().isEmpty())
        assertEquals("", raw)
        allowed = true
        history.remember(grant, listOf(saved()))
        assertTrue(history.entries().isEmpty())
        history.remember(history.offer(), listOf(saved()))
        assertEquals(1, history.entries().size)
    }

    @Test fun distinctPositionsSurviveAndRestoreForgetsOnlyTheMatchingTrashEntry() {
        val history = store()
        val first = saved(0)
        val second = saved(2)
        val newer = saved(1)
        history.remember(history.offer(), listOf(first, second, newer))
        assertEquals(listOf(newer, second), store().entries())
        assertNull(history.resolve(first))
        history.forget(setOf(second.entry))
        assertEquals(listOf(newer), store().entries())
        history.forget(setOf(newer.entry))
        assertEquals("", raw)
    }

    @Test fun aPublishedCopyForgetsOnlyTheSameCanonicalPageAndIndex() {
        val history = store()
        val first = saved(0)
        val second = saved(2)
        history.remember(history.offer(), listOf(first, second))
        history.forgetPage("https://youtu.be/$id?token=secret", 1)
        history.forgetPage(watch, -1)
        history.forgetPage(watch, 3)
        assertEquals(listOf(second, first), history.entries())
        history.forgetPage("https://youtu.be/$id?feature=share", 1)
        assertEquals(listOf(second), store().entries())
        history.forgetPage(watch, 2)
        assertTrue(store().entries().isEmpty())
    }

    @Test fun diskRepresentationContainsOnlyTheRandomTrashIdPositionAndCleanPage() {
        val history = store()
        val source = saved(5)
        history.remember(history.offer(), listOf(source))
        assertEquals("${source.entry}\t5\t$watch", raw)
        assertEquals(listOf(source), store().entries())
    }

    @Test fun tamperedOrInvalidRecordsArePurgedBeforeDisplay() {
        val original = saved()
        val valid = "${original.entry}\t0\t$watch"
        raw = listOf("broken", "not-a-uuid\t2\t$watch", "${original.entry}\t-1\t$watch",
            "${original.entry}\t0\t$watch&token=private", "${original.entry}\t0\t$watch&si=tracking",
            "${original.entry}\t0\thttps://example.org/private/file", valid).joinToString("\n")
        assertEquals(listOf(original), store().entries())
        assertEquals(valid, raw)
        raw = "x".repeat(250_000)
        assertTrue(store().entries().isEmpty())
        assertEquals("", raw)
    }

    @Test fun confirmationCannotBeReappliedToAnotherItemOrAnUnfinishedRecord() {
        val row = task()
        assertTrue(row.sameRemoval(row))
        assertFalse(row.sameRemoval(null))
        val invalid = listOf(row.copy(url = ""), row.copy(uri = "content://elsewhere/media"),
            row.copy(privateDownload = true), row.copy(sealedInput = "fixture"), row.copy(stage = Stage.PAUSED),
            row.copy(destination = "content://example.invalid/tree/elsewhere"),
            row.copy(format = row.format.copy(playlistIndex = 1)))
        invalid.forEach { assertFalse(row.sameRemoval(it)) }
    }

    @Test fun groupedRecoveryPreservesPublicationsAndRejectsRevokedOrChangedSelections() {
        val history = store()
        val first = saved(1)
        val second = saved(2)
        val third = saved(3)
        val selected = setOf(first, third)
        history.remember(history.offer(), listOf(first, second, third))
        assertEquals(listOf(third, first), history.resolve(selected))
        history.remember(history.offer(), listOf(saved(1)))
        assertTrue(history.resolve(selected).isEmpty())
        assertTrue(history.resolve(setOf(second, third.copy(index = 4))).isEmpty())
        allowed = false
        assertTrue(history.resolve(setOf(second, third)).isEmpty())
        assertEquals("", raw)
    }

    @Test fun mostRecentHundredEntriesOnlyAndOrderIsStableAfterRestart() {
        val all = List(123) { saved(it + 1) }
        val history = store()
        history.remember(history.offer(), all)
        assertEquals(all.takeLast(100).asReversed(), store().entries())
    }
}
