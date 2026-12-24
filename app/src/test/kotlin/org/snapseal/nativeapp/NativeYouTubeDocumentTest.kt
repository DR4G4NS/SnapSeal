package org.snapseal.nativeapp

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NativeYouTubeDocumentTest {
    private val id = NativeYouTubeDocumentSamples.ID
    private val page = NativeYouTubeDocumentSamples.WATCH
    private val bad = """var ytInitialData = {"result":"wrong"};"""
    private val good = """window["ytInitialData"] = {"result":"right"};"""
    private val player = """{"playabilityStatus":{"status":"OK"},"videoDetails":{"videoId":"$id","title":"Example"}}"""

    @Test fun generatedLargeDocumentsKeepTheirMeaningAcrossScriptPositions() {
        for (sample in NativeYouTubeDocumentSamples.all()) {
            assertTrue(sample.html.length in 1_500_000..4_000_000)
            sample.verify(sample.read(sample.html))
        }
    }

    @Test fun onlyInlineHtmlScriptsAreEligible() {
        for (decoy in listOf(
            """<!-- <script>$bad</script> -->""", """<p>$bad</p>""", """<textarea><script>$bad</script></textarea>""",
            """<template><script>$bad</script></template>""", """<noscript><script>$bad</script></noscript>""",
            """<iframe srcdoc='<script>$bad</script>'></iframe>""", """<svg><script>$bad</script></svg>""",
            """<script type="application/ld+json">$bad</script>""", """<script type="text/plain">$bad</script>""",
            """<script src="https://example.org/unused">$bad</script>""",
            """<script data-text='$bad'>var other = "ok";</script>""",
            """<style>/* <script>$bad</script> */</style>"""
        )) {
            assertNull(decoy, NativeYouTube.initialData(decoy))
            val actual = NativeYouTube.initialData(decoy + """<SCRIPT nonce="n" type="text/javascript; charset=UTF-8">$good</SCRIPT>""")
            assertEquals(decoy, "right", actual?.text("result"))
        }
    }

    @Test fun ignoresMarkerTextInStringsCommentsTemplatesAndNestedScopes() {
        val code = """
            var quote = '; $bad';
            /* comment
            $bad
            */
            // ; $bad
            const template = TICK
            $bad
            TICK;
            function unused() { local(); $bad }
            var config = {"nested":{"name":"; ytInitialData = {}"}};
            $good
        """.trimIndent().replace("TICK", "`")
        assertEquals("right", NativeYouTube.initialData("<script>$code</script>")?.text("result"))
        assertNull(NativeYouTube.initialData("""<script>window['ytInitialData"] = {"invalid":true};</script>"""))
        assertNull(NativeYouTube.initialData("""<script>var ytInitialData = {</script><script>"result":1};</script>"""))
    }

    @Test fun playerAndInitialDataCanShareAScriptOrAppearInEitherOrder() {
        val endpoint = """{"currentVideoEndpoint":{"watchEndpoint":{"videoId":"$id"}},"contents":{"twoColumnWatchNextResults":{"secondaryResults":{"secondaryResults":{"results":[{"compactVideoRenderer":{"videoId":"22222222222","title":{"simpleText":"Related"}}}]}}}}}"""
        val data = """window['ytInitialData'] = $endpoint;"""
        val response = "const ytInitialPlayerResponse = $player;"
        for (body in listOf("$data $response", "$response $data", "$data</script><script>$response",
            "$response</script><script>$data")) {
            val result = NativeYouTube.inspect(page, """<script type="module">$body</script>""")!!
            assertEquals(id, result.text("id"))
            assertEquals("Related", result.getJSONArray("related_videos").items().single().text("title"))
        }
        val mismatch = data.replace(id, "00000000000")
        val other = NativeYouTube.inspect(page, "<script>$mismatch $response</script>")!!
        assertEquals(0, other.getJSONArray("related_videos").length())
    }

    @Test fun scriptsInTheGapAfterTheHeadAreReadOnceAfterTheirContentsAreComplete() {
        val gap = "<head><meta name='test' content='1'></head><script></script>"
        assertEquals("right", NativeYouTube.initialData("$gap<script>$good</script>")?.text("result"))
        assertEquals(id, NativeYouTube.inspect(page,
            "$gap<script>var ytInitialPlayerResponse = $player;</script><body></body>")?.text("id"))
    }

    @Test fun earlierLegacyOrPreviewDataCannotOverrideAnExplicitPlayerRejection() {
        val old = JSONObject().put("args", JSONObject().put("raw_player_response", JSONObject(player)))
        val preview = """<head><meta property="og:type" content="video.other"><meta property="og:title" content="Preview">
            <meta property="og:url" content="$page"></head>"""
        val denied = player.replace("OK", "LOGIN_REQUIRED")
        val wrong = player.replace(id, "00000000000")
        for (response in listOf(denied, wrong)) {
            val html = """$preview<script>ytplayer.config = $old;</script>
                <script>var ytInitialPlayerResponse = $response;</script><script>$good</script>"""
            assertNull(NativeYouTube.inspect(page, html))
        }
        assertNull(NativeYouTube.inspect(page, """$preview<script>var ytInitialPlayerResponse = otherFunction();</script>"""))
        assertEquals("Preview", NativeYouTube.inspect(page, preview)?.text("title"))
    }

    @Test fun badLiteralsCannotEscapeTheirOwnElementOrDepthLimit() {
        val invalid = """{"key":${"[".repeat(98)}1${"]".repeat(98)}}"""
        val deep = """<script>var ytInitialData = $invalid;</script>"""
        assertNull(NativeYouTube.initialData(deep))
        val valid = JSONObject().put("result", """Text with ] } " and \ { """).toString()
        val actual = NativeYouTube.initialData(deep + "<script>let ytInitialData = $valid; ignored();</script>")
        assertEquals(JSONObject(valid).text("result"), actual?.text("result"))
        assertNull(NativeYouTube.initialData("<script>$good</script>" + "a".repeat(4_000_000)))
    }
}
