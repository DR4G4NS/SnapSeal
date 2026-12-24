package org.snapseal.nativeapp

import android.net.ConnectivityManager
import android.view.WindowManager
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.*
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

internal class SampleBytes(private val ctx: android.content.Context, private val engine: Engine) {
    private fun signature(file: File): String {
        val bytes = ByteArray(390)
        val n = file.inputStream().use { it.read(bytes) }
        val header = bytes.toString(Charsets.ISO_8859_1)
        return when {
            n < 12 -> "short"
            header.substring(4, 8) in setOf("ftyp", "styp", "moof", "moov", "sidx", "free", "mdat") -> "mp4"
            n >= 188 && bytes[0].toInt() == 0x47 && bytes[3].toInt() and 0x30 != 0 -> "ts"
            header.startsWith("\u001A\u0045\u00DF\u00A3") -> "ebml"
            header.startsWith("OggS") -> "ogg"
            header.startsWith("fLaC") -> "flac"
            header.startsWith("ID3") -> "id3"
            header.startsWith("FLV") -> "flv"
            header.startsWith("RIFF") -> "riff"
            bytes[0] == 0xff.toByte() && bytes[1].toInt() and 0xe0 == 0xe0 -> "audio"
            bytes[0].toInt() == 0x47 && bytes[188].toInt() == 0x47 -> "ts"
            else -> "unknown"
        }
    }

    suspend fun probe(url: String, ready: Media? = null) = ctx.inScratch { folder ->
        val media = ready ?: engine.inspect(url)
        if (media.clip.live) return@inScratch "live"
        val options = media.formats.filter { !it.mp3 && it.conversion.isEmpty() }
        val format = options.lastOrNull { !it.audio && '+' !in it.selector }
            ?: options.lastOrNull { !it.audio } ?: options.firstOrNull() ?: return@inScratch "no-format"
        val kind = if (format.audio) "audio" else if ('+' in format.selector) "separate" else "video"
        supervisorScope {
            val received = java.util.concurrent.atomic.AtomicLong()
            val job = async(Dispatchers.IO) { engine.save(url, format, folder) { received.set(it.downloadedBytes) } }
            try {
                while (job.isActive) {
                    delay(25)
                    val sample = folder.listFiles().orEmpty().firstOrNull {
                        it.isFile && it.extension !in setOf("ytdl", "json", "validator", "state", "vtt", "txt") && it.length() >= 16384
                    } ?: continue
                    val ranges = sample.name.endsWith(".ranges.part")
                    val size = if (ranges) received.get() else sample.length()
                    if (size < 16384) continue
                    val type = try { signature(sample) } catch (_: java.io.IOException) { continue }
                    // An early write in the middle or final range can leave the first bytes sparse.
                    if (ranges && (type == "short" || type == "unknown")) continue
                    return@supervisorScope "fragment\t$kind\t$type\t$size"
                }
                val file = job.await()
                "file\t$kind\t${signature(file)}\t${file.length()}"
            } finally {
                job.cancelAndJoin()
            }
        }
    }
}

/**
 * Opt-in smoke check of the actual download path. A positive result requires bytes on disk.
 * No library or queue writes, no browser sessions, no repeated retries for access challenges.
 */
@RunWith(AndroidJUnit4::class)
class DownloadProbeTest {
    private val inst get() = InstrumentationRegistry.getInstrumentation()
    private val ctx get() = inst.targetContext
    private val args get() = InstrumentationRegistry.getArguments()
    private val nativeOnly get() = args.getString("nativeOnly") == "true"
    private val engine by lazy { if (nativeOnly) Engine(ctx, nativeOnly = true) else ctx.app.engine }
    private val skip = setOf("TikTok", "Vimeo", "Reddit", "Anghami",
        "Youku", "iQIYI", "Tudou")
    private val connection get() = ctx.getSystemService(ConnectivityManager::class.java)!!

    @Test fun eligibleSamples() {
        assumeTrue(args.getString("downloadSamples") == "true")
        assumeTrue("Usa una conexión sin límite.", !connection.isActiveNetworkMetered)
        assumeTrue(ctx.app.queue.items.value.none { it.downloading })
        val asset = publicMediaAsset()
        val samples = JSONArray(inst.context.assets.open(asset).bufferedReader().use { it.readText() })
            .items().associate { it.getString("name") to it.getString("url") } - skip
        if (asset == "public_media.json") assertEquals(32, samples.size)
        else assertEquals(setOf("Palco MP3"), samples.keys)
        val selected = args.getString("subset").orEmpty().split(',').filter { it.isNotBlank() }
        require(samples.keys.containsAll(selected))
        if (nativeOnly) check(!engine.compatibility)
        val report = File(ctx.cacheDir, if (nativeOnly) "native-download-check.tsv" else "download-check.tsv")
        report.writeText("site\tresult\tkind\tsignature\tbytes\n")
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { it.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
            runBlocking(Dispatchers.IO) {
                for ((name, url) in samples) {
                    if (selected.isNotEmpty() && name !in selected) continue
                    assumeTrue(!connection.isActiveNetworkMetered && ctx.app.queue.items.value.none { it.downloading })
                    val result = try {
                        withTimeoutOrNull(95000) { SampleBytes(ctx, engine).probe(url) } ?: "timeout"
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        val where = e.stackTrace.firstOrNull { it.className.startsWith("org.snapseal.nativeapp.") }
                        val code = (e as? NativeHttpError)?.status?.toString().orEmpty()
                        "failed\t${e.javaClass.simpleName}$code\t${where?.fileName}:${where?.lineNumber}"
                    }
                    report.appendText("$name\t$result\n")
                }
            }
        }
        assertEquals(selected.ifEmpty { samples.keys }.size + 1, report.readLines().size)
    }
}
