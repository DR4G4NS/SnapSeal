package org.snapseal.nativeapp

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NativePlanTest {
    @get:Rule val files = TemporaryFolder()
    private val page = "https://example.org/watch?id=42"
    private val route = "native-social"
    private fun source(id: String) = Source("https://cdn.example.org/$id", emptyMap(), "https")

    private fun movie(suffix: String = "", page: String = this.page, index: Int = 0): Media {
        fun stream(key: String, height: Int = 0, audio: Boolean = false): NativeStream {
            val id = key + suffix
            return NativeStream(id, source(id), if (audio) "m4a" else "mp4", height,
                if (audio) 230L else 1500L, !audio, audio || height < 720)
        }
        val assets = listOf(stream("high", 1080), stream("hd", 720), stream("low", 360), stream("original"),
            stream("es", audio = true), stream("en", audio = true))
        val options = assets.take(4).map {
            val size = if (it.height > 0) "${it.height}p" else "Original"
            Format("$size · MP4", it.id + if (it.audio) "" else "+es$suffix", false,
                pageSource = route, playlistIndex = index)
        } + Format("M4A · 128 kbps", "es$suffix", true, pageSource = route, playlistIndex = index)
        return Media(Clip(page, "Demo", seconds = 60, itemIndex = index, pageSource = route),
            options, listOf(assets.first().source), nativeStreams = assets.associateBy { it.id },
            tracks = listOf("es", "en").map { AudioTrack(it, it, source(it + suffix), it + suffix, "M4A") },
            subtitles = listOf(Subtitle("es", "Español", source("text.vtt").url)))
    }

    @Test fun expiredVideoAndAudioIdsKeepHeightLanguageCaptionAndEntry() {
        val initial = movie("-1", index = 2)
        val renewed = movie("-2", index = 2)
        val format = initial.formats[1].withOptions(initial.tracks[1], initial.subtitles.single())!!
        val plan = checkNotNull(renewed.nativePlan(format, true))
        assertTrue(plan.split)
        assertEquals(1730, plan.estimatedBytes)
        assertEquals("hd-2", plan.primary.id)
        assertEquals("en-2", plan.second?.id)
        assertEquals("es", plan.captions?.language)
        assertNull(renewed.nativePlan(format.copy(playlistIndex = 1), true))
        assertNull(renewed.nativePlan(format.copy(pageSource = "native-else"), true))
        assertNull(renewed.copy(tracks = renewed.tracks.take(1)).nativePlan(format, true))
        assertNull(renewed.copy(subtitles = emptyList()).nativePlan(format, true))
        assertNull(renewed.nativePlan(format.copy(autoSubtitle = true), true))
        assertNull(renewed.nativePlan(format, false))
        assertNull(renewed.nativePlan(format.copy(label = "1440p · MP4"), true))
        assertNull(renewed.copy(formats = renewed.formats + renewed.formats[1]).nativePlan(format, true))
    }

    @Test fun batchCeilingPrefersExplicitHeightsAndNeverExceedsItsLimit() {
        val media = movie()
        fun selected(height: Int, convert: Boolean) = media.nativePlan(batchFormats(convert)
            .single { it.label == "Hasta ${height}p" }, convert)
        assertEquals(720, selected(720, true)?.primary?.height)
        assertEquals(360, selected(720, false)?.primary?.height)
        assertEquals(360, selected(480, true)?.primary?.height)
        assertEquals(0, selected(144, true)?.primary?.height)
        assertEquals(1080, media.nativePlan(batchFormats(true).first(), true)?.primary?.height)
        val audio = batchFormats(true).first { it.mp3 }
        val conversion = media.nativePlan(audio, true)
        assertEquals("mp3", conversion?.convertTo)
        assertEquals("es", conversion?.primary?.id)
        assertNull(media.nativePlan(audio, false))
        assertNull(media.nativePlan(audio.copy(mp3 = false, conversion = "unsafe"), true))
        assertNull(media.copy(clip = media.clip.copy(live = true)).nativePlan(audio, true))
    }

    @Test fun audioConversionChoosesTheSmallestMuxedStreamIfThereIsNoAudioTrack() {
        val available = movie()
        val media = available.copy(formats = available.formats.drop(2).take(2),
            nativeStreams = available.nativeStreams.filterKeys { it == "original" || it == "low" })
        val choice = batchFormats(true).first { it.conversion == "opus" }
        assertEquals("low", media.nativePlan(choice, true)?.primary?.id)
        assertNull(media.nativePlan(batchFormats(true).first { it.selector == "ba" }, true))
    }

    @Test fun singleUseOffersHaveAClockBoundAndNeverCrossPrivacyOrEntryBoundaries() {
        var at = 10L
        val clock = 1_800_000_000_000L
        val offers = NativeOffers({ at }, { clock }, null)
        val one = movie(index = 1)
        val two = movie(index = 2)
        offers.remember(one.copy(parts = listOf(one, two)), false)
        assertNull(offers.take(page, two.formats.first(), true))
        assertNull(offers.take(page, two.formats.first().copy(pageSource = ""), false))
        assertEquals(2, offers.take(page, two.formats.first(), false)?.clip?.itemIndex)
        assertNull(offers.take(page, two.formats.first(), false))
        at += 60_000
        assertNull(offers.take(page, one.formats.first(), false))
        val excluded = listOf("https://example.org/private/1", "https://example.org/a?session=q",
            NativeMature.homes.values.first(), "https://example.org/show#access_token=q")
        for (address in excluded) {
            val item = movie(page = address)
            offers.remember(item, false)
            assertNull(offers.take(address, item.formats.first(), false))
        }
        val expiring = movie("?expires=1800000007")
        offers.remember(expiring, false)
        assertNull(offers.take(page, expiring.formats.first(), false))
    }

    @Test fun aPausedOfferRetainsNeitherExtraLifetimeNorVisibilityToOtherJobs() {
        var at = 0L
        var time = 1_800_000_000_000L
        val cache = NativeOffers({ at }, { time }, null)
        val media = movie()
        val format = media.formats.first()
        fun claim(task: String = "job", option: Format = format, policy: String = "es", restricted: Boolean = false) =
            cache.claim(page, option, restricted, policy, task)
        cache.remember(media, false, "es")
        val active = checkNotNull(claim())
        at = 25_000L
        active.onPause()
        assertNull(cache.recent(page, 0, false, "es"))
        assertNull(cache.take(page, format, false, "es"))
        assertNull(claim("other"))
        assertNull(claim(option = format.copy(audioLanguage = "en")))
        assertNull(claim(policy = "pt"))
        assertNull(claim(restricted = true))
        val resumed = checkNotNull(claim())
        assertSame(media, resumed.media)
        assertNull(claim())
        at = 59_999
        resumed.onPause()
        checkNotNull(claim()).onPause()
        at++
        assertNull(claim())

        val expiring = movie("?expires=1800000015")
        cache.remember(expiring, false, "es")
        val held = checkNotNull(claim(option = expiring.formats.first()))
        time += 5000
        held.onPause()
        assertNull(claim(option = expiring.formats.first()))
    }

    @Test fun pausedAndFreshSelectionsAreIndependentAndInvalidatedOnRemovalOrPolicyChange() {
        val cache = NativeOffers(scope = null)
        val first = movie()
        val second = movie("-fresh")
        fun claim() = cache.claim(page, first.formats.first(), false, "", "job")
        cache.remember(first, false)
        val active = checkNotNull(claim())
        cache.remember(second, false)
        active.onPause()
        assertSame(second, cache.recent(page, 0, false, ""))
        val renewed = checkNotNull(claim())
        assertSame(first, renewed.media)
        renewed.onPause()
        cache.forgetTask("job")
        assertSame(second, claim()?.media)
        assertNull(claim())

        cache.remember(first, false)
        val old = checkNotNull(claim())
        cache.clear()
        old.onPause()
        assertNull(claim())
        cache.remember(first, false)
        checkNotNull(cache.claim(page, first.formats.first(), false, "", null)).onPause()
        assertNull(claim())
    }

    @Test fun galleryOffersAndPolicyAreInvalidatedAtTheRightBoundary() {
        var at = 10L
        var time = 1_800_000_000_000L
        val cache = NativeOffers({ at }, { time }, null)
        val first = movie(index = 1)
        val second = movie(index = 2)
        cache.remember(first.copy(parts = listOf(first, second)), false, "es")
        assertEquals(2, cache.recent(page, 0, false, "es")?.parts?.size)
        assertNull(cache.recent(page, 0, true, "es"))
        assertNull(cache.recent(page, 1, false, "pt-BR"))
        assertSame(second, cache.take(page, second.formats.first(), false, "es"))
        assertNull(cache.recent(page, 0, false, "es"))
        assertNull(cache.recent(page, 2, false, "es"))
        assertSame(first, cache.recent(page, 1, false, "es"))
        cache.clear()
        assertNull(cache.recent(page, 1, false, "es"))

        val youtube = "https://www.youtube.com/watch?v=abcdefghijk"
        val safe = movie(page = youtube)
        cache.remember(safe, false)
        at += 179_999L
        assertSame(safe, cache.recent(youtube, 0, false, ""))
        at++
        assertNull(cache.recent(youtube, 0, false, ""))
        val expiring = movie("/expire/1800000072/watch?exp=1800000030000")
        cache.remember(expiring, false)
        time += 19_999L
        assertSame(expiring, cache.recent(page, 0, false, ""))
        time++
        assertNull(cache.recent(page, 0, false, ""))
    }

    @Test fun picturesOnTheParentAlsoExpireAMixedGalleryWithoutDiscardingValidVideos() {
        var time = 1_800_000_000_000L
        val cache = NativeOffers({ 0L }, { time }, null)
        val first = movie(index = 1)
        val second = movie(index = 3)
        val still = Clip(page, "Foto", cover = source("photo.jpg?exp=1800000015").url, itemIndex = 2)
        val mixed = first.copy(parts = listOf(first, second), photos = listOf(still))
        cache.remember(mixed, false)
        time += 4_999L
        assertSame(mixed, cache.recent(page, 0, false, ""))
        time++
        assertNull(cache.recent(page, 0, false, ""))
        cache.remember(mixed, false)
        assertNull(cache.recent(page, 0, false, ""))
        assertSame(first, cache.recent(page, 1, false, ""))
        assertSame(second, cache.recent(page, 3, false, ""))
    }

    @Test fun aClockResetAndTheNinthPageEvictOldOffers() {
        var elapsed = 1234L
        val cache = NativeOffers({ elapsed }, { 1_800_000_000_000L }, null)
        for (i in 0..8) cache.remember(movie(page = page + i), false)
        assertNull(cache.recent(page + 0, 0, false, ""))
        assertNotNull(cache.recent(page + 1, 0, false, ""))
        assertNotNull(cache.recent(page + 8, 0, false, ""))
        elapsed = 2L
        assertNull(cache.recent(page + 8, 0, false, ""))
    }

    @Test fun metadataEscapesUntrustedTextAndUsesAdjacentChapterOffsets() {
        val dir = files.newFolder()
        val clip = Clip(page, "x=y;z\n#title", "A\\B", seconds = 9)
        val tags = checkNotNull(writeChapters(dir, clip, listOf(Chapter("last", 2500),
            Chapter("duplicate", 2500), Chapter("ignored", -10), Chapter("ignored", 9000),
            Chapter("first", 0))))
        val text = tags.readText()
        assertTrue("title=x\\=y\\;z \\#title\n" in text)
        assertTrue("artist=A\\\\B\n" in text)
        assertTrue("START=0\nEND=2500\ntitle=first\n" in text)
        assertTrue("START=2500\nEND=9000\ntitle=last\n" in text)
        assertFalse("ignored" in text || "duplicate" in text)
    }
}
