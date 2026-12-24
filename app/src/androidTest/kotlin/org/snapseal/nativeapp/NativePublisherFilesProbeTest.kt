package org.snapseal.nativeapp

import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.SystemClock.elapsedRealtime
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.net.URI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Explicit opt-in, fixed published files only. No account, queue or MediaStore writes.
 * Never include URLs, headers, titles or exception messages in diagnostics. */
@RunWith(AndroidJUnit4::class)
class NativePublisherFilesProbeTest {
    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val resolver = NativeResolver(false, false)
    private val report get() = File(ctx.cacheDir, "publisher-files.tsv")
    private val spoken = "gettysburg_shurtagal_librivox"
    private val wind = "wind_speed_climatology"
    private val track = "https://www.palcomp3.com.br/ciadavaneira/cuida-bem-dela/"
    private val vimeo = "https://vimeo.com/308824489"
    private val limit = 8L * 1024 * 1024
    private class NoPermission : Exception()
    private class NotOffered : Exception()
    private class Refused : Exception()
    private data class Row(
        val alias: String, var state: String = "timeout", var choices: Int = 0, var expected: Long = 0,
        var bytes: Long = 0, var video: Int = 0, var audio: Int = 0, var declaredAudio: Int = 0,
        var duration: Long = 0, var last: Long = 0, var expectedSeconds: Int = 0, var stage: String = "selection",
        var headerRequests: Int = 0, var headerMs: Long = 0, var silent: Int = 0, var known: Int = 0,
        var conversions: Int = 0, var evidence: String = "catalog"
    ) {
        fun line() = listOf(alias, state, choices, expected, bytes, video, audio, declaredAudio,
            duration, last, expectedSeconds, stage, headerRequests, headerMs, known, silent, conversions,
            evidence).joinToString("\t")
    }

    @Test fun fixedPublicFiles(): Unit = runBlocking(Dispatchers.IO) {
        val switches = InstrumentationRegistry.getArguments().getString("publisherFiles")
        assumeTrue(switches in setOf("archive", "archive-reading", "archive-wind", "palco", "archive,palco", "vimeo"))
        val before = ctx.app.queue.items.value
        assumeTrue(before.none { it.downloading } && ctx.unmeteredWifi())
        report.writeText("site\tresult\tchoices\texpected_bytes\tbytes\tvideo\taudio\tplan_audio\t" +
            "duration_ms\tlast_sample_ms\texpected_s\tstage\theader_requests\theader_ms\tknown\tsilent\t" +
            "conversions\tevidence\n")
        var proceedToWind = switches == "archive-wind"
        if (switches in setOf("archive", "archive-reading", "archive,palco")) {
            var reading: Media? = null
            val proceed = sample("archive-mp3") { row ->
                val media = archive(row, spoken)
                reading = media
                archiveFile(row, media, spoken, "Gettysburg_Address_Lincoln_64kb.mp3", 803_444, "MP3 · 64 kbps")
            }
            val more = proceed && sample("archive-m4b") { row ->
                val media = reading ?: throw NotOffered()
                archiveFile(row, media, spoken, "$spoken.m4b", 228_543, "M4B · Original")
            }
            proceedToWind = more && switches != "archive-reading"
        }
        if (proceedToWind) sample("archive-mp4") { row ->
            archiveFile(row, archive(row, wind), wind, "wind_speed_month.mp4", 42_823, "360p · MP4")
        }
        if ("palco" in switches.orEmpty()) sample("palco-mp3") { row -> palco(row) }
        if (switches == "vimeo") sample("vimeo-cc0") { row -> vimeoFile(row) }
        assertEquals(before, ctx.app.queue.items.value)
        assertTrue(report.readLines().size in 2..5)
    }

    private suspend fun sample(alias: String, run: suspend (Row) -> Unit): Boolean {
        assumeTrue(ctx.app.queue.items.value.none { it.downloading } && ctx.unmeteredWifi())
        val row = Row(alias)
        try {
            withTimeoutOrNull(45_000) { run(row) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: NativeHttpError) {
            row.state = "http-${error.status}"
        } catch (_: ProtectedMedia) {
            row.state = "restricted"
        } catch (_: NoPermission) {
            row.state = "no-permission"
        } catch (_: NotOffered) {
            row.state = "not-offered"
        } catch (_: Refused) {
            row.state = "outside-sample"
        } catch (_: NativeLimit) {
            row.state = "limit"
        } catch (_: java.io.IOException) {
            row.state = "io"
        } catch (_: org.json.JSONException) {
            row.state = "invalid-document"
        } catch (_: IllegalArgumentException) {
            row.state = "invalid-value"
        } catch (_: IllegalStateException) {
            row.state = "validation"
        } catch (_: Exception) {
            row.state = "failed"
        }
        report.appendText(row.line() + "\n")
        return row.state in setOf("verified", "not-offered", "audio-mismatch", "duration-diff")
    }

    private suspend fun archive(row: Row, id: String): Media {
        val page = "https://archive.org/details/$id"
        var began = 0L
        val inspect: ArchiveHeaders = { address, headers, allow ->
            val prefix = "https://archive.org/download/$wind/wind_speed_month."
            if (id != wind || !address.startsWith(prefix) || address.removePrefix(prefix) !in setOf("mp4", "mov", "ogv"))
                throw Refused()
            synchronized(row) {
                row.stage = "headers"
                if (++row.headerRequests > 4) throw Refused()
                if (row.headerRequests == 1) began = elapsedRealtime()
            }
            NativeWeb.open(address, headers, allow)
        }
        val data = NativeProviders.publicFiles(page, archiveHeaders = inspect) { url, cap, headers, allow ->
            row.stage = "catalog"
            val body = NativeWeb.text(url, cap, headers) { it == url && allow(it) }
            row.stage = "rights"
            val meta = JSONObject(body).getJSONObject("metadata")
            val collections = meta.optJSONArray("collection") ?: throw NoPermission()
            fun includes(group: String) = (0 until collections.length()).any { collections.optString(it) == group }
            val permitted = when (id) {
                spoken -> meta.text("licenseurl") in setOf("http://creativecommons.org/licenses/publicdomain/",
                    "https://creativecommons.org/licenses/publicdomain/") &&
                    includes("librivoxaudio")
                wind -> meta.text("rights").equals("Public Domain", true) &&
                    meta.text("creator").startsWith("NASA ") && includes("nasa")
                else -> false
            }
            if (!permitted) throw NoPermission()
            row.stage = "catalog-access"
            body
        } ?: throw NotOffered()
        row.stage = "formats"
        if (row.headerRequests > 0) row.headerMs = elapsedRealtime() - began
        if (id != wind) return resolver.normalize(page, data, "native-public", 0) ?: throw NotOffered()
        val formats = data.optJSONArray("formats").items()
        row.known = formats.count { it.text("archive_audio") in setOf("present", "silent") }
        row.silent = formats.count { it.text("archive_audio") == "silent" }
        row.evidence = formats.singleOrNull { it.text("ext") == "mp4" }
            ?.text("archive_audio").orEmpty().ifEmpty { "unknown" }
        val media = NativeResolver(true, false).normalize(page, data, "native-public", 0) ?: throw NotOffered()
        row.conversions = (media.formats + media.additional).count { it.mp3 || it.conversion.isNotBlank() }
        return media
    }

    private suspend fun archiveFile(
        row: Row, media: Media, id: String, name: String, bytes: Long, label: String
    ) {
        val path = "/$id/$name"
        val url = "https://archive.org/download$path"
        val plan = selected(row, media, url, bytes)
        if (plan.format.label.removeSuffix(" · Sin audio") != label) throw NotOffered()
        transfer(row, plan) { destination ->
            val uri = URI(destination)
            val host = uri.host.orEmpty().lowercase()
            uri.scheme == "https" && uri.port in listOf(-1, 443) && uri.rawUserInfo == null &&
                uri.rawQuery == null && uri.rawFragment == null &&
                (host == "archive.org" || host.endsWith(".archive.org")) &&
                (uri.rawPath == "/download$path" || uri.rawPath.endsWith("/items$path") &&
                    uri.rawPath.removeSuffix("/items$path").matches(Regex("""/[0-9]{1,4}""")))
        }
    }

    private suspend fun palco(row: Row) {
        row.stage = "page"
        val html = NativeWeb.text(track, headers = NativeMusic.pageHeaders(MusicSite.PALCO), allow = { it == track })
        row.stage = "access"
        val doc = NativeMusic.document(track, html) ?: throw NotOffered()
        val script = doc.html.select("script:not([src])").map { it.data().trim() }
            .filter { PalcoState.matches(it) }.singleOrNull() ?: throw NoPermission()
        // This selector requires a positive downloadAllowed value for this exact song.
        val song = PalcoState.read(script, doc.link)?.recording(doc.link) ?: throw NoPermission()
        val asset = doc.link.palcoAudio(song) ?: throw NotOffered()
        val item = doc.recording() ?: throw NotOffered()
        if (item.asset != asset.url || asset.extension != "mp3" || item.preview || asset.preview ||
            URI(item.asset).rawQuery != null || !item.verifyMp3) throw Refused()
        row.stage = "mp3-header"
        val probe = inspectMusicMp3(item) ?: throw NotOffered()
        val data = item.json(probe)
        if (data.optBoolean("snap_preview") || probe.bytes !in 1..limit) throw Refused()
        val media = resolver.normalize(track, data, "native-music", 0) ?: throw NotOffered()
        val plan = selected(row, media, item.asset, probe.bytes)
        transfer(row, plan) { it == item.asset }
    }

    private suspend fun vimeoFile(row: Row) {
        val page = NativeBroadcast.read(vimeo) { url, cap, headers, allow ->
            row.stage = "page"
            NativeWeb.text(url, cap, headers) { it == vimeo && allow(it) }.also { row.stage = "access" }
        }
        val verified = NativeBroadcast.verified(vimeo, page) ?: throw NotOffered()
        if (verified.optBoolean("is_live")) throw Refused()
        val options = verified.getJSONArray("formats").items()
        row.choices = options.size
        if (options.isEmpty()) {
            row.state = "player-only"
            return
        }
        // A CC0 description alone cannot authorize a playback stream.
        // Require both the owner's original statement and an offered file.
        if (!verified.text("title").contains("HUMAN EYE - CC0 - vsn2", true) ||
            !verified.text("description").contains("Download this video", true)) throw NoPermission()
        val candidate = options.filter {
            it.text("protocol") == "https" && it.text("ext") == "mp4" &&
                URI(it.text("url")).rawQuery == null && it.optLong("filesize") in 0..limit
        }.minWithOrNull(compareBy<JSONObject> { it.optLong("filesize").takeIf { n -> n > 0 } ?: Long.MAX_VALUE }
            .thenBy { it.optInt("height") }) ?: throw Refused()
        // Do not fetch manifests, alternates or player configurations.
        verified.put("formats", JSONArray().put(candidate))
        val media = resolver.normalize(vimeo, verified, "native-broadcast", 0) ?: throw NotOffered()
        val address = candidate.text("url")
        val plan = selected(row, media, address, candidate.optLong("filesize"))
        row.choices = options.size
        transfer(row, plan) { it == address }
    }

    private fun selected(row: Row, media: Media, url: String, bytes: Long): NativePlan {
        row.stage = "selection"
        row.expected = bytes
        val options = media.parts.ifEmpty { listOf(media) }.flatMap { part ->
            (part.formats + part.additional).mapNotNull { part.nativePlan(it, false) }
                .filter { it.primary.direct && !it.split && it.convertTo.isEmpty() }
        }
        row.choices = options.size
        val plan = options.singleOrNull { it.primary.source.url == url && it.estimatedBytes == bytes }
            ?: throw NotOffered()
        row.declaredAudio = if (plan.primary.audio) 1 else 0
        row.expectedSeconds = plan.clip.seconds
        if (bytes !in 1..limit && !(row.alias == "vimeo-cc0" && bytes == 0L) ||
            plan.clip.live || row.expectedSeconds > 420) throw Refused()
        return plan
    }

    private suspend fun transfer(row: Row, plan: NativePlan, allowed: (String) -> Boolean) = ctx.inScratch { dir ->
        row.stage = "transfer"
        var requested = false
        val files = NativeFile { address, headers ->
            if (requested || address != plan.primary.source.url || !allowed(address)) throw Refused()
            requested = true
            val connection = NativeWeb.open(address, headers, allowed)
            val size = connection.contentLengthLong
            val video = row.alias == "vimeo-cc0"
            if (video && row.expected == 0L) row.expected = size
            if (size !in 1..limit || size != row.expected ||
                video && !connection.contentType.orEmpty().substringBefore(';').trim().equals("video/mp4", true)) {
                connection.disconnect()
                throw Refused()
            }
            connection
        }
        val direct = if (plan.primary.ext == "m4b")
            NativeTransfer(0, true, { _, _, _ -> error("remux") }, files = files, parallelTracks = false)
            else NativeTransfer(0, false, null, files = files, parallelTracks = false)
        val file = direct.save(plan, dir) { progress ->
            row.bytes = progress.downloadedBytes
            if (row.bytes > row.expected) throw Refused()
        }
        row.bytes = file.length()
        row.stage = "file"
        check(file.extension == plan.primary.ext && row.bytes == row.expected)
        if (file.extension == "m4b") {
            val type = checkNotNull(mediaExtensionMime("m4b"))
            val local = checkNotNull(document(Uri.parse("content://org.snapseal.test/book"), file.name,
                type, row.bytes))
            check(local.format.audio && local.extension == "m4b" && local.mime.startsWith("audio/"))
        }
        verify(row, file, plan)
    }

    private fun verify(row: Row, file: File, plan: NativePlan) {
        row.stage = "timeline"
        val reader = MediaExtractor()
        try {
            reader.setDataSource(file.path)
            for (i in 0 until reader.trackCount) {
                val info = reader.getTrackFormat(i)
                val mime = info.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("audio/")) row.audio++ else if (mime.startsWith("video/")) row.video++ else continue
                if (info.containsKey(MediaFormat.KEY_DURATION))
                    row.duration = maxOf(row.duration, info.getLong(MediaFormat.KEY_DURATION) / 1000)
                reader.selectTrack(i)
                reader.seekTo(0L, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                check(reader.sampleTrackIndex == i && reader.sampleSize > 0)
                var count = 0
                do {
                    check(++count < 50_000)
                    row.last = maxOf(row.last, reader.sampleTime / 1000)
                } while (reader.advance())
                reader.unselectTrack(i)
            }
            row.state = when {
                row.last <= 0 || row.duration <= 0 -> "missing-timeline"
                plan.primary.video && row.video == 0 -> "missing-video"
                row.evidence == "unknown" -> "unconfirmed"
                row.evidence == "silent" && !plan.format.label.endsWith(" · Sin audio") -> "label-mismatch"
                (row.audio > 0) != plan.primary.audio -> "audio-mismatch"
                row.expectedSeconds > 0 && kotlin.math.abs(row.last - row.expectedSeconds * 1000L) > 3000 ->
                    "duration-diff"
                else -> "verified"
            }
        } finally { reader.release() }
    }
}
