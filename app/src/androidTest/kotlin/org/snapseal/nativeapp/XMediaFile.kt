package org.snapseal.nativeapp

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.os.SystemClock
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.junit.Assert.*

/** The only full-file fixture is the short public NASA clip. Never publish it
 * to Android storage or extract a frame to a screenshot or report. */
internal suspend fun Context.verifyXFile(
    engine: Engine, post: SocialPost, media: Media, pause: Boolean = false
) = inScratch { folder ->
    require(post.id == "1902118174591521056" && post.author == "NASA" && media.clip.seconds in 31..36)
    require(!engine.compatibility && unmeteredWifi() && app.queue.items.value.none { it.downloading })
    val report = File(cacheDir, "x-file.tsv")
    report.writeText("stage\tvalue\n")
    val choice = media.formats.filter { !it.audio && !it.mp3 && it.conversion.isBlank() }
        .mapNotNull { format -> media.nativePlan(format, engine.canConvert)?.let { it to format } }
        .filter { it.first.primary.video && (it.first.primary.audio || it.first.second?.audio == true) }
        .minByOrNull { it.first.primary.height.takeIf { h -> h > 0 } ?: Int.MAX_VALUE }
        ?: throw AssertionError("No hay una combinación de vídeo y sonido")
    val (plan, format) = choice
    assertTrue(plan.primary.height in 1..720 && plan.estimatedBytes in 0..32_000_000)
    assertEquals("native-social", format.pageSource)
    fun record(key: String, value: Any) = report.appendText("$key\t$value\n")
    record("height", plan.primary.height)
    record("split", plan.split)
    val start = SystemClock.elapsedRealtime()
    fun elapsed() = SystemClock.elapsedRealtime() - start
    val first = AtomicLong(0)
    if (pause) coroutineScope {
        val enough = CompletableDeferred<Long>()
        val task = async(Dispatchers.IO) {
            try {
                engine.save(post.url, format, folder) { update ->
                    if (update.downloadedBytes > 0) first.compareAndSet(0, elapsed())
                    if (update.downloadedBytes > 65_536 && !update.finishing) enough.complete(update.downloadedBytes)
                }
            } finally { enough.complete(-1) }
        }
        val bytes = enough.await()
        task.cancelAndJoin()
        record("pauseBytes", bytes)
        assertTrue(bytes > 65_536)
        val partial = folder.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        record("savedPartial", partial)
        assertTrue(partial > 0)
    }
    val finishing = AtomicLong(0)
    val result = engine.save(post.url, format, folder) { update ->
        if (update.downloadedBytes > 0) first.compareAndSet(0, elapsed())
        if (update.finishing) finishing.compareAndSet(0, elapsed())
    }
    record("firstMs", first.get())
    record("combineMsFromStart", finishing.get())
    record("totalMs", elapsed())
    record("bytes", result.length())
    assertTrue(result.length() in 64_000..32_000_000)
    withContext(Dispatchers.IO) {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(result.absolutePath)
            val tracks = (0 until extractor.trackCount).map { extractor.getTrackFormat(it) }
            for (kind in listOf("video", "audio")) {
                val track = tracks.single { it.getString(MediaFormat.KEY_MIME)?.startsWith("$kind/") == true }
                val ms = track.getLong(MediaFormat.KEY_DURATION) / 1000
                record(kind, track.getString(MediaFormat.KEY_MIME).orEmpty())
                record("${kind}Ms", ms)
                assertTrue(kotlin.math.abs(ms - media.clip.seconds * 1000L) < 2200)
                if (kind == "video") assertEquals(plan.primary.height, track.getInteger(MediaFormat.KEY_HEIGHT))
                else assertTrue(track.getInteger(MediaFormat.KEY_SAMPLE_RATE) > 0)
            }
        } finally {
            extractor.release()
        }
        val decoder = MediaMetadataRetriever()
        try {
            decoder.setDataSource(result.absolutePath)
            val frame = decoder.getScaledFrameAtTime((media.clip.seconds - 3) * 1_000_000L,
                MediaMetadataRetriever.OPTION_CLOSEST, 160, 90)
            requireNotNull(frame).recycle()
            record("frame", 1)
        } finally { decoder.release() }
    }
}
