package org.snapseal.nativeapp

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** No account, HTTP or media. Both the publication and MP3 checks are synthetic. */
class NativeMusicSoundFormatsTest {
    private val page = "https://soundcloud.com/quartet/concert"
    private val root = "https://cf-media.sndcdn.com/concert/"
    private fun file(rate: Int, name: String = "audio-$rate.mp3", type: String = "audio/mpeg",
                     protocol: String = "progressive") = JSONObject().put("url", root + name)
        .put("preset", "public_${rate}k").put("duration", 150_000)
        .put("format", JSONObject().put("protocol", protocol).put("mime_type", type))
    private fun song(vararg files: JSONObject) = JSONObject().put("permalink_url", page).put("title", "Concert")
        .put("kind", "track").put("id", 812).put("streamable", true).put("downloadable", true)
        .put("duration", 150_000).put("media", JSONObject().put("transcodings", JSONArray(files.toList())))
    private fun document(song: JSONObject) =
        """<script>window.__sc_hydration=[{"hydratable":"sound","data":$song}];</script>"""
    private fun sample(item: MusicRecording) = MusicMp3(150, 125L * 150 * item.bitrate)
    private suspend fun read(row: JSONObject, inspect: suspend (MusicRecording) -> MusicMp3? = ::sample): JSONObject {
        var requests = 0
        val result = NativeMusic.resolve(page, true, { url, _, _, _ ->
            assertEquals(page, url)
            requests++
            document(row)
        }, inspect)
        assertEquals(1, requests)
        return checkNotNull(result)
    }
    private fun JSONObject.formats() = getJSONArray("formats").items()
    private suspend fun normalized(item: JSONObject) =
        checkNotNull(NativeResolver(false, false).normalize(page, item, "native-music", 0))

    @Test fun directFormatsAreLabelledAndTransferredAtTheirOwnRatesWithoutConversion(): Unit = runBlocking {
        val checks = mutableListOf<Int>()
        val high = file(192)
        val doc = read(song(file(64), file(128), high, file(48), high,
            file(256, "other.m3u8", "audio/mpeg", "hls"),
            file(320, "short.mp3").put("duration", 30_000))) {
            checks += it.bitrate
            sample(it)
        }
        assertEquals(listOf(192, 128, 64), checks)
        assertEquals(3, doc.formats().map { it.text("format_id") }.distinct().size)
        assertFalse(doc.optBoolean("snap_preview"))
        val item = normalized(doc)
        val direct = item.formats + item.additional
        assertEquals(listOf("MP3 · 192 kbps", "MP3 · 128 kbps", "MP3 · 64 kbps"), direct.map { it.label })
        for ((choice, rate) in direct.zip(checks)) {
            val plan = checkNotNull(item.nativePlan(choice, false))
            assertTrue(choice.selector.matches(Regex("music-sc-file-[0-9a-f]{16}")))
            assertTrue(plan.primary.direct && plan.primary.audio && !plan.primary.video)
            assertEquals("", plan.convertTo)
            assertEquals(125L * 150 * rate, plan.estimatedBytes)
            assertEquals("${root}audio-$rate.mp3", plan.primary.source.url)
        }
    }

    @Test fun exactFileSurvivesReorderButNotAReplacementTrackPreviewOrChangedPath(): Unit = runBlocking {
        val first = normalized(read(song(file(128), file(192))))
        val saved = first.additional.single().forClip(first.clip)
        val refreshed = normalized(read(song(file(192), file(128), file(64))))
        assertEquals("${root}audio-128.mp3", refreshed.nativePlan(saved, false)?.primary?.source?.url)
        val legacy = saved.copy(selector = "music-sc-mp3")
        assertEquals("${root}audio-128.mp3", refreshed.nativePlan(legacy, false)?.primary?.source?.url)
        for (changed in listOf(song(file(128, "different.mp3")), song(file(128)).put("id", 813),
            song(file(128)).put("policy", "SNIP"), song(file(128)).apply { remove("id") })) {
            val now = normalized(read(changed))
            assertNull(now.nativePlan(saved, false))
        }
        assertNull(normalized(read(song(file(96)))).nativePlan(legacy, false))
    }

    @Test fun legacyMp3RejectsAnExactSizeChangeButNotAnUnknownOrEstimatedSize(): Unit = runBlocking {
        val old = normalized(read(song(file(128)).apply { remove("id") }))
        val saved = old.formats.single().forClip(old.clip)
        assertEquals("music-sc-mp3", saved.selector)
        assertEquals(2_400_000L, saved.bytes)
        assertNotNull(old.nativePlan(saved, false))
        val fresh = normalized(read(song(file(128))))
        assertNotNull(fresh.nativePlan(saved, false))
        val shorter = normalized(read(song(file(128))) { MusicMp3(30, 480_000) })
        assertNull(shorter.nativePlan(saved, false))
        val changed = normalized(read(song(file(128))) { MusicMp3(150, saved.bytes + 1) })
        assertNull(changed.nativePlan(saved, false))
        assertNotNull(changed.nativePlan(saved.copy(bytes = 0), false))
        val stillLegacy = normalized(read(song(file(128)).apply { remove("id") }) { MusicMp3(150, saved.bytes + 1) })
        assertNull(stillLegacy.nativePlan(saved, false))
        val differentRate = normalized(read(song(file(96)).apply { remove("id") }) { MusicMp3(150, saved.bytes) })
        assertNull(differentRate.nativePlan(saved, false))
        val estimate = read(song(file(128))) { MusicMp3(150, 0) }
        assertNotNull(normalized(estimate).nativePlan(saved, false))
        estimate.formats().single().put("filesize_approx", saved.bytes + 123)
        val approximate = checkNotNull(normalized(estimate).nativePlan(saved, false))
        assertFalse(approximate.primary.declaredLength)
        assertEquals(saved.bytes + 123, approximate.primary.size)
    }

    @Test fun omittedOrConflictingIdentityAndUnclearPermissionsDoNotEnableMultipleProbes(): Unit = runBlocking {
        for (key in listOf("id", "downloadable")) {
            val row = song(file(128), file(64)).apply { remove(key) }
            val result = read(row) {
                assertEquals(128, it.bitrate)
                sample(it)
            }
            assertEquals(1, result.formats().size)
        }
        val rejected = song(file(128), file(64)).put("downloadable", false)
        assertThrows(ProtectedMedia::class.java) {
            runBlocking { read(rejected) { error("Denied file") } }
        }
        val invalid = song(file(128)).put("id", "unknown")
        assertNull(NativeMusic.resolve(page, true, { _, _, _, _ -> document(invalid) }) { error("Unknown id") })
    }

    @Test fun previewFlagsOnTheRecordFormatOrAssetAreNeverLost(): Unit = runBlocking {
        val snippet = file(256).apply { getJSONObject("format").put("isSample", true) }
        val row = read(song(file(192), snippet, file(128).put("isPreview", true),
            file(64).put("snipped", 1), file(48).put("policy", "SNIP")))
        assertEquals(192, row.formats().single().optInt("abr"))
        for (field in listOf("snipped", "isPreview", "is_preview", "isSample", "preview")) {
            val marked = read(song(file(128), file(64)).put(field, true)) { MusicMp3(28, 420_000) }
            assertTrue(marked.getBoolean("snap_preview"))
            assertEquals(28, marked.getInt("duration"))
            assertEquals(1, marked.formats().size)
        }
        val measured = read(song(file(192), file(128))) {
            assertEquals(192, it.bitrate)
            MusicMp3(30, 721_000)
        }
        assertEquals(1, measured.formats().size)
        assertTrue(measured.optBoolean("snap_preview"))
        assertEquals(30, measured.optInt("duration"))
    }

    @Test fun anAlternateMustBeUniqueCompleteAndConsistentWithItsDuration(): Unit = runBlocking {
        for (alternate in listOf(null, MusicMp3(20, 300_000), MusicMp3(190, 3_000_000),
            MusicMp3(150, 0), MusicMp3(0, 3_000_000))) {
            val result = read(song(file(192), file(128))) { if (it.bitrate == 192) sample(it) else alternate }
            assertEquals(192, result.formats().single().optInt("abr"))
        }
        val ambiguous = read(song(file(192), file(128), file(128, "other.mp3"))) {
            assertEquals(192, it.bitrate)
            sample(it)
        }
        assertEquals(1, ambiguous.formats().size)
        val conflict = read(song(file(96, "same.mp3"), file(192, "same.mp3"))) {
            assertEquals(0, it.bitrate)
            MusicMp3(150, 2_400_000)
        }
        assertFalse(conflict.formats().single().has("abr"))
    }

    @Test fun directAudioFormatsRemainDistinctAndNoProtectedOrIndirectAssetIsRequested(): Unit = runBlocking {
        val original = file(192)
        val audio = file(112, "recording.m4a", "audio/mp4")
        val opus = file(88, "recording.opus", "audio/ogg")
        val protectedCopy = file(256).put("requiresLogin", true)
        val api = file(320, "api/call.mp3")
        val indirect = file(320, "other.mp3?target=elsewhere")
        val result = read(song(audio, original, opus, protectedCopy, file(256), api, indirect)) {
            assertEquals("${root}audio-192.mp3", it.asset)
            sample(it)
        }
        assertEquals(listOf("mp3", "m4a", "opus"), result.formats().map { it.text("ext") })
        val item = normalized(result)
        assertTrue(item.formats.all { it.audio && item.nativePlan(it, false)?.primary?.direct == true })
    }

    @Test fun secondaryDenialTransportErrorOrCancellationNeverStartsTheThirdProbe(): Unit = runBlocking {
        for (failure in listOf(401, 403, 429, 451, 503).map { NativeHttpError(it) } +
            listOf(ProtectedMedia(), IOException(), CancellationException())) {
            val checks = mutableListOf<Int>()
            val result = runCatching {
                read(song(file(192), file(128), file(64))) {
                    checks += it.bitrate
                    if (it.bitrate == 128) throw failure
                    sample(it)
                }
            }
            assertEquals(listOf(192, 128), checks)
            assertEquals(failure.javaClass, result.exceptionOrNull()?.javaClass)
        }
        val result = withTimeoutOrNull(100L) {
            read(song(file(192), file(128), file(64))) {
                if (it.bitrate == 128) delay(1_000)
                sample(it)
            }
        }
        assertNull(result)
    }

    @Test fun missingAlternateOrUnknownPrimaryDurationKeepsOnlyThePrimary(): Unit = runBlocking {
        for (status in listOf(404, 410)) {
            val checks = mutableListOf<Int>()
            val result = read(song(file(192), file(128), file(64))) {
                checks += it.bitrate
                if (it.bitrate == 128) throw NativeHttpError(status)
                sample(it)
            }
            assertEquals(listOf(192, 128), checks)
            assertEquals(192, result.formats().single().getInt("abr"))
        }
        val track = song(file(192), file(128)).apply { remove("duration") }
        val result = read(track) {
            assertEquals(192, it.bitrate)
            MusicMp3(0, 804_000)
        }
        assertEquals(0, result.getInt("duration"))
        assertEquals(1, result.formats().size)
    }
}
