package org.snapseal.nativeapp

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Explicit X fixture only. Never reads WebView, account state, logs or the clipboard.
 * The report consists of a fixed vocabulary and integer counters only. */
@RunWith(AndroidJUnit4::class)
class NativeSocialProbeTest {
    @Test fun xPublicDocument() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("nativeSocialProbe") == "X")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val raw = instrumentation.context.assets.open("public_media.json").bufferedReader().use { it.readText() }
        val item = JSONArray(raw.removePrefix("\uFEFF")).items().single { it.optString("name") == "X" }
        val post = checkNotNull(socialPost(item.getString("url")))
        require(post.site == SocialSite.X && post.author == "SpaceX" && post.id == "2077785645645209727")
        val result = File(instrumentation.targetContext.filesDir, "native-social-probe.tsv")
        val columns = listOf("site", "status", "hops", "read_ms", "parse_ms", "chars", "id_count", "video_info",
            "media_details", "cdn_mentions", "og_video", "twitter_stream", "video_tags", "formats")
        val values = IntArray(columns.size - 2)
        val status = runBlocking {
            withTimeoutOrNull(32_000) { measure(post, values) } ?: "TIMEOUT"
        }
        val row = listOf("X", status) + values.map { it.toString() }
        assertTrue(row.all { it.matches(Regex("[A-Z0-9_]+")) })
        result.writeText(columns.joinToString("\t") + "\n" + row.joinToString("\t") + "\n")
    }

    private suspend fun measure(post: SocialPost, values: IntArray): String {
        return try {
            val start = System.nanoTime()
            var seen = 0
            val html = NativeWeb.text(post.url, headers = NativeSocial.pageHeaders) { target ->
                values[0] = seen++
                post.acceptRedirect(target)
            }
            val readEnd = System.nanoTime()
            values[1] = ((readEnd - start) / 1_000_000).toInt()
            val data = NativeSocial.parse(post.url, html)
            values[2] = ((System.nanoTime() - readEnd) / 1_000_000).toInt()
            values[3] = html.length
            val markers = listOf(post.id, "video_info", "mediaDetails", "video.twimg.com", "og:video",
                "twitter:player:stream", "<video")
            for ((slot, needle) in markers.withIndex()) {
                var pos = 0
                while (pos < html.length) {
                    val next = html.indexOf(needle, pos, ignoreCase = true)
                    if (next < 0) break
                    values[slot + 4]++
                    pos = next + needle.length
                }
            }
            values[11] = if (data == null) 0 else data.optJSONArray("entries").items().ifEmpty { listOf(data) }
                .sumOf { it.optJSONArray("formats")?.length() ?: 0 }
            if (data == null) "HTTP_2XX_EMPTY" else "HTTP_2XX_MEDIA"
        } catch (error: CancellationException) {
            throw error
        } catch (_: ProtectedMedia) {
            "RESTRICTED"
        } catch (error: NativeHttpError) {
            "HTTP_" + error.status
        } catch (_: NativeLimit) {
            "SIZE_LIMIT"
        } catch (_: IOException) {
            "IO_ERROR"
        } catch (_: Exception) {
            "PARSE_ERROR"
        }
    }
}
