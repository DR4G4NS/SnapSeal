package org.snapseal.nativeapp

import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ProgressiveOfferTest {
    private val id = "aqz-KE-bpKQ"
    private val watch = "https://www.youtube.com/watch?v=$id"
    private val short = "https://www.youtube.com/shorts/$id"
    private val music = "https://music.youtube.com/watch?v=$id"
    private val file = "https://media.googlevideo.com/videoplayback?id=test"
    private val valid = NativeProbe(NativeKind("mp4", false), 723_406L, "\"strong-tag\"")

    private suspend fun fixture(
        page: String, convert: Boolean = true, asset: String = file, length: Long = 0L
    ): Media {
        val descriptor = JSONObject().put("format_id", "18").put("protocol", "https")
            .put("url", asset).put("ext", "mp4").put("height", 360)
            .put("width", 640).put("qualityLabel", "360p")
            .put("vcodec", "avc1.4d401e").put("acodec", "mp4a.40.2")
        if (length > 0) descriptor.put("filesize", length)
        val doc = JSONObject().put("formats", JSONArray().put(descriptor))
            .put("title", "Ejemplo").put("duration", 12)
        return checkNotNull(NativeResolver(convert, false).normalize(page, doc, "native-youtube", 0))
    }

    private suspend fun muxedHls(
        ended: Boolean?, audioCodec: Boolean = true, site: String = "www.youtube.com"
    ): Media {
        val address = "https://$site/api/manifest/test.m3u8"
        val doc = JSONObject().put("title", "Demo").put("duration", 6)
            .put("formats", JSONArray().put(JSONObject().put("format_id", "hls")
                .put("url", address).put("protocol", "m3u8_native").put("ext", "mp4")))
        val manifest = NativeManifests { source ->
            assertEquals(site == "www.youtube.com", source.headers["YouTube-Restrict"] == "Strict")
            val text = """
                #EXTM3U
                #EXT-X-STREAM-INF:BANDWIDTH=500000,RESOLUTION=640x360,CODECS="avc1.4d401e,mp4a.40.2"
                a.m3u8
                #EXT-X-STREAM-INF:BANDWIDTH=1100000,RESOLUTION=1280x720,CODECS="avc1.4d401f,mp4a.40.2"
                b.m3u8
            """.trimIndent()
            parseNativeHls(text, source.url).formats(source.headers).onEach {
                if (ended != null) it.put("is_live", !ended).put("duration", if (ended) 6 else 0)
                if (!audioCodec) it.remove("acodec")
            }
        }
        return checkNotNull(NativeResolver(true, true, manifests = manifest)
            .normalize(watch, doc, "native-youtube", 0))
    }

    @Test fun aFinishedMuxedTableCanRemainNativeAndStillOfferExpansion() = runBlocking {
        for (site in listOf("www.youtube.com", "media.example.org")) {
            val table = muxedHls(true, site = site)
            assertTrue(table.muxedHlsVod)
            val ready = checkNotNull(table.readyProgressive(true, true, true) { _, _ -> error("No MP4 probe") })
            assertTrue(ready.canExpandFormats)
            assertEquals(2, ready.formats.count { !it.audio })
            assertTrue((ready.formats + ready.additional).all { ready.nativePlan(it, true)?.primary?.hls == true })
        }
    }

    @Test fun theShortPathNeedsAnEndedManifestAnAudioCodecAndUsableLocalTools() = runBlocking {
        for (media in listOf(muxedHls(false), muxedHls(null), muxedHls(true, audioCodec = false))) {
            assertFalse(media.muxedHlsVod)
            assertNull(media.readyProgressive(true, true, true) { _, _ -> error("No MP4 probe") })
        }
        assertNull(muxedHls(true).readyProgressive(false, true, true))
    }

    @Test fun onlyIndividualWatchesShortsAndSongsCanAskForAdditionalFormats() {
        for (url in listOf(watch, short, music, "https://youtu.be/$id")) {
            assertTrue(url, singleProgressivePage(url, 0))
            assertFalse(singleProgressivePage(url, 2))
        }
        for (url in listOf("$short?s=foo", "$watch&list=other", "$music&list=other",
                "$watch#time", "https://www.youtube.com/live/$id", "https://www.youtube.com/embed/$id",
                "https://example.org/watch?v=$id")) assertFalse(url, singleProgressivePage(url, 0))
    }

    @Test fun singleFileIsNotTheWholeTableIfOtherChoicesAreAdvertised() = runBlocking {
        val media = fixture(watch)
        val file = YouTubePreview(0, 2345, mapOf(360 to 12345L))
        assertTrue(media.coversPublicChoices(null))
        assertTrue(media.coversPublicChoices(file))
        assertFalse(media.coversPublicChoices(file.copy(audioBytes = 4000L)))
        assertFalse(media.coversPublicChoices(file.copy(videoBytes = file.videoBytes + (1080 to 64000L))))
        assertFalse(media.coversPublicChoices(file.copy(videoBytes = mapOf(240 to 6300L))))
    }

    @Test fun aSharedShortOrSongKeepsItsUrlWhenReusingAndConsumingTheNativeOffer() = runBlocking {
        val cache = NativeOffers(scope = null)
        for ((page, alias) in listOf(short to "$short?si=shared", music to "$music&feature=share")) {
            val key = inspectionAddress(alias)
            val media = checkNotNull(fixture(page).readyProgressive(true, true, false) { _, _ -> valid })
            cache.remember(media, false, "es")
            val selected = checkNotNull(cache.recent(key, 0, false, "es")).requestedAt(alias)
            assertEquals(alias, selected.clip.url)
            assertTrue(selected.canExpandFormats)
            assertTrue(singleProgressivePage(selected.clip.url, selected.clip.itemIndex))
            assertSame(media.nativeStreams, selected.nativeStreams)
            assertNull(cache.recent(watch, 0, false, "es"))
            val format = selected.formats.single { !it.audio }
            assertSame(media, cache.take(key, format, false, "es"))
            assertNull(cache.recent(page, 0, false, "es"))
        }
    }

    @Test fun oneMediaHeaderResolvesEveryLocalChoiceAndKeepsTheNativeQueueKey() = runBlocking {
        for (page in listOf(watch, short, music)) {
            val media = fixture(page)
            var count = 0
            val basic = checkNotNull(media.readyProgressive(true, true, false) { source, ext ->
                assertEquals(file, source.url)
                assertEquals("mp4", ext)
                count++
                valid
            })
            assertTrue(basic.canExpandFormats)
            assertEquals(1, count)
            val video = basic.formats.single { !it.audio }
            assertEquals(valid.length, video.bytes)
            assertTrue((basic.formats + basic.additional).any { it.mp3 })
            for (format in basic.formats + basic.additional) {
                val plan = checkNotNull(basic.nativePlan(format, true))
                assertEquals("native-youtube", format.pageSource)
                assertEquals(valid.rangeTag, plan.primary.rangeTag)
                assertEquals(valid.length, plan.primary.size)
            }
            val transfer = Transfer(UUID.randomUUID().toString(), "Test", page, video)
            val restored = Transfer.decode(transfer.encode())
            assertEquals("native-youtube", restored.format.pageSource)
            assertNotNull(media.nativePlan(restored.format, true))
            assertFalse(transfer.encode().toString().contains(file))
            assertFalse(transfer.encode().toString().contains("strong-tag"))
        }
    }

    @Test fun pureKotlinBuildNeverOffersExpansionOrSendsRestrictionHeadersToACdn() = runBlocking {
        val media = fixture(short, convert = false)
        val basic = checkNotNull(media.readyProgressive(false, false, true) { source, _ ->
            assertFalse(source.headers.containsKey("YouTube-Restrict"))
            valid
        })
        assertFalse(basic.canExpandFormats)
        assertEquals("native-youtube", basic.clip.pageSource)
        val site = fixture(watch, asset = "https://www.youtube.com/videoplayback?id=1")
        assertNotNull(site.readyProgressive(true, true, true) { source, _ ->
            assertEquals("Strict", source.headers["YouTube-Restrict"])
            valid
        })
    }

    @Test fun anEmbeddedPlayerCannotAdvertiseARejectedFileOrRetryAnotherProvider() = runBlocking {
        val doc = JSONObject().put("extractor", "youtube")
        val media = fixture("https://blog.4shared.com/about/")
        val page = media.copy(clip = media.clip.copy(pageSource = "native-manual-123"))
        var calls = 0
        val error = runCatching {
            page.checkedEmbeddedPlayers(doc, false) { _, _ ->
                calls++
                throw NativeHttpError(403)
            }
        }.exceptionOrNull()
        assertTrue(error is NativeHttpError && error.refused)
        assertEquals(1, calls)
        val measured = page.checkedEmbeddedPlayers(doc, false) { _, _ -> valid }
        assertEquals(valid.length, measured.formats.first { !it.audio }.bytes)
        assertEquals("native-manual-123", measured.clip.pageSource)
        assertFalse(measured.canExpandFormats)
        val different = doc.put("extractor", "NativeMusic")
        assertSame(page, page.checkedEmbeddedPlayers(different, false) { _, _ -> error("wrong provider") })
    }

    @Test fun embedAlbumBindsThePlayerToItsOriginalPositionWithOnlyOneReadPerTrack() = runBlocking {
        val media = fixture(watch)
        val a = media.copy(clip = media.clip.copy(itemIndex = 2))
        val b = media.copy(clip = media.clip.copy(itemIndex = 5))
        val doc = JSONObject().put("entries", JSONArray()
            .put(JSONObject().put("extractor", "youtube").put("playlist_index", 2))
            .put(JSONObject().put("extractor", "NativeMusic").put("playlist_index", 5)))
        var calls = 0
        val result = a.copy(parts = listOf(a, b)).checkedEmbeddedPlayers(doc, false) { _, _ ->
            calls++
            valid
        }
        assertEquals(1, calls)
        assertEquals(valid.length, result.formats.first { !it.audio }.bytes)
        assertEquals(valid.length, result.parts[0].formats.first { !it.audio }.bytes)
        assertSame(b, result.parts[1])
        assertSame(b, b.checkedEmbeddedPlayers(doc, false) { _, _ -> error("wrong index") })
    }

    @Test fun nativeOnlyChecksSilentFilesWithoutPretendingTheyHaveSoundOrExtraFormats() = runBlocking {
        val media = fixture(short, convert = false)
        val silent = media.copy(nativeStreams = media.nativeStreams.mapValues { it.value.copy(audio = false) })
        val result = silent.checkedNativePage(false) { _, _ -> valid }
        assertFalse(result.canExpandFormats)
        assertFalse(result.nativeStreams.values.single().audio)
        assertEquals(valid.length, result.nativeStreams.values.single().size)
        val failure = runCatching {
            silent.checkedNativePage(false) { _, _ -> valid.copy(kind = NativeKind("m4a", true)) }
        }.exceptionOrNull()
        assertEquals(NO_PUBLIC_FORMATS, failure?.message)
        val hls = silent.copy(nativeStreams = silent.nativeStreams.mapValues {
            it.value.copy(source = it.value.source.copy(protocol = "m3u8_native"))
        })
        assertSame(hls, hls.checkedNativePage(false) { _, _ -> error("manifest already checked") })
    }

    @Test fun neverAdvertiseAnAudioOnlyResponseLiveOrMismatchedFileAsAVideo() = runBlocking {
        val media = fixture(short, length = valid.length)
        assertNull(media.readyProgressive(true, true, false) { _, _ ->
            valid.copy(kind = NativeKind("m4a", true))
        })
        assertNull(media.readyProgressive(true, true, false) { _, _ ->
            valid.copy(kind = NativeKind("webm", false))
        })
        val exact = media.copy(nativeStreams = media.nativeStreams.mapValues {
            it.value.copy(declaredLength = true, size = valid.length)
        })
        assertNull(exact.readyProgressive(true, true, false) { _, _ -> valid.copy(length = 100) })
        for (unusable in listOf(media.copy(parts = listOf(media)), media.copy(clip = media.clip.copy(live = true)),
                media.copy(clip = media.clip.copy(pageSource = "")), media.copy(nativeStreams = emptyMap()),
                media.copy(nativeStreams = media.nativeStreams.mapValues { it.value.copy(audio = false) }))) {
            assertNull(unusable.readyProgressive(true, true, false) { _, _ -> error("unexpected probe") })
        }
    }
}
