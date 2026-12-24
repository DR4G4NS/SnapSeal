package org.snapseal.nativeapp

import android.os.SystemClock.elapsedRealtime
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Optional fixed-catalog probe. Reads the page and declared manifests only.
 * Never records URLs, identifiers, selector strings, headers or response bodies. */
@RunWith(AndroidJUnit4::class)
class NativeSocialPinterestProbeTest {
    private var previous: Format? = null
    private val columns = listOf("status", "hops", "read_ms", "parse_ms", "chars", "post_mentions",
        "redux", "pin_resource", "video_list", "m3u8", "mp4", "og_video", "video_tag", "formats",
        "duration", "resolved", "hls", "same_selector", "same_source", "plan", "compact_list",
        "identified", "compact_scripts", "compact_literals", "pin_records", "pin_matches",
        "media_records", "same_files", "excluded", "same_pin_id", "same_video_id", "same_video_entity",
        "same_size", "same_duration", "same_quality", "has_pin", "allow_standalone", "declared_errors",
        "mobile_has_duration", "mobile_duration", "card_duration", "untimed_variants", "min_duration", "max_duration")

    @Test fun publicPinRefresh() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("nativeSocialProbe") == "Pinterest")
        val inst = InstrumentationRegistry.getInstrumentation()
        val data = inst.context.assets.open("public_media.json").bufferedReader().use { it.readText() }
        val item = JSONArray(data.removePrefix("\uFEFF")).items().single { it.optString("name") == "Pinterest" }
        val post = checkNotNull(socialPost(item.getString("url")))
        require(post.site == SocialSite.PINTEREST && post.id == "664281013778109217")
        val output = File(inst.targetContext.filesDir, "native-pin-probe.tsv")
        output.writeText(columns.joinToString("\t") + "\n")
        repeat(3) {
            val counters = IntArray(columns.size - 1)
            val status = withTimeoutOrNull(32_000L) { read(post, counters) } ?: "TIMEOUT"
            val row = listOf(status) + counters.map { n -> n.toString() }
            assertTrue(row.all { field -> field.matches(Regex("[A-Z0-9_]+")) })
            output.appendText(row.joinToString("\t") + "\n")
            if (status !in setOf("SELECTED", "RENEWED", "NO_PLAN", "EMPTY", "NO_VARIANTS")) return@runBlocking
        }
    }

    private suspend fun read(post: SocialPost, counts: IntArray): String {
        try {
            val start = elapsedRealtime()
            val saved = previous
            var parse = start
            var compact: String? = null
            val pictures = if (saved == null) PostPictures() else null
            val doc = NativeSocial.read(post.url, false, pictures) { url, limit, headers, allow ->
                var seen = 0
                val html = NativeWeb.text(url, limit, headers) {
                    counts[0] = seen++
                    allow(it)
                }
                counts[1] = (elapsedRealtime() - start).toInt()
                counts[3] = html.length
                val markers = listOf(post.id, "initialReduxState", "PinResource", "video_list",
                    ".m3u8", ".mp4", "og:video", "<video")
                for ((slot, marker) in markers.withIndex()) {
                    var index = 0
                    while (index < html.length) {
                        val hit = html.indexOf(marker, index, ignoreCase = true)
                        if (hit < 0) break
                        counts[slot + 4]++
                        index = hit + marker.length
                    }
                }
                if ("\"videoList\"" in html) {
                    counts[19] = 1
                    compact = html
                }
                parse = elapsedRealtime()
                html
            }
            counts[2] = (elapsedRealtime() - parse).toInt()
            compact?.let { countDeclarations(post, it, counts) }
            if (doc == null) return "EMPTY"
            counts[12] = doc.optJSONArray("formats")?.length() ?: 0
            counts[13] = doc.optInt("duration")
            val route = socialSelection(post.url, doc, saved?.pageSource.orEmpty()) ?: return "IDENTITY"
            val media = NativeResolver(true, false).normalize(post.url, doc, route, saved?.playlistIndex ?: 0)
                ?: return "NO_VARIANTS"
            val plans = (media.formats + media.additional).filterNot { it.audio }.mapNotNull {
                media.nativePlan(it, true)
            }
            counts[14] = plans.size
            counts[15] = plans.count { it.primary.hls }
            if (saved == null) {
                val selected = plans.filter { it.primary.hls }.minByOrNull { it.primary.height }
                    ?: plans.minByOrNull { it.primary.height } ?: return "NO_VARIANTS"
                previous = selected.format
                return "SELECTED"
            }
            counts[16] = if (saved.selector in media.nativeStreams) 1 else 0
            counts[17] = if (saved.pageSource == media.clip.pageSource &&
                saved.playlistIndex == media.clip.itemIndex) 1 else 0
            counts[18] = if (media.nativePlan(saved, true) != null) 1 else 0
            return if (counts[18] == 1) "RENEWED" else "NO_PLAN"
        } catch (error: CancellationException) {
            throw error
        } catch (_: ProtectedMedia) {
            return "RESTRICTED"
        } catch (error: NativeHttpError) {
            return "HTTP_" + error.status
        } catch (_: IOException) {
            return "IO_ERROR"
        } catch (_: Exception) {
            return "PARSE_ERROR"
        }
    }

    /** Additional parsing is kept outside the production timing. Compare file
     * addresses only in memory and emit a boolean for repeated declarations. */
    private fun countDeclarations(post: SocialPost, html: String, counts: IntArray) {
        val page = SocialPage(post, Jsoup.parse(html, post.url))
        if (!page.readable()) return
        counts[20] = if (page.identified) 1 else 0
        counts[21] = page.scripts.count { "\"videoList\"" in it.data() }
        val files = mutableListOf<Set<String>>()
        val cards = mutableListOf<JSONObject>()
        for (literal in page.publicPinRecords()) {
            counts[22]++
            val pin = literal.optJSONObject("data")?.optJSONObject("v3GetPinQueryv2")
                ?.optJSONObject("data") ?: continue
            counts[23]++
            if (pin.socialValue("__typename") != "Pin" || pin.socialValue("entityId") != post.id) continue
            counts[24]++
            if ((literal.optJSONArray("errors")?.length() ?: 0) > 0) counts[36]++
            if (pin.optBoolean("isPromoted") || pin.optBoolean("isDownstreamPromotion") ||
                pin.optJSONObject("storyPinData") != null || pin.optJSONObject("carouselData") != null ||
                pin.socialValue("videoStatus").isNotBlank()) counts[27]++
            val list = pin.optJSONObject("videos")?.optJSONObject("videoList") ?: continue
            val urls = list.keys().asSequence().take(30).mapNotNull { key ->
                if (pinterestQuality(key, true) == null) null
                else post.asset(list.optJSONObject(key).socialValue("url"))
            }.toSet()
            if (urls.isNotEmpty()) {
                files += urls
                cards += pin
            }
        }
        counts[25] = files.size
        counts[26] = if (files.size > 1 && files.distinct().size == 1) 1 else 0
        counts[34] = if (page.publishedPin() != null) 1 else 0
        counts[35] = if (page.allowStandaloneVideo) 1 else 0
        if (cards.size < 2) return
        fun same(items: List<JSONObject>, key: String): Int {
            val value = items.first().socialValue(key)
            return if (value.isNotBlank() && items.all { it.socialValue(key) == value }) 1 else 0
        }
        val videos = cards.map { it.getJSONObject("videos") }
        counts[28] = same(cards, "id")
        counts[29] = same(videos, "id")
        counts[30] = same(videos, "entityId")
        val variants = videos.map { video ->
            val list = video.getJSONObject("videoList")
            list.keys().asSequence().take(30).mapNotNull { key ->
                val row = list.optJSONObject(key) ?: return@mapNotNull null
                val url = post.asset(row.socialValue("url")) ?: return@mapNotNull null
                val quality = pinterestQuality(key, true) ?: return@mapNotNull null
                val duration = row.optLong("duration", video.optLong("duration"))
                if (quality == "V_HLSV3_MOBILE") {
                    counts[37] = if (row.isNull("duration")) 0 else 1
                    counts[38] = row.optLong("duration").coerceIn(0L, 604_800_000L).toInt()
                    counts[39] = video.optLong("duration").coerceIn(0L, 604_800_000L).toInt()
                } else {
                    val time = row.optLong("duration").coerceIn(0L, 604_800_000L).toInt()
                    if (time == 0) counts[40]++
                    else {
                        counts[41] = if (counts[41] == 0) time else minOf(counts[41], time)
                        counts[42] = maxOf(counts[42], time)
                    }
                }
                arrayOf<Any>(url, row.optInt("width"), row.optInt("height"), duration, quality)
            }.toList()
        }
        counts[31] = if (variants.map { rows -> rows.map { it.take(3) }.toSet() }.distinct().size == 1) 1 else 0
        counts[32] = if (variants.map { rows -> rows.map { it[0] to it[3] }.toSet() }.distinct().size == 1) 1 else 0
        counts[33] = if (variants.map { rows ->
            rows.filterNot { it[4] == "V_HLSV3_MOBILE" }.map { it[0] to it[4] }.toSet()
        }.distinct().size == 1) 1 else 0
    }
}
