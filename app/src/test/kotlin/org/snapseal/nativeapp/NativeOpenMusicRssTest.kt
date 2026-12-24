package org.snapseal.nativeapp

import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** An in-memory publisher feed. No URLs below are requested from the network. */
class NativeOpenMusicRssTest {
    private val page = "https://play.anghami.com/episode/42851"
    private val origin = requireNotNull(NativeOpenMusic.link(page))
    private val feed = "https://podcasts.example.org/show/main.xml"
    private val track = "https://podcasts.example.org/episodes/ocean.mp3"
    private val other = "https://podcasts.example.org/episodes/other.mp3"
    private val ownFeed = "https://play.anghami.com/podcast/331/feed"
    private val ownFile = "https://media.anghami.com/podcasts/ocean.m4a"

    private fun episode(feedUrl: String = feed) = JSONObject().put("@type", "PodcastEpisode").put("name", "Bajo el mar")
        .put("url", page).put("publisher", JSONObject().put("name", "Museo").put("url", "https://podcasts.example.org/"))
        .put("identifier", JSONObject().put("@type", "PropertyValue").put("propertyID", "guid")
            .put("value", "public-episode-9"))
        .put("partOfSeries", JSONObject().put("@type", "PodcastSeries")
            .put("webFeed", JSONObject().put("@type", "DataFeed").put("url", feedUrl)))
    private fun html(record: JSONObject = episode(), extra: String = "") = """<html><head>
        <link rel="canonical" href="$page">$extra<script type="application/ld+json">$record</script>
        </head><body></body></html>"""
    private fun item(target: String = track, key: String = "public-episode-9", title: String = "Bajo el mar") =
        """<item><guid isPermaLink="false">$key</guid><link>https://podcasts.example.org/show/$key</link>
           <title>$title</title><itunes:duration>10:05</itunes:duration>
           <enclosure url="$target" length="12734655" type="audio/mpeg"/></item>"""
    private fun rss(items: String = item()) = """<?xml version="1.0" encoding="UTF-8"?>
        <rss version="2.0" xmlns:itunes="http://www.itunes.com/dtds/podcast-1.0.dtd">
        <channel><title>Planeta Azul</title>$items</channel></rss>"""
    private suspend fun card(source: String, xml: String, expectFeed: Boolean = true): OpenMusicPage {
        val visited = mutableListOf<String>()
        val result = NativeOpenMusic.read(origin) { address, count, headers, allow ->
            visited += address
            assertEquals(setOf("Accept"), headers.keys)
            assertTrue(allow(address))
            if (address == page) {
                assertEquals(4_000_000, count)
                assertTrue(headers.getValue("Accept").contains("html"))
                source
            } else {
                assertTrue(count in 1..1_500_000)
                assertEquals(feed, address)
                assertTrue(headers.getValue("Accept").contains("rss"))
                assertFalse(allow("$feed?other=1"))
                assertFalse(allow("https://podcasts.example.org/show/next.xml"))
                assertFalse(allow("https://example.org/feed.xml"))
                xml
            }
        }
        assertEquals(if (expectFeed) listOf(page, feed) else listOf(page), visited)
        return requireNotNull(result)
    }

    @Test fun oneExplicitFeedAndOneMatchingEnclosureServeTheEpisodeAndQueue() = runBlocking {
        val earlier = item(other, "public-episode-8", "Otra pieza")
        val data = card(html(), rss(earlier + item()))
        assertNull(data.episodeFeed)
        assertEquals("Museo", data.artist)
        assertEquals(605, data.seconds)
        assertEquals(track, data.downloads.single().url)
        assertEquals(12_734_655L, data.downloads.single().bytes)
        val metadata = NativeOpenMusic.extract(page) { data }
        assertEquals(12_734_655L, metadata.getJSONArray("formats").getJSONObject(0).getLong("filesize"))
        val media = requireNotNull(NativeResolver(false, false).normalize(page, metadata, "native-public", 0))
        assertEquals(page, media.clip.url)
        assertEquals(track, media.streams.single().url)
        assertEquals(track, media.nativePlan(media.formats.single(), false)?.primary?.source?.url)
    }

    @Test fun anAlternateFeedCanBindAnItemByItsExactEpisodeLink() = runBlocking {
        val record = episode().apply { remove("identifier"); remove("partOfSeries"); remove("publisher") }
        val source = html(record, """<link rel="alternate" type="application/rss+xml" href="$ownFeed">""")
        val item = """<item><link>$page</link><title>Bajo el mar</title>
            <enclosure url="$ownFile" length="4725803" type="audio/mp4"/></item>"""
        val calls = mutableListOf<String>()
        val result = NativeOpenMusic.read(origin) { address, _, _, _ ->
            calls += address
            if (address == page) source else rss(item)
        }
        assertEquals(listOf(page, ownFeed), calls)
        assertEquals(ownFile, result?.downloads?.single()?.url)
    }

    @Test fun metadataAndTitlesAloneNeverSelectAnEnclosure() = runBlocking {
        val source = html()
        val ref = "https://podcasts.example.org/show/public-episode-9"
        for (body in listOf(item(key = "other"), item() + item(), item(title = "Otra pieza"),
            item() + item(track, "other"), item().replace(ref, page + "9"),
            item().replace("10:05", "9:88"), item().replace("</item>", "<itunes:episodeType>trailer</itunes:episodeType></item>"),
            item().replace("12734655", "0"), item().replace("audio/mpeg", "video/mp4"),
            item().replace("audio/mpeg", "application/x-msdownload"),
            item().replace("</item>", """<enclosure url="$other" type="audio/mpeg" length="12063754"/></item>"""))) {
            assertNull(card(source, rss(body)).downloadDocument())
        }
        val wrongDuration = html(episode().put("duration", "PT60M"))
        assertNull(card(wrongDuration, rss()).downloadDocument())
        val noGuid = html(episode().apply { remove("identifier") })
        assertNull(card(noGuid, rss()).downloadDocument())
    }

    @Test fun signedPreviewCrossOriginAndMalformedSourcesNeverEnterTheQueue() = runBlocking {
        for (link in listOf("$track?token=example", "$track#part", track.replace("/episodes/", "/preview/"),
            track.replace("podcasts.", "media."), track.replace("https://", "http://"),
            track.replace(".mp3", ".html"), track.replace("/episodes/", "/api/"))) {
            assertNull(card(html(), rss(item(link))).downloadDocument())
        }
        for (bad in listOf("<html></html>", "<!DOCTYPE rss>" + rss(),
            rss().replace("<item>", """<item xml:base="https://another.example.org/">"""),
            rss().replace("version=\"2.0\"", "version=\"1.0\""))) {
            assertNull(card(html(), bad).downloadDocument())
        }
    }

    @Test fun unsafeFeedPrivateSourcesAndAmbiguousReferencesMakeNoExtraRequests() = runBlocking {
        val alternate = """<link rel="alternate" type="application/rss+xml" href="$ownFeed">"""
        // Android's JSONObject can escape slashes. Vary the URL before serialization.
        for (source in listOf(html(episode("$feed?signature=demo")),
            html(episode("https://other.example.org/feed.xml")),
            html(episode("http://podcasts.example.org/show/main.xml")),
            html(episode("https://podcasts.example.org/api/show/main.xml")),
            html(episode(), alternate), html(episode().put("isPreview", true)),
            html(episode().put("contentUrl", track)), html(episode().put("audio", JSONObject()
                .put("@type", "AudioObject").put("contentUrl", track))),
            html(episode().put("potentialAction", JSONObject().put("@type", "ListenAction").put("target", track))))) {
            assertNull(card(source, rss(), expectFeed = false).downloadDocument())
        }
        val authorized = html(episode().put("allowDownload", true).put("contentUrl", ownFile))
        assertEquals(ownFile, card(authorized, rss(), expectFeed = false).downloads.single().url)
    }

    @Test fun feedRestrictionsAndHttpFailuresAreTerminalAndNeverRetried() = runBlocking {
        for (barrier in listOf("<itunes:block>yes</itunes:block>", "<allowDownload>false</allowDownload>",
            "<media:restriction>deny</media:restriction>")) {
            val result = runCatching { card(html(), rss(item().replace("<item>", "<item>$barrier"))) }
            assertTrue(result.exceptionOrNull() is ProtectedMedia)
        }
        for (status in listOf(401, 403, 404, 410, 429, 451, 503, 0)) {
            val issue = if (status == 0) IOException("offline") else NativeHttpError(status)
            val calls = mutableListOf<String>()
            val trial = runCatching {
                NativeOpenMusic.read(origin) { address, _, _, _ ->
                    calls.add(address)
                    if (address == page) html() else throw issue
                }
            }
            assertEquals(listOf(page, feed), calls)
            when (status) {
                401, 403, 451 -> assertTrue(trial.exceptionOrNull() is ProtectedMedia)
                404, 410 -> assertNull(requireNotNull(trial.getOrThrow()).downloadDocument())
                else -> assertSame(issue, trial.exceptionOrNull())
            }
        }
    }

    @Test fun anEpisodeDenialStopsBeforeTheAdvertisedFeed() = runBlocking {
        val visits = mutableListOf<String>()
        val trial = runCatching {
            NativeOpenMusic.read(origin) { url, _, _, _ ->
                visits.add(url)
                html(episode().put("requiresSubscription", true))
            }
        }
        assertTrue(trial.exceptionOrNull() is ProtectedMedia)
        assertEquals(listOf(page), visits)
    }
}
