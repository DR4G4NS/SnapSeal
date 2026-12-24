package org.snapseal.nativeapp

import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class QueuedQualityTest {
    private val url = "https://www.youtube.com/watch?v=abcdefghijk"
    private val sizes = YouTubePreview(500, 980, mapOf(720 to 12_000L))
    private val option = checkNotNull(QualityPreference.VIDEO_720.request(sizes, "es"))
    private val task = Transfer(UUID.randomUUID().toString(), "enlace", url, option, automaticName = true)
    private val actual = Format("720p · MP4", "video+sound", false, 12345L)
    private val source = Media(Clip(url, "Título original"), listOf(actual), emptyList())

    @Test fun exactQualitySurvivesPersistenceWithoutInventingAnExtractorId() {
        assertNull(QualityPreference.VIDEO_360.request(sizes, "es"))
        val restored = Transfer.decode(task.encode())
        assertTrue(restored.format.queuedPreference)
        assertEquals(12000, restored.format.bytes)
        val confirmed = restored.resolveQuality(source)
        assertFalse(confirmed.format.queuedPreference)
        assertEquals("Título original", confirmed.title)
        assertEquals(actual, confirmed.format)
        assertEquals("enlace", restored.copy(automaticName = false).resolveQuality(source).title)
    }

    @Test fun pendingRequestBeforeFirstByteKeepsUnknownSizeAndCannotSelectAnythingElse() {
        for (type in QualityPreference.entries) {
            val unknown = checkNotNull(type.request(null, "es"))
            val restored = Transfer.decode(task.copy(format = unknown).encode())
            assertEquals(0L, restored.format.bytes)
            assertEquals(type.sound, restored.format.audio)
            assertTrue(restored.format.queuedPreference)
            if (type == QualityPreference.VIDEO_720) assertEquals(actual, restored.resolveQuality(source).format)
            else assertThrows(IllegalStateException::class.java) { restored.resolveQuality(source) }
            assertThrows(IllegalStateException::class.java) {
                restored.resolveQuality(source.copy(clip = source.clip.copy(live = true)))
            }
        }
    }

    @Test fun rejectMissingVariantsWrongPostsLiveAndInvalidKinds() {
        val lower = source.copy(formats = listOf(Format("360p · MP4", "smaller", false)))
        assertThrows(IllegalStateException::class.java) { task.resolveQuality(lower) }
        assertThrows(IllegalStateException::class.java) { task.resolveQuality(source.copy(clip = source.clip.copy(live = true))) }
        assertThrows(IllegalArgumentException::class.java) { task.resolveQuality(source.copy(clip = source.clip.copy(url = url + "a"))) }
        assertThrows(IllegalArgumentException::class.java) { task.resolveQuality(source.copy(parts = listOf(source))) }
        assertThrows(IllegalStateException::class.java) { task.copy(format = option.copy(audio = true)).resolveQuality(source) }
        assertThrows(IllegalArgumentException::class.java) { task.copy(privateDownload = true).resolveQuality(source) }
    }

    @Test fun extendedChoicesRequireRealEstimatedSizesAndExactFinalProfiles() {
        val sizes = YouTubePreview(1_000_000L, 3_200_000L, mapOf(144 to 500_000L, 1080 to 6_000_000L))
        val available = sizes.preferences(true)
        assertTrue(QualityPreference.VIDEO_1080 in available)
        assertFalse(QualityPreference.VIDEO_720 in available)
        assertEquals(700_000, QualityPreference.MP3_70.bytes(sizes))
        assertEquals(1_600_000, QualityPreference.MP3_160.bytes(sizes))
        assertEquals(listOf(QualityPreference.ORIGINAL_AUDIO, QualityPreference.VIDEO_144,
            QualityPreference.VIDEO_1080), sizes.preferences(false))
        val music = Format("MP3 · 70 kbps", "ba/b", true, mp3 = true, bitrate = 70)
        val full = Format("1080p · MP4", "full+sound", false)
        val data = source.copy(formats = listOf(actual, full), additional = listOf(music))
        for ((target, expected) in listOf(QualityPreference.MP3_70 to music, QualityPreference.VIDEO_1080 to full)) {
            val early = checkNotNull(target.request(sizes, "es"))
            val saved = Transfer.decode(task.copy(format = early).encode())
            assertEquals(expected, saved.resolveQuality(data).format)
            assertThrows(IllegalStateException::class.java) { saved.resolveQuality(source) }
            if (target.convert) assertThrows(IllegalStateException::class.java) {
                saved.copy(format = early.copy(bitrate = 128)).resolveQuality(data)
            }
        }
    }

    @Test fun audioAndMp3AreNotInterchangeable() {
        val audio = Format("M4A · 128 kbps", "original", true, 1400)
        val mp3 = Format("MP3 · 320 kbps", "bestaudio/best", true, 2300, mp3 = true, bitrate = 320)
        val alternative = source.copy(formats = listOf(audio), additional = listOf(mp3))
        val plain = task.copy(format = checkNotNull(QualityPreference.ORIGINAL_AUDIO.request(sizes, "en")))
        val convert = task.copy(format = checkNotNull(QualityPreference.MP3_320.request(sizes, "pt-BR")))
        assertEquals(mp3, convert.resolveQuality(alternative).format)
        assertEquals(audio, plain.resolveQuality(alternative).format)
        assertThrows(IllegalStateException::class.java) { convert.resolveQuality(alternative.copy(additional = emptyList())) }
        assertThrows(IllegalStateException::class.java) { plain.resolveQuality(alternative.copy(formats = listOf(mp3))) }
    }

    @Test fun aConfirmedRequestSurvivesTheSheetUntilTheServiceJoins() = runBlocking {
        withTimeout(5000) {
            val clients = NativeRequests()
            assertNull(clients.retain(url, 0, "A"))
            val start = CompletableDeferred<Unit>()
            val finish = CompletableDeferred<Media>()
            val sheet = async { clients.load(url, 0, "A") { start.complete(Unit); finish.await() } }
            start.await()
            val hold = checkNotNull(clients.retain(url, 0, "A"))
            assertNull(clients.retain(url, 0, "B"))
            sheet.cancelAndJoin()
            val service = async(start = CoroutineStart.UNDISPATCHED) {
                task.resolveQuality(clients.load(url, 0, "A") { error("duplicate inspection") })
            }
            finish.complete(source)
            assertEquals(actual, service.await().format)
            hold.close()
            hold.close()
            assertNull(clients.retain(url, 0, "A"))
        }
    }

    @Test fun pausingBeforeServiceStartClosesTheLastReader() = runBlocking {
        withTimeout(5000) {
            val clients = NativeRequests()
            val ready = CompletableDeferred<Unit>()
            val stopped = CompletableDeferred<Unit>()
            val sheet = async {
                clients.load(url, 0, "A") {
                    ready.complete(Unit)
                    try { awaitCancellation() } finally { stopped.complete(Unit) }
                }
            }
            ready.await()
            val hold = checkNotNull(clients.retain(url, 0, "A"))
            sheet.cancelAndJoin()
            assertFalse(stopped.isCompleted)
            hold.close()
            stopped.await()
            assertNull(clients.retain(url, 0, "A"))
        }
    }
}
