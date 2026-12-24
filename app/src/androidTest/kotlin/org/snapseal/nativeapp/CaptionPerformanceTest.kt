package org.snapseal.nativeapp

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Compare subtitle selection only. Both passes read the same in-memory JSON.
 * The artificial timed-text host exercises format validation without a video ID
 * or any network I/O. Only durations and counts are written to the report. */
@RunWith(AndroidJUnit4::class)
class CaptionPerformanceTest {
    private val captionKey = Regex("[A-Za-z0-9_-]{1,32}")
    private val allowedHeaders = listOf("User-Agent", "Referer", "Origin", "Accept", "Accept-Language")

    // Prior selection order, kept in the benchmark only. Use the production
    // decoder for the actual representation and header checks in both cases.
    private fun previous(data: JSONObject): List<Subtitle> {
        val rows = data.getJSONObject("automatic_captions")
        return rows.keys().asSequence().filter { it != "live_chat" && it.matches(captionKey) }
            .mapNotNull { code ->
                var timed: Subtitle? = null
                for (row in rows.optJSONArray(code).items()) {
                    val ext = row.text("ext")
                    if (ext != "vtt" && (timed != null || !NativeTimedText.supports(ext))) continue
                    val flag = row.text("has_drm")
                    if (flag.isNotEmpty() && flag != "0" && !flag.equals("false", true)) continue
                    val address = publicAsset(row.text("url")) ?: continue
                    val choice = row.tableSubtitle(code, address, true, allowedHeaders) ?: continue
                    if (ext == "vtt") return@mapNotNull choice
                    timed = choice
                }
                timed
            }.sortedBy { it.label }.toList()
    }

    private fun fixture(order: List<String>): JSONObject {
        val rows = JSONObject()
        repeat(157) { i ->
            val code = "x-$i"
            val tracks = JSONArray()
            for (ext in order) {
                val address = if (ext == "vtt") "https://cdn.example/$code.vtt"
                    else "https://fixture.invalid.youtube.com/api/timedtext?lang=$code&fmt=$ext"
                tracks.put(JSONObject().put("name", "Language $i").put("ext", ext).put("url", address))
            }
            rows.put(code, tracks)
        }
        return JSONObject().put("automatic_captions", rows)
    }

    @Test fun compareSelectionAcross157Languages() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("captionTiming") == "true")
        val report = StringBuilder("order\trun\tfirst\tpreviousMs\tcurrentMs\tlanguages\n")
        for (order in listOf(listOf("json3", "vtt"), listOf("vtt", "json3"), listOf("json3"))) {
            val data = fixture(order)
            val expected = previous(data)
            assertEquals(157, expected.size)
            assertEquals(setOf(if ("vtt" in order) "vtt" else "json3"), expected.map { it.ext }.toSet())
            fun measure(previousOrder: Boolean): Double {
                val start = System.nanoTime()
                val result = if (previousOrder) previous(data) else Metadata.captions(data, true)
                val elapsed = System.nanoTime() - start
                assertEquals(expected, result)
                return elapsed / 1_000_000.0
            }
            // Four warmup pairs, then ten pairs in each execution order.
            for (run in -4 until 20) {
                val previousFirst = run % 2 == 0
                val first = measure(previousFirst)
                val second = measure(!previousFirst)
                if (run < 0) continue
                report.append(order.joinToString("-")).append('\t').append(run).append('\t')
                    .append(if (previousFirst) "previous" else "current").append('\t')
                    .append(if (previousFirst) first else second).append('\t')
                    .append(if (previousFirst) second else first).append('\t').appendLine(expected.size)
            }
        }
        val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        File(cache, "caption-times.tsv").writeText(report.toString())
    }
}
