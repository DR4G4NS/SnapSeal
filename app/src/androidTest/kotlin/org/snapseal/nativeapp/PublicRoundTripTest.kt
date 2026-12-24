package org.snapseal.nativeapp

import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.SystemClock.elapsedRealtime
import android.view.WindowManager
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.net.URI
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Small public fixtures only. Never enqueue, publish, sign in, capture a
 * frame, accept an arbitrary location or leave media in the user's library. */
@RunWith(AndroidJUnit4::class)
class PublicRoundTripTest {
    private val inst get() = InstrumentationRegistry.getInstrumentation()
    private val ctx get() = inst.targetContext
    private val args get() = InstrumentationRegistry.getArguments()
    private val sites = setOf("Instagram", "Facebook", "Instagram Reels", "Threads", "Kwai",
        "SnackVideo", "Snapchat", "Bluesky", "Pinterest", "Vevo", "Funny or Die", "Metatube",
        "Bandcamp", "PeerTube", "Mixcloud", "Internet Archive", "Dailymotion", "TED", "ICC Cricket")
    private val larger by lazy { args.getString("largerSamples") == "true" }
    private val limit get() = (if (larger) 40L else 12L) * 1024 * 1024
    private val used = AtomicLong()
    private class Pause : CancellationException()
    private class Budget : IllegalStateException()
    private data class Row(
        var status: String = "timeout", var mode: String = "-", var resolve: Long = -1, var first: Long = -1,
        var paused: Long = 0, var partial: Long = 0, var renewed: Boolean = false, var transfer: Long = -1,
        var bytes: Long = 0, var audio: Int = 0, var video: Int = 0, var ms: Long = 0,
        var expected: Int = 0, var expectsAudio: Boolean = false, var lastMs: Long = 0,
        var saved: Long = 0, var reused: Long = 0
    ) {
        fun line() = listOf(status, mode, resolve, first, paused, partial, if (renewed) 1 else 0, transfer,
            bytes, audio, video, ms, expected, if (expectsAudio) 1 else 0, lastMs, saved, reused).joinToString("\t")
    }

    private fun verify(file: File, report: Row, format: Format) {
        report.bytes = file.length()
        check(report.bytes > 0)
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.path)
            for (i in 0 until extractor.trackCount) {
                val row = extractor.getTrackFormat(i)
                val mime = row.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("video/")) report.video++
                else if (mime.startsWith("audio/")) report.audio++
                else continue
                if (row.containsKey(MediaFormat.KEY_DURATION))
                    report.ms = maxOf(report.ms, row.getLong(MediaFormat.KEY_DURATION) / 1000)
                extractor.selectTrack(i)
                extractor.seekTo(0L, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                check(extractor.sampleTrackIndex == i && extractor.sampleSize > 0)
                // Fragmented MP4 can declare the first fragment's duration
                // in its header. Check the sample timeline independently.
                var count = 0
                do {
                    report.lastMs = maxOf(report.lastMs, extractor.sampleTime / 1000)
                    check(++count < 160000)
                } while (extractor.advance())
                extractor.unselectTrack(i)
            }
            report.status = when {
                !format.audio && report.video == 0 -> "missing-video"
                report.expectsAudio && report.audio == 0 -> "missing-audio"
                report.ms <= 0L && report.lastMs <= 0L -> "duration-unavailable"
                report.lastMs <= 0L -> "empty-timeline"
                report.ms > 0L && kotlin.math.abs(report.lastMs - report.ms) > 3000L -> "container-duration-diff"
                report.expected > 0 && kotlin.math.abs(report.lastMs - report.expected * 1000L) > 3000 -> "duration-diff"
                else -> "verified"
            }
        } finally {
            extractor.release()
        }
    }

    private fun samplePlan(media: Media, engine: Engine): NativePlan {
        val plans = (media.formats + media.additional).filter { !it.mp3 && it.conversion.isBlank() }
            .mapNotNull { media.nativePlan(it, engine.canConvert) }
        return plans.filter { !it.format.audio || plans.none { p -> !p.format.audio } }
            .filter { it.estimatedBytes <= limit }
            .minWithOrNull(compareBy<NativePlan> { !it.primary.audio && !it.split }
                .thenBy { it.primary.height.takeIf { h -> h > 0 } ?: Int.MAX_VALUE }
                .thenBy { it.estimatedBytes.takeIf { n -> n > 0L } ?: Long.MAX_VALUE })
            ?: if (plans.isEmpty()) error("No compatible plan") else throw Budget()
    }

    private fun publicLinks(): Map<String, String> {
        val links = JSONArray(inst.context.assets.open("public_media.json").bufferedReader().use { it.readText() })
            .items().associate { it.getString("name") to it.getString("url") }
        require(links.keys.containsAll(sites))
        return links
    }

    /** Only compare playlists for two independent page loads. Persist boolean
     * metrics, never the addresses of the presentation or its segments. */
    @Test fun compareRenewedPlaylists(): Unit = runBlocking(Dispatchers.IO) {
        val site = args.getString("planRenewal")
        assumeTrue(site == "Dailymotion" || site == "Pinterest")
        assumeTrue(ctx.unmeteredWifi() && ctx.app.queue.items.value.none { it.downloading })
        val address = publicLinks().getValue(checkNotNull(site))
        suspend fun read(): NativeHlsPlan {
            check(ctx.unmeteredWifi())
            val engine = Engine(ctx, nativeOnly = true)
            val plan = samplePlan(engine.inspect(address), engine)
            check(!plan.split && plan.primary.hls)
            val source = plan.primary.source
            val doc = NativeHls.client.documentAt(source.url, NATIVE_HLS_MANIFEST_LIMIT, source.headers)
            return parseNativeHls(doc.text, doc.url, source.hlsVariables) { }
                .also { check(it.ended && it.parts.isNotEmpty()) }
        }
        val report = File(ctx.cacheDir, "plan-renewal.tsv")
        report.writeText("site\tresult\tparts_a\tparts_b\tplaylist\tsequence\ttimeline\tauthority\tpath\tquery\tparts\n")
        try {
            val first = read()
            val second = read()
            val pairs = first.parts.zip(second.parts)
            fun same(predicate: (NativeHlsPart, NativeHlsPart) -> Boolean) =
                first.parts.size == second.parts.size && pairs.all { (a, b) -> predicate(a, b) }
            val metrics = listOf(
                first.url == second.url, first.sequence == second.sequence,
                same { a, b -> a.copy(url = b.url) == b },
                same { a, b -> URI(a.url).rawAuthority == URI(b.url).rawAuthority },
                same { a, b -> URI(a.url).rawPath == URI(b.url).rawPath },
                same { a, b -> URI(a.url).rawQuery == URI(b.url).rawQuery },
                first.parts == second.parts
            ).joinToString("\t") { if (it) "1" else "0" }
            report.appendText("$site\tcompared\t${first.parts.size}\t${second.parts.size}\t$metrics\n")
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (e: Exception) {
            report.appendText("$site\t${e.javaClass.simpleName}\n")
        }
    }

    private suspend fun transfer(address: String, row: Row, refresh: Boolean) = ctx.inScratch { dir ->
        val begin = elapsedRealtime()
        var engine = Engine(ctx, nativeOnly = true)
        val media = engine.inspect(address)
        row.resolve = elapsedRealtime() - begin
        row.expected = media.clip.seconds
        if (media.clip.live || row.expected > (if (larger) 900 else 420)) throw Budget()
        val plan = samplePlan(media, engine)
        row.mode = if (plan.split) "split" else if (plan.primary.hls) "hls" else if (plan.primary.direct) "direct" else "dash"
        row.expectsAudio = plan.format.audio || plan.split || plan.primary.audio
        val start = elapsedRealtime()
        val high = AtomicLong()
        val durable = args.getString("durablePause") == "true"
        suspend fun save(pause: Boolean) = engine.save(address, plan.format, dir, resumeTask = dir.name) { sample ->
            val bytes = sample.downloadedBytes
            check(sample.savedBytes in 0..bytes && sample.reusedBytes in 0..sample.savedBytes)
            if (!pause) row.reused = sample.reusedBytes
            if (bytes > 0) {
                if (row.first < 0) row.first = elapsedRealtime() - start
                val before = high.getAndUpdate { maxOf(it, bytes) }
                val total = used.addAndGet((bytes - before).coerceAtLeast(0))
                if (bytes > limit || sample.totalBytes > limit && !sample.estimated || total > 96L * 1024 * 1024)
                    throw Budget()
                if (pause && !sample.finishing && bytes >= 512 && (!durable || sample.savedBytes >= 4096) &&
                    (sample.totalBytes <= 0 || bytes < sample.totalBytes)) {
                    row.paused = bytes
                    row.saved = sample.savedBytes
                    throw Pause()
                }
            }
        }
        val file = try {
            save(true)
        } catch (_: Pause) {
            currentCoroutineContext().ensureActive()
            row.partial = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
            if (refresh) {
                engine = Engine(ctx, nativeOnly = true)
                row.renewed = true
            }
            save(false)
        }
        row.transfer = elapsedRealtime() - start
        verify(file, row, plan.format)
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private suspend fun playInMemory(page: OpenMusicPage, bytes: ByteArray, row: Row) =
        kotlinx.coroutines.withContext(Dispatchers.Main.immediate) {
            val player = androidx.media3.exoplayer.ExoPlayer.Builder(ctx).build()
            try {
                player.volume = 0f
                player.setMediaSource(openMusicSample(page, bytes))
                player.prepare()
                player.play()
                check(withTimeoutOrNull(10_000L) {
                    while (player.currentPosition < 500) {
                        player.playerError?.let { throw it }
                        kotlinx.coroutines.delay(40L)
                    }
                    true
                } == true)
                row.ms = player.duration
                row.lastMs = player.currentPosition
                row.audio = if (player.audioFormat != null) 1 else 0
                check(row.audio == 1 && player.videoFormat == null && row.ms in 500L..30_000L)
            } finally {
                player.release()
            }
        }

    /** Individual, fixed public works credited in docs/COBERTURA.md. This
     * opt-in check never publishes files or uses an authenticated profile.
     * A site offering only a card or its own player ends the sample there. */
    @Test fun additionalPublicWork(): Unit = runBlocking(Dispatchers.IO) {
        val samples = mapOf(
            "short" to "https://www.youtube.com/shorts/J9gNEY077hg",
            "interview" to "https://www.youtube.com/shorts/8hVPLYEIlD8",
            "music" to "https://music.youtube.com/watch?v=0ROtjHmY6-M",
            "titan" to "https://soundcloud.com/scottbuckley/titan-cc-by",
            "apollo" to "https://soundcloud.com/nasa/apollo-13-houston-weve-had-a",
            "deezer" to "https://www.deezer.com/track/571361852",
            "pass" to "https://www.deezer.com/us/track/1205610772",
            "convergence" to "https://www.deezer.com/us/track/3929080151"
        )
        val name = args.getString("publicWork") ?: ""
        assumeTrue(name in samples)
        require(!larger && ctx.packageName == "org.snapseal.nativeapp.qa")
        assumeTrue(ctx.unmeteredWifi() && ctx.app.queue.items.value.none { it.downloading })
        val url = samples.getValue(name)
        val before = ctx.app.queue.items.value
        val report = File(ctx.cacheDir, "public-work.tsv")
        val row = Row()
        val short = name == "short" || name == "interview"
        val engine = Engine(ctx, nativeOnly = !short && name != "music")
        var usedAdapter = false
        var choices = 0
        engine.timings = { stage, _ -> if (stage == "adapter") usedAdapter = true }
        suspend fun sample() {
            val start = elapsedRealtime()
            if (name in setOf("deezer", "pass", "convergence")) {
                val origin = checkNotNull(NativeOpenMusic.link(url))
                val card = NativeOpenMusic.load(origin)
                if (card == null) {
                    row.status = "no-card"
                    return
                }
                row.resolve = elapsedRealtime() - start
                check(origin.identifies(card.origin))
                val title = when (name) {
                    "pass" -> "This Too Shall Pass"
                    "convergence" -> "Convergence"
                    else -> "Titan"
                }
                if (!card.title.contains(title, true) || !card.artist.contains("Buckley", true)) {
                    row.status = "unconfirmed"
                    return
                }
                if (card.preview == null) {
                    row.status = "card"
                    return
                }
                row.mode = "memory"
                val previewStart = elapsedRealtime()
                val bytes = NativeOpenMusicPreview.bytes(card)
                row.transfer = elapsedRealtime() - previewStart
                row.bytes = bytes.size.toLong()
                playInMemory(card, bytes, row)
                row.status = "preview-only"
                return
            }
            val media = engine.inspect(url)
            row.resolve = elapsedRealtime() - start
            row.expected = media.clip.seconds
            choices = (media.formats + media.additional).size
            val same = when (name) {
                "short" -> media.clip.seconds in 29..33 && (media.clip.title.contains("Кубдари", true) ||
                    media.clip.author.contains("Zdanevich", true))
                "interview" -> media.clip.seconds in 1..62 &&
                    media.clip.author.replace(" ", "").contains("ymhstudios", true)
                "music", "titan" -> media.clip.seconds in 170..182 && media.clip.title.contains("Titan", true) &&
                    (media.clip.author + media.clip.title).contains("Buckley", true)
                "apollo" -> media.clip.seconds in 1..120 && media.clip.title.contains("Houston", true) &&
                    (media.clip.author + media.clip.title).contains("NASA", true)
                else -> false
            }
            if (!same || media.clip.live || media.clip.url != url) {
                row.status = "unconfirmed"
                return
            }
            val plan = (media.formats + media.additional).asSequence()
                .filter { !it.mp3 && it.conversion.isEmpty() && it.audio != short }
                .mapNotNull { media.nativePlan(it, engine.canConvert) }
                .filter { it.estimatedBytes in 0..limit && it.captions == null &&
                    (it.primary.video && short || it.primary.audio && !it.primary.video && !short) }
                .minWithOrNull(compareBy<NativePlan> { !it.primary.hls }.thenBy { it.primary.height }
                    .thenBy { it.estimatedBytes.takeIf { size -> size > 0 } ?: Long.MAX_VALUE })
            if (plan == null) {
                row.status = "no-plan"
                return
            }
            row.mode = if (plan.split) "split" else if (plan.primary.hls) "hls"
                else if (plan.primary.direct) "direct" else "dash"
            row.expectsAudio = plan.format.audio || plan.split || plan.primary.audio
            val begins = elapsedRealtime()
            ctx.inScratch { dir ->
                val transfer = NativeTransfer(0, false, if (engine.canConvert) engine::localFfmpeg else null,
                    restricted = ctx.prefs.getBoolean("youtubeRestricted", false))
                val file = transfer.save(plan, dir) { progress ->
                    if (progress.downloadedBytes > 0 && row.first < 0) row.first = elapsedRealtime() - begins
                    if (progress.downloadedBytes > limit || progress.totalBytes > limit && !progress.estimated) throw Budget()
                }
                row.transfer = elapsedRealtime() - begins
                check(file.length() in 1..limit)
                verify(file, row, plan.format)
            }
        }
        try {
            withTimeoutOrNull(110_000L) { sample() }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Budget) {
            row.status = "budget"
        } catch (e: NativeHttpError) {
            row.status = "http-${e.status}"
        } catch (_: ProtectedMedia) {
            row.status = "restricted"
        } catch (_: PublicPlayers) {
            row.status = "official-player"
        } catch (_: YouTubeAccessDenied) {
            row.status = "restricted"
        } catch (e: Exception) {
            val line = e.stackTrace.firstOrNull { it.className.startsWith("org.snapseal.nativeapp.") }
            row.status = when (e.message) {
                NOT_FOUND -> "not-found"
                NO_FORMATS, NO_PUBLIC_FORMATS -> "no-formats"
                else -> e.javaClass.simpleName + "-" + line?.fileName + "-" + line?.lineNumber
            }
        }
        report.writeText("sample\tadapter\toptions\tresult\tmode\tresolve_ms\tfirst_ms\tpaused_at\tpartial_storage\tfresh_reader\ttransfer_ms\tbytes\taudio\tvideo\tduration_ms\texpected_s\texpects_audio\tlast_sample_ms\tsaved_bytes\treused_bytes\n" +
            "$name\t$usedAdapter\t$choices\t${row.line()}\n")
        assertEquals(before, ctx.app.queue.items.value)
    }

    @Test fun selectedPublicFiles(): Unit = runBlocking(Dispatchers.IO) {
        assumeTrue(args.getString("verifiedSamples") == "public")
        assumeTrue(ctx.unmeteredWifi() && ctx.app.queue.items.value.none { it.downloading })
        val selection = args.getString("sampleNames").orEmpty().split(',').filter(String::isNotBlank)
        require(sites.containsAll(selection))
        if (larger) require(selection.size in 1..3 && selection.all { it in setOf("Kwai", "ICC Cricket", "TED") })
        val links = publicLinks()
        val report = File(ctx.cacheDir, "public-files.tsv")
        report.writeText("site\tresult\tmode\tresolve_ms\tfirst_ms\tpaused_at\tpartial_storage\tfresh_reader\ttransfer_ms\tbytes\taudio\tvideo\tduration_ms\texpected_s\texpects_audio\tlast_sample_ms\tsaved_bytes\treused_bytes\n")
        val before = ctx.app.queue.items.value
        val chosen = selection.ifEmpty { sites.toList() }
        ActivityScenario.launch(MainActivity::class.java).use { screen ->
            screen.onActivity { it.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
            for (site in chosen) {
                assumeTrue(ctx.unmeteredWifi() && ctx.app.queue.items.value.none { it.downloading })
                val row = Row()
                try {
                    if (used.get() > 96L * 1024 * 1024 - limit) throw Budget()
                    withTimeoutOrNull(45000L) { transfer(links.getValue(site), row, args.getString("renew") == "true") }
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: Budget) {
                    row.status = "budget"
                } catch (http: NativeHttpError) {
                    row.status = "http-${http.status}"
                } catch (e: Exception) {
                    val line = e.stackTrace.firstOrNull { it.className.startsWith("org.snapseal.nativeapp.") }
                    row.status = e.javaClass.simpleName + "-" + line?.fileName + "-" + line?.lineNumber
                }
                report.appendText("$site\t${row.line()}\n")
                assertEquals(before, ctx.app.queue.items.value)
            }
        }
        assertEquals(chosen.size + 1, report.readLines().size)
    }
}
