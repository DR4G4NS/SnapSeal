package org.snapseal.nativeapp

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Offline, generic media examples only. No network, real pages, images or playback. */
class NativeMatureTest {
    private val paths = linkedMapOf(
        "Beeg" to "1234567",
        "EPorner" to "video-AB123/flower/",
        "Erome" to "a/Album123",
        "Pornhub" to "view_video.php?viewkey=Example123",
        "Redtube" to "1234567",
        "SpankBang" to "ab123/video/flower",
        "Thumbzilla" to "watch/AB123/flower",
        "Tube8" to "porn-video/flower/1234567/",
        "XHamster" to "videos/flower-ah123",
        "XNXX" to "video-AB123/flower",
        "XVideos" to "video.AB123/flower",
        "YouPorn" to "watch/1234567/flower/"
    )
    private val cdn = "https://media.example.org/"
    private val film = cdn + "flower.mp4"
    private val list = cdn + "flower.m3u8"
    private val tag = """<video><source src="$film" type="video/mp4" label="720p"></video>"""
    private fun url(site: String) = NativeMature.homes.getValue(site) + paths.getValue(site)
    private fun parse(site: String, body: String) = NativeMature.parse(url(site),
        """<html><head><title>Prueba de flores</title></head><body>$body</body></html>""")
    private fun formats(obj: JSONObject?) = checkNotNull(obj).optJSONArray("formats").items()
    private fun blocked(test: () -> Unit) {
        try { test(); fail("The access barrier was ignored") } catch (_: ProtectedMedia) { }
    }

    @Test fun twelvePermalinksAndNoHomepagesOrIndexes() {
        assertEquals(12, paths.size)
        assertEquals(paths.keys, NativeMature.homes.keys)
        for (site in paths.keys) {
            val addr = url(site)
            val post = checkNotNull(maturePost(addr)) { site }
            assertTrue(post.accepts(addr))
            assertFalse(post.accepts("https://example.org/video/1234567"))
            assertFalse(post.accepts(NativeMature.homes.getValue(site) + "video/different-id"))
            blocked { post.accepts(NativeMature.homes.getValue(site) + "verify-age") }
            val data = checkNotNull(parse(site, tag)) { site }
            assertEquals(site, data.getString("extractor"))
            assertEquals(film, formats(data).single().getString("url"))
            assertEquals(720, formats(data).single().getInt("height"))
            assertFalse(data.has("thumbnail"))
            for (suffix in listOf("", "categories/latest", "search?query=flower", "video/", "profiles/guest"))
                assertNull(NativeMature.parse(NativeMature.homes.getValue(site) + suffix, tag))
        }
        assertNull(NativeMature.name("beeg.com.invalid"))
        assertNull(NativeMature.parse(url("Erome").replace("https://", "http://"), tag))
        assertNull(NativeMature.parse(url("Erome") + "?access_key=demo", tag))
        assertNull(NativeMature.parse(url("Erome") + "?age_verified=true", tag))
        assertNull(NativeMature.parse(url("Erome").replace(".com/", ".com:444/"), tag))
    }

    @Test fun sharedDefinitionArraysAreDataAndNotConfigurationRequests() {
        val sources = """[
            {"format":"mp4","quality":"720","videoUrl":"$film"},
            {"format":"hls","quality":[720,1080],"videoUrl":"$list"},
            {"format":"mp4","videoUrl":"https://media.example.org/api/options"},
            {"format":"mp4","videoUrl":"https://media.example.org/video.json"}]"""
        val cases = mapOf(
            "Pornhub" to """var flashvars_123 = {"video_duration":"42","mediaDefinitions":$sources};""",
            "Redtube" to """let mediaDefinition = $sources;""",
            "YouPorn" to """window.playerVars = {"mediaDefinitions":$sources};""",
            "Tube8" to """const playervars = {"mediaDefinitions":$sources};""",
            "Thumbzilla" to """var mediaDefinitions = $sources;"""
        )
        for ((site, value) in cases) {
            val data = checkNotNull(parse(site, "<script>$value</script>")) { site }
            val rows = formats(data)
            assertEquals(2, rows.size)
            assertEquals(720, rows.first().getInt("height"))
            assertEquals("https", rows.first().getString("protocol"))
            assertEquals("m3u8_native", rows.last().getString("protocol"))
            assertFalse(rows.any { it.has("http_headers") || it.has("thumbnail") })
            if (site == "Pornhub") assertEquals(42, data.getInt("duration"))
        }
    }

    @Test fun qualityMapsOnlyExposePublicDirectMedia() {
        val streams = """<script>var stream_data = {"360p":["$film"],"m3u8":["$list"],
            "ad":["https://media.example.org/ad-prefetch.mp4"]};</script>"""
        val a = formats(parse("SpankBang", streams))
        assertEquals(2, a.size)
        assertEquals(360, a.first().getInt("height"))
        val wrapped = """<script>window.initials = {"videoEntity":{"duration":61},
            "xplayerSettings":{"sources":{"standard":{"h264":[{"quality":"1080p","url":"$film"}]}}}};</script>"""
        val b = checkNotNull(parse("XHamster", wrapped))
        assertEquals(61, b.getInt("duration"))
        assertEquals(1080, formats(b).single().getInt("height"))
        val plain = """<script type="application/json">{"sources":{"mp4":{"480p":{"src":"$film"}}}}</script>"""
        val c = formats(parse("EPorner", plain)).single()
        assertEquals(480, c.getInt("height"))
        assertNull(parse("EPorner", streams))
        assertNull(parse("Beeg", wrapped))
    }

    @Test fun publicMp4AndHlsFieldsUseTheRequestedId() {
        val player = """<script type="application/json">{"video":{"id":"AB123",
            "mp4_url":"$film","hls_url":"$list"}}</script>"""
        for (site in listOf("XVideos", "XNXX")) {
            val data = checkNotNull(parse(site, player))
            assertEquals(setOf(film, list), formats(data).map { it.getString("url") }.toSet())
            assertNull(parse(site, player.replace("AB123", "OTHER")))
        }
        assertNull(parse("XVideos", player + player.replace("flower", "other")))
    }

    @Test fun structuredVideoAndOpenGraphAreLimitedToUnambiguousMedia() {
        val body = """<script type="application/ld+json">{"@graph":[{"@type":"WebPage","mainEntity":{
            "@type":"VideoObject","name":"Muestra de flor","duration":"PT1M2S",
            "encoding":[{"contentUrl":"$film","height":480,"encodingFormat":"video/mp4"}]}}]}</script>"""
        val result = checkNotNull(parse("Beeg", body))
        assertEquals(62, result.getInt("duration"))
        assertEquals("Muestra de flor", result.getString("title"))
        assertEquals(480, formats(result).single().getInt("height"))
        assertNull(parse("Beeg", body + body.replace("flower", "different")))
        val preview = """<meta property="og:video:secure_url" content="$film">
            <meta property="og:video:height" content="360"><meta property="og:video:type" content="video/mp4">"""
        assertEquals(360, formats(parse("Beeg", preview)).single().getInt("height"))
        assertNull(parse("Beeg", preview.replace(film, "https://media.example.org/player")))
        assertNull(parse("Beeg", preview + """<link rel="canonical" href="/1234444">"""))
    }

    @Test fun albumPreservesVideosAndAudioAtTheirOriginalPositionsWithoutPhotos() {
        val album = """<div class="media-group"><img src="/a.jpg"></div>
            <div class="media-group"><video data-poster="/cover.jpg"><source data-src="$film" res="480"></video></div>
            <div class="media-group"><img src="/b.jpg"></div>
            <div class="media-group"><audio><source data-source="https://media.example.org/music.mp3" type="audio/mpeg"></audio></div>
            <div class="media-group"><video data-video-src="/demo.mp4"></video></div>"""
        val data = checkNotNull(parse("Erome", album))
        val entries = data.getJSONArray("entries").items()
        assertEquals(5, data.getInt("playlist_count"))
        assertEquals(listOf(2, 4, 5), entries.map { it.getInt("playlist_index") })
        assertEquals(480, formats(entries[0]).single().getInt("height"))
        assertEquals("none", formats(entries[1]).single().getString("vcodec"))
        assertFalse(entries.any { it.has("thumbnail") || it.has("uploader") })
        val result = Metadata.post(data, url("Erome"), false)
        assertEquals(listOf(2, 4, 5), result.parts.map { it.clip.itemIndex })
        val last = Metadata.post(data, url("Erome"), false, 5)
        assertTrue(last.formats.all { it.playlistIndex == 5 })
        assertNull(parse("Erome", """<div class="media-group"><img src="/still.jpg"></div>"""))
    }

    @Test fun advertRelatedAndHiddenElementsAreIgnoredAndUrlsAreResolvedAgainstTheChosenPage() {
        val page = """<base href="https://example.org/elsewhere/">
            <aside>$tag</aside><div class="ad-player">$tag</div>
            <section class="related-videos">$tag</section>
            <video hidden src="$film"></video><article><video><source src="/flower.webm" type="video/webm"></video></article>"""
        val row = formats(parse("XVideos", page)).single()
        assertEquals(NativeMature.homes.getValue("XVideos") + "flower.webm", row.getString("url"))
        assertEquals("webm", row.getString("ext"))
        assertNull(parse("Beeg", """<video style="display:none" src="$film"></video>"""))
        assertNull(parse("XVideos", tag + tag.replace(film, cdn + "second.mp4")))
        assertNull(parse("Beeg", """<section class="preview">$tag</section>"""))
    }

    @Test fun barriersOverrideAnyVisibleSourceOrPreview() {
        for (gate in listOf(
            """<div data-age-gate></div>""", """<div id="age-verification"></div>""",
            """<form action="/verify-age"></form>""", """<h1>Confirma tu edad</h1>""",
            """<button>I am 18 or older</button>""", """<input type="password">""",
            """<div class="lockedPlayer"></div>""", """<div class="removed-video-info"></div>""",
            """<div data-login-required="true"></div>""", """<div data-paywall="true"></div>""",
            """<input type="checkbox" name="ageCheck">""", """<form action="/captcha"></form>""",
            """<video controlslist="noremoteplayback NoDownload"></video>""",
            """<video data-drm="widevine"></video>""",
            """<meta itemprop="isAccessibleForFree" content="false">""",
            """<script type="application/json">{"age_verified":false}</script>""",
            """<script type="application/json">{"downloadAllowed":false}</script>""",
            """<script type="application/json">{"visibility":"private"}</script>""",
            """<script type="application/json">{"drm":{"enabled":true}}</script>""",
            """<script type="application/ld+json">{"@type":"VideoObject","isAccessibleForFree":false}</script>"""
        )) blocked { parse("Redtube", gate + tag) }
        val hiddenSignIn = """<template><input type="password"></template>"""
        assertNotNull(parse("Redtube", hiddenSignIn + tag))
        val nested = """<script>var mediaDefinitions=[{"videoUrl":"$film","noDownload":true}];</script>"""
        blocked { parse("YouPorn", nested) }
    }

    @Test fun rejectsCredentialsTemporaryUrlsInstallersAndNonMedia() {
        for (value in listOf("data:video/mp4,abc", "blob:https://media.example.org/demo",
            "http://media.example.org/movie.mp4", "https://user:pass@media.example.org/movie.mp4",
            "https://localhost/public.mp4", "https://127.0.0.1/video.mp4", "https://media.example.org:444/clip.mp4",
            "$film?token=test", "$film?sessionid=test", "$film?expires=123", "$film?signature=test",
            "$film#section", cdn + "play.php", cdn + "payload.apk", cdn + "a.js", cdn + "manifest.mpd",
            cdn + "photo.jpg", cdn + "video.json", cdn + "api/fetch.mp4", cdn + "redirect/test.mp4",
            NativeMature.homes.getValue("Erome") + "other.mp4"
        )) assertNull(value, parse("Beeg", tag.replace(film, value)))
        val sample = """<video><source src="$film" type="text/html"></video>"""
        assertNull(parse("Beeg", sample))
    }

    @Test fun literalsOnlyNoExecutionOrExpressions() {
        val record = """{"mediaDefinitions":[{"videoUrl":"$film"}]}"""
        for (invalid in listOf("$record || {}", "$record; other()", "call($record)",
            "window.other", "JSON.parse('{}')", record.replace("\"$film\"", "\"$film\" + suffix"))) {
            assertNull(parse("YouPorn", "<script>var playerVars = $invalid;</script>"))
        }
        assertNull(parse("YouPorn", "<script src=\"/external.js\">var playerVars = $record;</script>"))
        assertNull(matureLiteral("[".repeat(45) + "]".repeat(45)))
        assertNull(NativeMature.parse(url("YouPorn"), "<" + "x".repeat(4_000_000)))
    }

    @Test fun hiddenAgeGatesAndIdentityChangesStillStopTheSelectedPublication() {
        val player = checkNotNull(maturePost(url("Erome")))
        assertFalse(player.accepts(NativeMature.homes.getValue("Erome") + "video/Album123"))
        for (marker in listOf(
            """<div hidden class="age-verification-container"></div>""",
            """<div style="display:none" data-age-gate></div>""",
            """<h2>¿Eres mayor de 18 años?</h2>""", """<h1>Please verify your age</h1>""",
            """<script type="application/json">{"video":{"access":"paywall"}}</script>""",
            """<script type="application/json">{"item":{"contentProtection":{"enabled":true}}}</script>"""
        )) blocked { parse("Redtube", marker + tag) }
        val unrelated = """<script type="application/json">{"videoId":"8888888",
            "mediaDefinitions":[{"format":"mp4","videoUrl":"$film"}]}</script>"""
        assertNull(parse("Redtube", unrelated))
        assertNull(parse("Beeg", tag.replace("flower.mp4", "flower-preview.mp4")))
        assertNull(parse("Beeg", tag.replace("flower.mp4", "flower.mp4?age_verified=true")))
    }

    @Test fun neutralMicrodataCoversEachOfTheTwelveCatalogRoutes() {
        for (site in paths.keys) {
            val page = url(site)
            val fixture = """<main itemscope itemtype="https://schema.org/VideoObject" itemid="$page">
                <meta itemprop="name" content="Flor">
                <time itemprop="duration" datetime="PT56S"></time>
                <meta itemprop="width" content="1280"><meta itemprop="height" content="720">
                <meta itemprop="encodingFormat" content="video/mp4">
                <link itemprop="contentUrl" href="$film">
                <div itemscope itemtype="https://schema.org/ImageObject">
                    <link itemprop="contentUrl" href="https://media.example.org/image.jpg">
                </div>
            </main>"""
            val data = checkNotNull(parse(site, fixture)) { site }
            assertEquals("Flor", data.getString("title"))
            assertEquals(56, data.getInt("duration"))
            val row = formats(data).single()
            assertEquals(film, row.getString("url"))
            assertEquals(720, row.getInt("height"))
            assertEquals(1280, row.getInt("width"))
            assertFalse(row.has("thumbnail"))
            assertNull(parse(site, fixture.replace(page, "https://example.org/unrelated")))
        }
    }

    @Test fun structuredPermalinksSelectOnlyTheRequestedPublication() {
        val page = url("Beeg")
        fun json(address: String, media: String) = """<script type="application/ld+json">
            {"@type":["CreativeWork","VideoObject"],"mainEntityOfPage":{"@id":"$address"},
             "contentUrl":"$media"}</script>"""
        val picked = json("$page#video", film)
        val other = json(page.replace("1234567", "7654321"), list)
        assertEquals(film, formats(parse("Beeg", other + picked)).single().getString("url"))
        assertNull(parse("Beeg", other))
        assertNull(parse("Beeg", picked + picked.replace(film, list)))
        assertNull(parse("Beeg", """<div class="related">$picked</div>"""))
        assertNull(parse("Beeg", """<link rel="canonical" href="$page"><link rel="canonical" href="/55555">$tag"""))
        assertNull(parse("Beeg", picked
            .replace("CreativeWork", "Article").replace("VideoObject", "https://example.org/VideoObject")))
    }

    @Test fun microdataNeverImportsAnUnrelatedScopeOrAnExternalConfiguration() {
        val outer = """<section itemscope itemtype="https://schema.org/VideoObject">
            <meta itemprop="name" content="Flor">
            <meta itemprop="contentUrl" content="$film"></section>"""
        for (item in listOf(outer.replace("contentUrl", "embedUrl"), outer.replace(film, "other.json"),
            outer.replace("<section", "<section itemref='unrelated'"),
            outer.replace("<section", "<section class='suggestions'"),
            outer.replace(film, "$film?token=secret"),
            outer.replace("</section>", """<meta itemprop="contentUrl" content="$list"></section>"""))) {
            assertNull(parse("Redtube", item))
        }
        val aside = outer.replace(film, list)
        assertEquals(film, formats(parse("Redtube", "<aside>$aside</aside>$outer")).single().getString("url"))
    }

    @Test fun microdataHonorsMandatoryAgeConsentLoginAndDownloadBarriersBeforeEveryVariant() {
        for (gate in listOf("""<meta itemprop="isAccessibleForFree" content="0">""",
            """<span itemprop="isAccessibleForFree">False</span>""",
            """<span hidden data-age-check="required"></span>""", """<div data-requires-login="true"></div>""",
            """<section data-age-verification-required></section>""", """<div data-download-disabled="1"></div>""")) {
            val fixture = """<section itemscope itemtype="https://schema.org/VideoObject">
                $gate<meta itemprop="contentUrl" content="$film"></section>"""
            blocked { parse("Redtube", fixture + tag) }
        }
    }

    @Test fun duplicateUrlsKeepTheKnownHeightAndFormatIdsAreStable() {
        val body = """<video src="$film"><source src="$film" label="720p">
            <source src="$list" type="application/vnd.apple.mpegurl"></video>"""
        val a = formats(parse("EPorner", body))
        val b = formats(parse("EPorner", body.replace("flower", "sample")))
        assertEquals(2, a.size)
        assertEquals(720, a.first().getInt("height"))
        assertEquals(a.map { it.getString("format_id") }, b.map { it.getString("format_id") })
        assertTrue(a.all { it.getString("format_id").startsWith("web-") })
    }
}
