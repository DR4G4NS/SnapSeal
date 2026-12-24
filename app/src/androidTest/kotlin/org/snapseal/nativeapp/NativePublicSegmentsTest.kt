package org.snapseal.nativeapp

import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.ConnectivityManager
import android.os.SystemClock.elapsedRealtimeNanos
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Opt-in HTTPS measurement of the clear Shaka Player demo, without a
 * browser, queue, library entries or retained source files. Only the two
 * fixed demo directories are allowed, including after redirects. */
@RunWith(AndroidJUnit4::class)
class NativePublicSegmentsTest {
    private val args get() = InstrumentationRegistry.getArguments()
    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val base = "https://storage.googleapis.com/shaka-demo-assets/"
    private val hls = base + "angel-one-hls-apple/"
    private val dash = base + "angel-one/"
    private val reserved = AtomicLong()

    private fun eligible(): Engine {
        assumeTrue(args.getString("publicSegments") == "true")
        assumeTrue(ctx.getSystemService(ConnectivityManager::class.java)?.isActiveNetworkMetered == false)
        assumeTrue(ctx.app.queue.items.value.none { it.downloading })
        return Engine(ctx, nativeOnly = true).also { assumeTrue(it.canConvert) }
    }

    private fun fixture(address: String): Boolean {
        if (!address.startsWith(hls) && !address.startsWith(dash)) return false
        val uri = URI(address)
        return uri.rawQuery == null && uri.rawFragment == null && uri.rawPath == uri.normalize().rawPath &&
            '%' !in uri.rawPath
    }

    private suspend fun text(address: String, limit: Int = 300_000): String =
        NativeWeb.text(address, minOf(limit, 300_000), emptyMap(), ::fixture)

    private fun metadata(address: String, rows: List<JSONObject>) =
        Metadata.read(JSONObject().put("formats", JSONArray(rows)), address, true)

    private fun elapsed(start: Long) = elapsedRealtimeNanos() - start

    /** Observe positive reads on the real connection, independently from
     * progress throttling, rather than issue an extra probe request. */
    private inner class Timings {
        val start = elapsedRealtimeNanos()
        private val headersAt = AtomicLong()
        private val readAt = AtomicLong()
        private val count = AtomicInteger()
        private val received = AtomicLong()

        suspend fun open(address: String, headers: Map<String, String>): HttpsURLConnection {
            val reply = NativeWeb.open(address, headers, ::fixture)
            headersAt.compareAndSet(0, elapsed(start))
            count.incrementAndGet()
            try {
                val size = reply.contentLengthLong
                check(size in 1..2_000_000L && reserved.addAndGet(size) <= 8_000_000L)
                return object : HttpsURLConnection(reply.url) {
                    override fun getContentLengthLong() = size
                    override fun getResponseCode() = reply.responseCode
                    override fun getContentType() = reply.contentType
                    override fun getContentEncoding() = reply.contentEncoding
                    override fun getHeaderField(key: String?) = reply.getHeaderField(key)
                    override fun getCipherSuite() = reply.cipherSuite
                    override fun getLocalCertificates() = reply.localCertificates
                    override fun getServerCertificates() = reply.serverCertificates
                    override fun usingProxy() = reply.usingProxy()
                    override fun connect() = reply.connect()
                    override fun disconnect() = reply.disconnect()
                    override fun getInputStream(): InputStream = object : FilterInputStream(reply.inputStream) {
                        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                            val n = super.read(buffer, offset, length)
                            if (n > 0) {
                                if (readAt.get() == 0L) readAt.compareAndSet(0, elapsed(start))
                                received.addAndGet(n.toLong())
                            }
                            return n
                        }
                    }
                }
            } catch (failure: Throwable) {
                reply.disconnect()
                throw failure
            }
        }

        fun report(case: String, setup: Long, transfer: Long, mux: Long, verify: Long, output: File): String {
            check(headersAt.get() > 0 && readAt.get() > 0 && received.get() > 0)
            return listOf(case, setup, headersAt.get(), readAt.get(), transfer, mux, verify,
                count.get(), received.get(), output.length()).joinToString("\t") + "\n"
        }
    }

    private val columns = "case\tsetup_ns\theaders_ns\tfirst_read_ns\ttransfer_ns\tmux_ns\tinspect_ns" +
        "\trequests\tinput_bytes\toutput_bytes\n"

    private fun inspect(output: File, video: String, audio: String, duration: LongRange, captions: Boolean = false) {
        val reader = MediaExtractor()
        try {
            reader.setDataSource(output.absolutePath)
            val tracks = (0 until reader.trackCount).map { reader.getTrackFormat(it) }
            for (mime in listOf(video, audio)) {
                val track = tracks.single { it.getString(MediaFormat.KEY_MIME) == mime }
                assertTrue("$mime duration", track.getLong(MediaFormat.KEY_DURATION) in duration)
            }
            if (captions) assertTrue(tracks.any {
                val type = it.getString(MediaFormat.KEY_MIME).orEmpty()
                type == "text/3gpp-tt" || "tx3g" in type || "subtitle" in type
            })
        } finally { reader.release() }
    }

    private suspend fun prefix(source: Source, count: Int): NativeHlsPlan {
        val full = parseNativeHls(text(source.url), source.url)
        check(full.ended && full.hasInitialization && full.parts.size > count)
        val parts = full.parts.take(count + 1)
        check(parts.all { fixture(it.url) && it.range == null })
        return NativeHlsPlan(full.url, emptyList(), emptyList(), parts, true, full.sequence)
    }

    @Test fun lowHlsWithGermanAudioAndEnglishSubtitles(): Unit = runBlocking {
        val core = eligible()
        withTimeout(180_000L) {
            val start = elapsedRealtimeNanos()
            val master = hls + "master.m3u8"
            val rows = parseNativeHls(text(master), master).formats(emptyMap())
            val media = metadata(master, rows)
            val format = media.formats.single { it.label.startsWith("240p") && it.label.endsWith("MP4") }
            val language = media.tracks.single { it.language == "de" && format.withOptions(it, null) != null }
            val subtitles = media.captionsFor(format).single { it.language == "en" }
            val selected = checkNotNull(format.withOptions(language, subtitles))
            val plan = checkNotNull(media.nativePlan(selected, true))
            val sound = checkNotNull(plan.second)
            check("/audio/de/" in sound.source.url)
            val videoPlan = prefix(plan.primary.source, 5)
            val audioPlan = prefix(sound.source, 3)
            val vtt = checkNotNull(plan.captions).manifestVtt { url, limit, _ -> text(url, limit) }
            check("-->" in vtt)
            val setup = elapsed(start)
            val report = File(ctx.cacheDir, "segments-public-hls.tsv").apply { writeText(columns) }
            var reference: ByteArray? = null
            val modes = if (args.getString("publicFirst") == "parallel") listOf(2, 1) else listOf(1, 2)
            for (width in modes) ctx.inScratch { dir ->
                val caption = File(dir, "en.vtt").apply { writeText(vtt) }
                val timing = Timings()
                val client = NativeHlsClient(width, timing::open)
                val (video, audio) = coroutineScope {
                    suspend fun voice() = client.downloadPlan(audioPlan, sound.source, dir, "audio", 0) {}
                    val other = if (width > 1) async { voice() } else null
                    val first = client.downloadPlan(videoPlan, plan.primary.source, dir, "video", 0) {}
                    first to (other?.await() ?: voice())
                }
                val transfer = elapsed(timing.start)
                val digest = MessageDigest.getInstance("SHA-256")
                val hash = digest.digest(video.readBytes()) + digest.digest(audio.readBytes())
                reference?.let { assertArrayEquals(it, hash) }
                reference = hash
                val packing = elapsedRealtimeNanos()
                val output = core.localFfmpeg(dir, listOf("-i", video.path, "-i", audio.path, "-i", caption.path,
                    "-map", "0:v:0", "-map", "1:a:0", "-map", "2:s:0", "-t", "29", "-c", "copy",
                    "-c:s", "mov_text", "-movflags", "+faststart"), File(dir, "result.mp4"))
                val mux = elapsed(packing)
                val check = elapsedRealtimeNanos()
                inspect(output, "video/avc", "audio/mp4a-latm", 28_000_000L..30_000_000L, captions = true)
                val name = if (width == 1) "hls-serial" else "hls-parallel"
                report.appendText(timing.report(name, setup, transfer, mux, elapsed(check), output))
            }
        }
    }

    @Test fun lowWebmDashWithSpanishOpus(): Unit = runBlocking {
        dashSample(withText = false)
    }

    @Test fun lowMp4DashWithEnglishFragmentedWebVtt(): Unit = runBlocking {
        dashSample(withText = true)
    }

    private suspend fun dashSample(withText: Boolean) {
        val core = eligible()
        withTimeout(100_000L) {
            val start = elapsedRealtimeNanos()
            val source = Source(dash + "dash.mpd", emptyMap(), "dash")
            val rows = NativeDash.parse(source, text(source.url)).map { it.format }
            val media = metadata(source.url, rows)
            val container = if (withText) "MP4" else "WEBM"
            val format = media.formats.single { it.label.startsWith("144p") && it.label.endsWith(container) }
            val language = media.tracks.single { it.language == "es" && format.withOptions(it, null) != null }
            val subtitles = if (withText) media.captionsFor(format).single {
                it.language == "en" && it.ext == DASH_WVTT
            } else null
            val selected = checkNotNull(format.withOptions(language, subtitles))
            val plan = checkNotNull(media.nativePlan(selected, true))
            check(plan.primary.direct && plan.primary.ext == container.lowercase())
            val voice = checkNotNull(plan.second)
            check(voice.direct && voice.ext == (if (withText) "m4a" else "webm") && "audio_es_" in voice.source.url)
            val setup = elapsed(start)
            ctx.inScratch { dir ->
                val timings = Timings()
                var transfer = 0L
                var mux = 0L
                val worker = NativeTransfer(0, false, { folder, flags, out ->
                    transfer = elapsed(timings.start)
                    val packing = elapsedRealtimeNanos()
                    core.localFfmpeg(folder, flags, out).also { mux = elapsed(packing) }
                }, files = NativeFile(timings::open), segments = NativeHlsClient(2, timings::open))
                val output = worker.save(plan, dir) {}
                val checking = elapsedRealtimeNanos()
                if (withText) {
                    val vtt = File(dir, "text.vtt").readText()
                    check(vtt.startsWith("WEBVTT") && vtt.lineSequence().count { "-->" in it } >= 5)
                    inspect(output, "video/avc", "audio/mp4a-latm", 58_000_000L..62_000_000L, captions = true)
                } else inspect(output, "video/x-vnd.on2.vp9", "audio/opus", 58_000_000L..62_000_000L)
                val name = if (withText) "wvtt" else "dash"
                val mode = if (withText) "dash-mp4-wvtt" else "dash-webm"
                File(ctx.cacheDir, "segments-public-$name.tsv").writeText(columns +
                    timings.report(mode, setup, transfer, mux, elapsed(checking), output))
            }
        }
    }
}
