package org.snapseal.nativeapp

import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Transfer, assembly and validation are separate operations. No network URL is sent to FFmpeg. */
internal class NativeTransfer(
    private val limitKiB: Int, private val attachMetadata: Boolean,
    private val process: (suspend (File, List<String>, File) -> File)?,
    private val files: NativeFile = NativeFile(),
    private val restricted: Boolean = false,
    readDocument: (suspend (String, Int, Map<String, String>) -> String)? = null,
    private val segments: NativeHlsClient = NativeHls.client,
    private val parallelTracks: Boolean = true
) {
    private val readIndex: HlsTextIndexFetch? = if (readDocument == null) segments::documentAt else null
    private val readDocument = readDocument ?: segments::transferDocument

    // The playlist and its fragments need not use the same host. Keep the
    // policy on the stream until each request is filtered for its own URL.
    private fun NativeStream.forTransfer(): NativeStream {
        if (!restricted || direct && !youtubeRequest(source.url)) return this
        val headers = source.headers + ("YouTube-Restrict" to "Strict")
        return copy(source = source.copy(headers = headers))
    }

    suspend fun save(
        plan: NativePlan, dir: File, progress: (TransferProgress) -> Unit
    ): File = withContext(Dispatchers.IO + nativeBandwidth(limitKiB)) {
        check(dir.isDirectory || dir.mkdirs()) { "No se pudo finalizar el archivo." }
        val primary = plan.primary.forTransfer()
        val secondary = plan.second?.forTransfer()
        if (secondary != null && !primary.sameDashOffer(secondary)) invalidDash()
        // A single DASH manifest describes both variants. Parsing a newer manifest for
        // the second track could mix two different editions during a refresh.
        val shared = primary.source.takeIf {
            it.protocol == "dash" && (it == secondary?.source || primary.adapterDash != null)
        }
            ?.let { NativeDash.parse(it, readTrackDocument(it.url, 2_000_000, it.headers)) }
        // Resolve both adapter IDs before starting either transfer. A stale
        // audio selection must not leave an unrequested video on disk.
        val video = primary.bindDashOffer(shared)
        val audio = secondary?.bindDashOffer(shared)
        val aggregate = audio?.let { NativeTrackProgress(video.size, it.size, progress) }
        val parallel = limitKiB == 0 && parallelTracks && coroutineContext.transferUnlimited
        // Only contact the selected caption host once a media track starts
        // delivering data. A completed file or serial mode uses await below.
        val text = plan.captions?.let { selected ->
            async(start = CoroutineStart.LAZY) { captions(dir, selected) }
        }
        suspend fun pull(track: NativeStream, key: String, index: Int): File {
            val report: (TransferProgress) -> Unit = if (aggregate == null) progress
                else { sample -> aggregate.update(index, sample) }
            val update: (TransferProgress) -> Unit = if (text == null || !parallel) report else { sample ->
                if (sample.downloadedBytes > 0 && !text.isActive && !text.isCompleted) text.start()
                report(sample)
            }
            val file = when {
                track.hls -> segments.download(track.source, dir, key, limitKiB, update)
                shared != null -> NativeDash.downloadTrack(track, shared, dir, key, limitKiB, update, segments)
                track.source.protocol == "dash" ->
                    NativeDash.download(track, dir, key, limitKiB, update, segments, ::readTrackDocument)
                track.direct -> files.downloadTrack(track, dir, key, limitKiB, parallel && audio == null, update)
                else -> error("El formato solicitado no está disponible. Prueba con otra calidad.")
            }
            aggregate?.update(index, TransferProgress(99, file.length(), file.length(), false, 0L, true))
            return file
        }
        val other = if (audio != null && parallel) async { pull(audio, "audio", 1) } else null
        val first = pull(video, if (audio == null) "main" else "video", 0)
        val second = other?.await() ?: audio?.let { pull(it, "audio", 1) }
        val subtitles = text?.await()
        ensureActive()
        val encode = plan.convertTo.isNotBlank()
        // Even a stream-copy remux can discard the book's chapter track,
        // artwork and publisher tags. Keep a direct M4B byte-for-byte.
        val keepBook = video.direct && video.ext == "m4b"
        val convert = encode || second != null || subtitles != null || first.extension == "ts" ||
            video.hls || video.source.protocol == "dash" || attachMetadata && process != null && !keepBook
        val format = if (plan.split) plan.format.copy(selector = "video+audio") else plan.format
        // Some complete, directly linked MP4s are collections of fragments.
        // MediaExtractor and gallery apps can otherwise expose only the first
        // fragment's duration. Reuse the validation pass to detect this case.
        var indexFile = false
        if (!convert) {
            validateDownload(first, format) {
                indexFile = process != null && first.extension in setOf("mp4", "m4a")
            }
            if (!indexFile) return@withContext first
        }
        val run = process ?: error("Esta conversión requiere FFmpeg.")
        val ext = outputType(plan, first)
        val output = File(dir, "complete.$ext")
        val args = mutableListOf("-i", first.absolutePath)
        if (second != null) args += listOf("-i", second.absolutePath)
        if (subtitles != null) args += listOf("-i", subtitles.absolutePath)
        val tags = if (attachMetadata) writeChapters(dir, plan.clip, plan.chapters) else null
        if (tags != null) args += listOf("-f", "ffmetadata", "-i", tags.absolutePath)
        when {
            indexFile -> args += listOf("-map", "0:v?", "-map", "0:a?", "-map", "0:s?", "-c", "copy")
            encode -> {
                val encoder = when (plan.convertTo) {
                    "mp3" -> "libmp3lame"
                    "opus" -> "libopus"
                    "m4a" -> "aac"
                    else -> error("Conversión no disponible.")
                }
                args += listOf("-map", "0:a:0", "-vn", "-c:a", encoder)
                if (encoder == "libmp3lame" && plan.format.bitrate == 70) args += listOf("-abr", "1")
                args += listOf("-b:a", "${plan.format.bitrate.coerceIn(64, 320)}k")
            }
            plan.format.audio -> args += listOf("-map", "0:a:0", "-vn", "-c:a", "copy")
            second != null -> args += listOf("-map", "0:v:0", "-map", "1:a:0", "-c", "copy")
            else -> args += listOf("-map", "0:v:0", "-map", "0:a:0?", "-c", "copy")
        }
        if (subtitles != null) {
            val index = if (second == null) 1 else 2
            val language = plan.captions?.language?.takeIf { it.matches(Regex("[A-Za-z0-9_-]{1,32}")) } ?: "und"
            args += listOf("-map", "$index:s:0", "-c:s", if (ext == "mp4") "mov_text" else "webvtt",
                "-metadata:s:s:0", "language=$language")
        }
        if (tags != null) {
            val index = (1 + listOfNotNull(second, subtitles).size).toString()
            args += listOf("-map_metadata", index, "-map_chapters", index)
        }
        // Explicitly use the MP4 muxer for packed Dolby audio. The default
        // iPod muxer selected by an M4A suffix has a narrower codec list.
        if (!encode && ext == "m4a" && first.extension in setOf("ac3", "eac3")) args += listOf("-f", "mp4")
        if (ext == "mp4" || ext == "m4a") args += listOf("-movflags", "+faststart")
        val temporary = mutableListOf<File>()
        try {
            if (video.hls) first.packedMuxInput()?.let { temporary += it; args[1] = it.absolutePath }
            if (audio?.hls == true) second?.packedMuxInput()?.let { temporary += it; args[3] = it.absolutePath }
            ensureActive()
            val result = run(dir, args, output)
            ensureActive()
            validateDownload(result, format)
        } finally {
            temporary.forEach { it.delete() }
        }
    }

    private fun outputType(plan: NativePlan, first: File): String {
        val main = plan.primary
        return when {
            plan.convertTo.isNotBlank() -> plan.convertTo
            plan.format.audio && main.hls && first.extension == "mp3" -> "mp3"
            plan.format.audio -> if (main.hls || main.ext == "aac") "m4a" else main.ext
            main.ext == "webm" && plan.second?.ext !in listOf(null, "webm", "opus") -> "mkv"
            main.ext in setOf("mp4", "mov", "ts") && plan.second?.ext in listOf("webm", "opus") -> "mkv"
            main.hls || main.ext in setOf("mov", "ts") -> "mp4"
            plan.captions != null && main.ext !in setOf("mp4", "webm") -> "mkv"
            else -> main.ext
        }
    }

    private suspend fun readTrackDocument(url: String, limit: Int, headers: Map<String, String>): String =
        TransferRetries().request { readDocument(url, limit, hlsHeaders(url, headers)) }

    private suspend fun captions(dir: File, selected: Subtitle): File {
        // A fragmented subtitle has one retry budget across all its requests.
        val retries = TransferRetries()
        val indexFetch: HlsTextIndexFetch? = if (readIndex == null) null else { url, limit, headers ->
            retries.request { readIndex(url, limit, headers) }
        }
        val text = when {
            selected.isManifestTrack || selected.ext == "vtt" -> selected.manifestVtt(
                restricted, indexFetch = indexFetch,
                binary = { url, limit, headers -> retries.request { segments.subtitleBytes(url, limit, headers) } },
                rangeFetch = { url, range, headers -> retries.request { segments.subtitleRange(url, range, headers) } }
            ) { url, limit, headers ->
                retries.request { readDocument(url, limit, headers) }
            }
            NativeTimedText.supports(selected.ext) -> retries.request {
                NativeTimedText.read(selected.url, restricted)
            } ?: throw IOException("Subtítulos no disponibles.")
            else -> {
                val headers = if (restricted && youtubeRequest(selected.url))
                    mapOf("YouTube-Restrict" to "Strict") else emptyMap()
                retries.request { readDocument(selected.url, 8_000_000, headers) }.removePrefix("\uFEFF")
            }
        }
        currentCoroutineContext().ensureActive()
        if (!text.trimStart().startsWith("WEBVTT") || '\u0000' in text) throw IOException("Subtítulos no disponibles.")
        return File(dir, "text.vtt").apply { writeText(text) }
    }
}

/** ffmetadata carries only bounded local text and chapter offsets in milliseconds. */
internal fun writeChapters(dir: File, clip: Clip, chapters: List<Chapter>): File? {
    fun value(raw: String): String = buildString {
        for (char in raw.take(512)) {
            if (char in "\\=;#") append('\\')
            append(if (char.isISOControl()) ' ' else char)
        }
    }
    val safe = chapters.filter { it.startMs >= 0 && it.startMs < clip.seconds.toLong() * 1000 }
        .distinctBy { it.startMs }.sortedBy { it.startMs }.take(500)
    if (clip.title.isBlank() && clip.author.isBlank() && safe.isEmpty()) return null
    val fields = buildString {
        appendLine(";FFMETADATA1")
        if (clip.title.isNotBlank()) appendLine("title=${value(clip.title)}")
        if (clip.author.isNotBlank()) appendLine("artist=${value(clip.author)}")
        for ((i, part) in safe.withIndex()) {
            appendLine("[CHAPTER]")
            appendLine("TIMEBASE=1/1000")
            appendLine("START=${part.startMs}")
            appendLine("END=${safe.getOrNull(i + 1)?.startMs ?: clip.seconds.toLong() * 1000}")
            appendLine("title=${value(part.title)}")
        }
    }
    return File(dir, "metadata.txt").apply { writeText(fields) }
}
