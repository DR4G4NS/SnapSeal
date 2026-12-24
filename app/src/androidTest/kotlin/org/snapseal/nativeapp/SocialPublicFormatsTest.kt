package org.snapseal.nativeapp

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** A single ordinary request per fixture. Never persist response data, URLs
 * or signed query strings. Separate the presence of MPD markup from usable
 * tracks and selections, including progressive-only responses. */
@RunWith(AndroidJUnit4::class)
class SocialPublicFormatsTest {
    @Test fun publicSourceTable() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val ctx = inst.targetContext
        assumeTrue(InstrumentationRegistry.getArguments().getString("socialFormats") == "public")
        assumeTrue(ctx.unmeteredWifi() && ctx.app.queue.items.value.none { it.downloading })
        val samples = JSONArray(inst.context.assets.open("public_media.json").bufferedReader().use { it.readText() })
            .items().filter { it.text("name") in setOf("Facebook", "Instagram", "Instagram Reels") }
        assertEquals(3, samples.size)
        val log = File(ctx.cacheDir, "social-public.tsv")
        log.writeText("site\tstatus\tread_ms\tparse_ms\tchars\tid\tmpd\tmp4\tcdn\tplayer\tog\tlogin\titems\tinline_dash\tformats\tvideo\tseparate\taudio\tsubtitles\tadditional\tprimary_mp4\tinline_audio\tinline_video\tinline_both\n")
        runBlocking(Dispatchers.IO) {
            for (item in samples) {
                val url = item.text("url")
                val post = checkNotNull(socialPost(url))
                check(post.id in setOf("10154383743583686", "BQ0eAlwhDrw", "Chunk8-jurw"))
                val counts = IntArray(22)
                val status = try {
                    withTimeoutOrNull(35_000L) {
                        val start = SystemClock.elapsedRealtime()
                        val html = NativeWeb.text(url, headers = NativeSocial.pageHeaders, allow = post::acceptRedirect)
                        val read = SystemClock.elapsedRealtime()
                        counts[0] = (read - start).toInt()
                        counts[2] = html.length
                        val tags = listOf(post.id, "<MPD", ".mp4", if (post.site == SocialSite.FACEBOOK) "fbcdn." else "cdninstagram.",
                            "playable_url", "og:video", "login_required")
                        for ((index, tag) in tags.withIndex()) {
                            var offset = 0
                            while (offset < html.length) {
                                val at = html.indexOf(tag, offset, true)
                                if (at < 0) break
                                offset = at + tag.length
                                counts[3 + index]++
                            }
                        }
                        val beginParse = SystemClock.elapsedRealtime()
                        val data = NativeSocial.parse(url, html)
                        counts[1] = (SystemClock.elapsedRealtime() - beginParse).toInt()
                        if (data == null) return@withTimeoutOrNull "empty"
                        val entries = data.optJSONArray("entries").items().ifEmpty { listOf(data) }
                        counts[10] = entries.size
                        counts[11] = entries.sumOf { entry ->
                            entry.optJSONArray("formats").items().count { "-dash-" in it.text("format_id") }
                        }
                        val media = NativeResolver(true, false).normalize(url, data, "native-social", 0)
                            ?: return@withTimeoutOrNull "unusable"
                        for (entry in media.parts.ifEmpty { listOf(media) }) {
                            counts[12] += entry.formats.size
                            counts[17] += entry.additional.size
                            for (stream in entry.nativeStreams.values) {
                                if ("-dash-" !in stream.id) counts[18]++
                                else if (stream.audio && stream.video) counts[21]++
                                else if (stream.audio) counts[19]++
                                else if (stream.video) counts[20]++
                            }
                            counts[16] += entry.subtitles.size
                            for (format in (entry.formats + entry.additional).filter { !it.mp3 && it.conversion.isEmpty() }) {
                                val plan = entry.nativePlan(format, true) ?: continue
                                if (format.audio) counts[15]++ else {
                                    counts[13]++
                                    if (plan.split) counts[14]++
                                }
                            }
                        }
                        if (counts[13] > 0) "selectable" else "no-video"
                    } ?: "timeout"
                } catch (e: CancellationException) { throw e }
                  catch (_: ProtectedMedia) { "restricted" }
                  catch (e: NativeHttpError) { "http-${e.status}" }
                  catch (_: IOException) { "network" }
                  catch (_: IllegalStateException) { "unavailable" }
                log.appendText(item.text("name") + "\t" + status + "\t" + counts.joinToString("\t") + "\n")
            }
        }
    }
}
