package org.snapseal.nativeapp

import org.json.JSONObject

/** Generated pages, shared by the shape checks and the optional JVM benchmark.
 * Generation and validation run outside the timed section. */
internal object NativeYouTubeDocumentSamples {
    const val ID = "a1B2c3D4e5_"
    const val WATCH = "https://www.youtube.com/watch?v=$ID"
    const val MUSIC = "https://music.youtube.com/watch?v=$ID"
    const val ITEMS = 700

    class Sample(val name: String, val html: String, val read: (String) -> JSONObject?) {
        fun verify(result: JSONObject?) {
            when (name) {
                "data-front", "data-tail" -> check(result?.optJSONArray("contents")?.length() == ITEMS)
                "watch" -> check(result?.text("id") == ID && result.optInt("duration") == 123 &&
                    result.optJSONArray("related_videos")?.length() == 1)
                "denied" -> check(result == null)
                "music" -> check(result?.text("title") == "Album" && result.optJSONArray("formats")?.length() == 0)
                else -> error("Unknown document")
            }
        }
    }

    fun all(): List<Sample> {
        val description = "Page text ".repeat(54)
        val cards = (1..ITEMS).joinToString(",") { index ->
            """{"richItemRenderer":{"content":{"videoRenderer":{"title":{"simpleText":"Video $index"},"description":"$description"}}}}"""
        }
        val related = """{"compactVideoRenderer":{"videoId":"11111111111","title":{"simpleText":"Next"}}}"""
        val data = """<script nonce="a">var ytInitialData = {"contents":[$cards]};</script>"""
        val extra = """<script>window["ytInitialData"]={"currentVideoEndpoint":{"watchEndpoint":{"videoId":"$ID"}},"cards":[$cards],"contents":{"twoColumnWatchNextResults":{"secondaryResults":{"secondaryResults":{"results":[$related]}}}}};</script>"""
        fun player(status: String) = """<script>var ytInitialPlayerResponse={"playabilityStatus":{"status":"$status"},"videoDetails":{"videoId":"$ID","title":"Video","lengthSeconds":"123","shortDescription":"$description"},"unused":"${"x".repeat(76_000)}"};</script>"""
        val block = """<section><h2>Other</h2><span class="text">Page content</span><div data-position="1"></div></section>"""
        val flags = "payload-".repeat(2800)
        val padding = buildString {
            repeat(36) { index ->
                append("""<script nonce="b">var feature$index = {"value":"$flags"};</script>""")
                repeat(24) { append(block) }
            }
        }
        val openGraph = """<head><meta property="og:type" content="video.other"><meta property="og:title" content="Album"><meta property="og:url" content="$MUSIC"></head>"""
        return listOf(
            Sample("data-front", data + padding + padding, NativeYouTube::initialData),
            Sample("data-tail", padding + padding + data, NativeYouTube::initialData),
            Sample("watch", padding + player("OK") + extra + padding) { NativeYouTube.inspect(WATCH, it) },
            Sample("denied", player("LOGIN_REQUIRED") + padding + extra + padding) { NativeYouTube.inspect(WATCH, it) },
            Sample("music", openGraph + padding + padding) { NativeYouTube.inspect(MUSIC, it) }
        )
    }
}
