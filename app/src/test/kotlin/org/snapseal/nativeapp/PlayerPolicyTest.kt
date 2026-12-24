package org.snapseal.nativeapp

import androidx.media3.common.PlaybackException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerPolicyTest {
    private val page = Clip("https://example.org/watch?id=20", "Público", seconds = 190)

    @Test fun internalRuntimeAndCodecFailuresAreNotEvidenceOfDrm() {
        val runtime = PlaybackException.ERROR_CODE_FAILED_RUNTIME_CHECK
        assertFalse(protectedPlayback(null))
        assertFalse(protectedPlayback(runtime))
        assertFalse(protectedPlayback(PlaybackException.ERROR_CODE_DECODING_FAILED))
        assertEquals("No se pudo reproducir el contenido.", playbackMessage(runtime))
        assertEquals("Comprueba la conexión a Internet.",
            playbackMessage(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT))
        for (code in listOf(
            PlaybackException.ERROR_CODE_DRM_UNSPECIFIED, PlaybackException.ERROR_CODE_DRM_CONTENT_ERROR,
            PlaybackException.ERROR_CODE_DRM_PROVISIONING_FAILED, PlaybackException.ERROR_CODE_DRM_LICENSE_EXPIRED,
            PlaybackException.ERROR_CODE_DRM_LICENSE_ACQUISITION_FAILED, PlaybackException.ERROR_CODE_DRM_SYSTEM_ERROR,
            PlaybackException.ERROR_CODE_DRM_DISALLOWED_OPERATION, PlaybackException.ERROR_CODE_DRM_DEVICE_REVOKED,
            PlaybackException.ERROR_CODE_DRM_SCHEME_UNSUPPORTED
        )) {
            assertTrue(protectedPlayback(code))
            assertEquals("Este contenido está protegido.", playbackMessage(code))
        }
    }

    @Test fun browserErrorActionIsRestrictedToTheOriginalPublicPage() {
        assertEquals(page.url, PlayEntry(clip = page).publicPage())
        assertEquals(page.url, PlayEntry(clip = page.copy(url = page.url + "#section")).publicPage())
        assertNull(PlayEntry(clip = page, recordHistory = false).publicPage())
        val bad = listOf(
            "https://example.org/private/video", "https://example.org/sign-in", "https://example.org/callback",
            "https://example.org/watch?X-Amz-Signature=abc", "https://example.org/watch#access_token=abc",
            "https://example.org/watch?session_id=a", "https://example.org/live.m3u8", "https://example.org/f.mp4",
            "https://host.local/video", "https://127.0.0.1/video", "file:///private", "content://media/external/file/2",
            "http://example.org/watch", "https://name:pw@example.org/watch", "javascript:alert(1)"
        )
        bad.forEach {
            val entry = PlayEntry(clip = page.copy(url = it))
            assertNull(it, entry.publicPage())
            assertNull(it, entry.positionKey())
        }
    }

    @Test fun listActionsKeepTheOriginalPartAndStripTemporaryAssets() {
        val visible = page.copy(itemIndex = 3)
        val resolved = visible.copy(url = "https://cdn.example.org/v.mp4?token=abc",
            cover = "https://cdn.example.org/preview.jpg?X-Amz-Signature=one",
            avatar = "https://example.org/account/info", channelUrl = "https://example.org/private/account")
        val saved = checkNotNull(PlayEntry(clip = visible).listItem(resolved))
        assertEquals(visible.identity, saved.identity)
        assertEquals("", saved.cover)
        assertEquals("", saved.channelUrl)
        assertEquals("", saved.avatar)
        assertNull(PlayEntry(clip = visible, recordHistory = false).listItem(resolved))
        assertNull(PlayEntry(clip = resolved).listItem(resolved))
        val stable = visible.copy(url = "https://example.org/song.mp3")
        val direct = PlayEntry(clip = stable, music = true)
        assertEquals(stable.identity, direct.listItem(stable)?.identity)
        assertNull(direct.publicPage())
    }

    @Test fun subtitleTypeUsesTheProviderWhenTheDocumentHasNoExtension() {
        assertEquals("text/vtt", subtitleFileMime("sub.VTT", "application/octet-stream"))
        assertEquals("application/x-subrip", subtitleFileMime("movie.srt", "text/plain"))
        assertEquals("text/x-ssa", subtitleFileMime("captions.ass", null))
        assertEquals("text/x-ssa", subtitleFileMime("captions.SSA", null))
        assertEquals("application/ttml+xml", subtitleFileMime("movie.ttml", null))
        assertEquals("text/vtt", subtitleFileMime("captions", "text/vtt; charset=utf-8"))
        assertNull(subtitleFileMime("unknown.txt", "text/plain"))
        assertNull(subtitleFileMime("movie.mp4", "video/mp4"))
    }

    @Test fun opaquePositionKeysSeparatePartsAndExcludeNonPublicSources() {
        val first = PlayEntry(clip = page)
        val key = checkNotNull(first.positionKey())
        assertEquals(key, PlayEntry(clip = page.copy(title = "Nuevo")).positionKey())
        assertNotEquals(key, PlayEntry(clip = page.copy(itemIndex = 3)).positionKey())
        assertFalse(key.contains("example"))
        assertFalse(key.contains(page.title))
        assertNull(PlayEntry(clip = page, music = true).positionKey())
        assertNull(PlayEntry(clip = page, recordHistory = false).positionKey())
        assertNull(PlayEntry(clip = page, short = true).positionKey())
        assertNull(PlayEntry(clip = page.copy(playlist = true)).positionKey())
        assertNull(PlayEntry(clip = page.copy(url = "https://youtube.com/shorts/ABCD")).positionKey())
        first.markLive()
        assertNull(first.positionKey())
        val file = Transfer("local", "Archivo", "", Format("MP4", "best", false), stage = Stage.DONE,
            uri = "content://media/external_primary/video/media/312", size = 245)
        assertNotNull(PlayEntry(local = file).positionKey())
        assertNotEquals(PlayEntry(local = file).positionKey(), PlayEntry(local = file.copy(size = 246)).positionKey())
        assertNull(PlayEntry(local = file.copy(privateDownload = true)).positionKey())
        assertNull(PlayEntry(local = file.copy(uri = "content://other/hidden")).positionKey())
        assertNull(PlayEntry(local = file.copy(uri = "file:///test.mp4")).positionKey())
        assertNull(PlayEntry(local = file.copy(uri = file.uri + "?key=abc")).positionKey())
        assertNull(PlayEntry(local = file.copy(stage = Stage.RUNNING)).positionKey())
    }

    @Test fun completedShortCorruptAndChangedVideosDoNotResume() {
        assertNull(VideoPosition.create(4500, 60_000, 1))
        assertNull(VideoPosition.create(5500, 20_000, 1))
        assertNull(VideoPosition.create(50_000, 60_000, 1))
        assertNull(VideoPosition.create(951_000, 1_000_000, 1))
        assertNull(VideoPosition.decode("not a position"))
        assertNull(VideoPosition.decode("1:180000:-2000"))
        val position = checkNotNull(VideoPosition.create(30_000, 120_000, 777))
        assertEquals(position, VideoPosition.decode(position.encode()))
        assertEquals(.25f, position.fraction, .0001f)
        assertTrue(position.matches(119_500))
        assertFalse(position.matches(121))
    }

    @Test fun chapterTagsAndPublishedTimesIgnoreUnusableEntries() {
        val tags = ChapterTags().apply {
            add("CHAPTER002NAME", "Segundo")
            add("chapter001", "00:00:01.125")
            add("CHAPTER002", "00:01:05,4")
            add("chapter001name", " Primero ")
            add("chapter003", "00:77:00")
            add("CHAPTER004", "00:15:00")
        }
        val markers = tags.all() + listOf(Chapter("Duplicado", 1125), Chapter("Descartar", -12))
        assertEquals(listOf(Chapter("Primero", 1125), Chapter("Segundo", 65_400)),
            chapterTimes(markers, 90_000L))
        assertEquals(500, chapterTimes(List(512) { Chapter("A", it * 100L) }, 0).size)
    }

    @Test fun explicitBackgroundAudioRetainsPublicQueueButNotPrivateOrLiveItems() {
        val first = PlayEntry(clip = page)
        val extra = PlayEntry(clip = page.copy(url = "https://example.org/watch?id=30"))
        val queue = listOf(first, extra, PlayEntry(clip = page.copy(live = true)),
            PlayEntry(clip = page, recordHistory = false), PlayEntry(clip = page, short = true))
        assertEquals(1, SavedMusic.capture(queue, first, 0L)?.clips?.size)
        val remembered = checkNotNull(SavedMusic.capture(queue, first, 0L, audioQueue = true))
        assertEquals(listOf(page.url, extra.clip!!.url), remembered.clips.map { it.url })
    }
}
