package org.snapseal.nativeapp

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Neutral flower clips and invented HTML only. No requests or rendered content. */
class NativeMatureSelectionTest {
    private val paths = mapOf(
        "Beeg" to "123456", "EPorner" to "video-Flower123/flower/", "Erome" to "v/Flower123",
        "Pornhub" to "view_video.php?viewkey=Flower123", "Redtube" to "123456",
        "SpankBang" to "abc123/video/flower", "Thumbzilla" to "watch/Flower123/flower",
        "Tube8" to "porn-video/flower/123456/", "XHamster" to "videos/flower-abc123",
        "XNXX" to "video-Flower123/flower", "XVideos" to "video.Flower123/flower",
        "YouPorn" to "watch/123456/flower/"
    )
    private val film = "https://media.example.org/flower.mp4"
    private val other = "https://media.example.org/other.mp4"
    private val video = """<video data-lazy-src="$film"></video>"""
    private fun address(site: String) = NativeMature.homes.getValue(site) + paths.getValue(site)
    private fun read(site: String, body: String) = NativeMature.parse(address(site),
        "<html><head><title>Flowers</title></head><body>$body</body></html>")
    private fun rows(data: JSONObject?) = checkNotNull(data).getJSONArray("formats").items()
    private fun urls(data: JSONObject?) = rows(data).map { it.text("url") }

    @Test fun videoTagsCannotReintroduceAnotherPublicationsMicrodataOnAnySite() {
        assertEquals(NativeMature.homes.keys, paths.keys)
        for (site in paths.keys) {
            val url = address(site)
            val scope = """<main itemscope itemtype="https://schema.org/VideoObject" itemid="$url">
                $video</main>"""
            val wrong = scope.replace(url, "https://different.example.org/watch/456").replace(film, other)
            assertNull(site, read(site, wrong))
            assertNull(site, read(site, scope.replace("<main", "<main itemref='other'")))
            assertEquals(site, listOf(film), urls(read(site, wrong + scope)))
            assertEquals(site, listOf(film), urls(read(site, video.replace(film, other) + scope)))
        }
    }

    @Test fun onlyTheSelectedVideoAndRelatedSourceElementsAreUsed() {
        val picked = """<video data-video-id="123456"><source data-file="$film">
            <source src="$other" data-video-id="888888"></video>"""
        val wrong = """<video src="$other" data-video-id="999999"></video>"""
        assertEquals(listOf(film), urls(read("Beeg", wrong + picked)))
        assertNull(read("Beeg", wrong))
        for (container in listOf("class='recommended'", "class='comments'", "data-recommendation",
                "data-related", "inert", "role='navigation'")) {
            assertNull(container, read("Beeg", "<div $container>$video</div>"))
        }
    }

    @Test fun nestedStructuredEncodingsCannotSilentlyChangeThePublication() {
        val record = """<script type="application/ld+json">{"@type":"VideoObject","identifier":"123456",
            "encoding":[{"contentUrl":"$other","video_id":"666666"},
            {"contentUrl":"$film","videoId":"123456","encodingFormat":"video/mp4"}]}</script>"""
        assertEquals(listOf(film), urls(read("Redtube", record)))
        assertNull(read("Redtube", record.replace("\"videoId\":\"123456\"", "\"videoId\":\"666666\"")))
    }

    @Test fun openGraphNeedsOneAddressAndAConsistentQualityDeclaration() {
        val marker = """<meta property="og:video" content="$film">
            <meta property="og:video:height" content="720">"""
        val secure = """<meta property="og:video:secure_url" content="$film">"""
        assertEquals(listOf(film), urls(read("Beeg", marker + secure)))
        assertNull(read("Beeg", marker + secure.replace(film, other)))
        assertNull(read("Beeg", marker + marker.replace("720", "1080")))
        assertNull(read("Beeg", marker + marker.replace(film, other)))
    }

    @Test fun hiddenAlbumItemsRetainSlotsButNavigationAndTemplatesDoNotCount() {
        val album = NativeMature.homes.getValue("Erome") + "a/Album123"
        val group = """<div class="media-group">$video</div>"""
        val html = """<template>$group</template><div class="recommended">$group</div>
            <div class="media-group" hidden>$video</div>
            <div class="media-group"><img src="/flower.jpg"></div>
            <div class="media-group" data-album-id="Album123">$video</div>"""
        val data = checkNotNull(NativeMature.parse(album, html))
        assertEquals(3, data.getInt("playlist_count"))
        assertEquals(3, data.getJSONArray("entries").items().single().getInt("playlist_index"))
        assertEquals(3, Metadata.post(data, album, false, 3).clip.itemIndex)
        assertNull(NativeMature.parse(album, html.replace("Album123", "Other123")))
    }

    @Test fun namedSourceArraysAndExplicitPlayerIdsTakePriorityOverUnmarkedConfigs() {
        val direct = """<script type="application/json">{"videoId":"Flower123",
            "sources":[{"src":"$film","height":720}]}</script>"""
        val unrelated = """<script type="application/json">{"sources":[{"src":"$other"}]}</script>"""
        assertEquals(listOf(film), urls(read("EPorner", unrelated + direct)))
        assertNull(read("EPorner", direct.replace("Flower123", "Other123")))
        val settings = """<script type="application/json">{"xplayerSettings":{"videoId":"abc123",
            "sources":[{"url":"$film","quality":"720p"}]}}</script>"""
        assertEquals(listOf(film), urls(read("XHamster", settings)))
        assertNull(read("XHamster", settings.replace("abc123", "def456")))
        val nested = """<script type="application/json">{"playerVars":{"videoId":"555555",
            "mediaDefinition":{"videoUrl":"$film","quality":"720"}}}</script>"""
        assertNull(read("Redtube", nested))
        assertEquals(listOf(film), urls(read("Redtube", nested.replace("555555", "123456"))))
    }

    @Test fun equivalentQualityAlternativesKeepTheirFileWhenReordered() {
        fun identifiers(first: String, second: String): Map<String, String> {
            val html = """<video><source src="$first" label="720p">
                <source src="$second" label="720p"></video>"""
            return rows(read("Beeg", html)).associate { it.text("url") to it.text("format_id") }
        }
        val selected = identifiers(film, other)
        assertEquals(2, selected.values.distinct().size)
        assertEquals(selected, identifiers(other, film))
        assertTrue(selected.values.none { "example.org" in it })
    }

    @Test fun listingsAndIndirectMediaAreNotPublicVideoFiles() {
        for (home in NativeMature.homes.values) {
            for (path in listOf("videos/feed", "video/latest", "videos/recommended", "watch/profiles",
                    "/video/123456", "video/123456//")) assertNull(home + path, maturePost(home + path))
        }
        for (raw in listOf("$film?url=another", "$film?next=elsewhere", "$film?redirect=other",
                film.replace("flower", "music%2Fflower"), film.replace("flower", "music%5Cflower"))) {
            assertNull(raw, read("Beeg", video.replace(film, raw)))
        }
    }
}
