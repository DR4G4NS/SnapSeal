package org.snapseal.nativeapp

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.os.StatFs
import androidx.core.net.toUri
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal fun Context.localAudioSource(input: Transfer): Boolean {
    if (input.stage != Stage.DONE || input.privateDownload || input.image) return false
    val uri = input.uri.toUri()
    return when (uri.scheme) {
        "content" -> !uri.authority.isNullOrBlank()
        "file" -> runCatching {
            val path = File(checkNotNull(uri.path)).canonicalFile
            path.toPath().startsWith(cacheDir.canonicalFile.toPath()) && path.isFile
        }.getOrDefault(false)
        else -> false
    }
}

/** Read the same first audio stream selected by -map 0:a:0. A video's
 * picture track can end before or after this stream. Some input containers
 * are known only to FFmpeg, so the source duration is optional.
 */
private fun File.firstAudioLength(checkSample: Boolean): Long? {
    val extractor = MediaExtractor()
    return try {
        extractor.setDataSource(path)
        for (index in 0 until extractor.trackCount) {
            val format = extractor.getTrackFormat(index)
            if (format.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") != true) continue
            if (checkSample) {
                extractor.selectTrack(index)
                if (extractor.sampleSize <= 0L) return null
            }
            return if (format.containsKey(MediaFormat.KEY_DURATION))
                (format.getLong(MediaFormat.KEY_DURATION) / 1000).coerceAtLeast(0L) else 0L
        }
        null
    } finally { extractor.release() }
}

private fun File.reportedDuration(): Long {
    val reader = MediaMetadataRetriever()
    return try {
        reader.setDataSource(path)
        reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
    } finally { reader.release() }
}

internal fun checkConvertedAudio(file: File, expectedMs: Long): Long {
    val problem = "No se pudo verificar el audio convertido."
    check(file.isFile && inspectDownload(file, Format(file.extension, "", true)) == null) { problem }
    val track = runCatching { file.firstAudioLength(checkSample = true) }.getOrNull() ?: error(problem)
    val measured = if (track > 0L) track else runCatching { file.reportedDuration() }.getOrDefault(0L)
    check(validAudioLength(expectedMs, measured)) { problem }
    return measured
}

/** Produces a checked file exclusively in the caller's private working
 * directory. Tests can exercise the real encoders without publishing media.
 */
internal suspend fun Context.convertTemporary(
    source: Transfer, dir: File, codec: String, rate: Int, cut: Cut,
    report: (AudioUpdate) -> Unit = {}
): File = withContext(Dispatchers.IO) {
    require(codec in setOf("mp3", "m4a", "opus") && rate in 64..320)
    require(localAudioSource(source))
    val original = File(dir, "input")
    require(dir.canonicalFile.parentFile == File(cacheDir, "conversion").canonicalFile && dir.isDirectory)
    require(!File(dir, "audio.$codec").exists())
    val duration = localMetadata(source).durationMs
    check(cut.valid(duration)) { "Revisa el inicio y el fin del fragmento." }
    val expectedSize = expectedAudioBytes(cut.length(duration), rate)
    if (!audioSpaceFits(StatFs(dir.path).availableBytes, source.size, expectedSize)) throw AudioOutOfSpace()
    report(AudioUpdate(AudioStep.READING, total = source.size))
    ensureActive()
    check(original.createNewFile())
    var percent = 0
    contentResolver.openInputStream(source.uri.toUri())?.use { input ->
        original.outputStream().use { output ->
            input.copyChecked(output, source.size) { bytes ->
                if (source.size > 0) {
                    val update = AudioUpdate(AudioStep.READING, bytes, source.size)
                    if (update.percent > percent) {
                        percent = update.percent
                        report(update)
                    }
                }
            }
        }
    } ?: error("No se pudo leer el archivo seleccionado.")
    ensureActive()
    val track = runCatching { original.firstAudioLength(checkSample = false) }.getOrNull() ?: 0L
    val measured = track.takeIf { it > 0L } ?: duration
    // An explicit selection may cross a short silent tail of a video.
    check(measured <= 0 || cut.start < measured) { "Revisa el inicio y el fin del fragmento." }
    val length = cut.length(measured)
    if (!audioSpaceFits(StatFs(dir.path).availableBytes, 0, expectedAudioBytes(length, rate)))
        throw AudioOutOfSpace()
    report(AudioUpdate(AudioStep.CONVERTING, total = length))
    val converted = app.engine.convert(original, dir, codec, rate, cut.start, cut.end) { position ->
        report(AudioUpdate(AudioStep.CONVERTING, position, length))
    }
    ensureActive()
    report(AudioUpdate(AudioStep.CHECKING))
    // If only the container duration is known on a video, never assume
    // the picture and audio end together.
    val expected = if (track > 0L || source.format.audio || cut.end > 0L) length else 0L
    checkConvertedAudio(converted, expected)
    ensureActive()
    // This file is our own scratch copy. Free it before writing a second
    // instance of the result to MediaStore or the chosen document provider.
    original.delete()
    converted
}

internal suspend fun Context.convertAudio(
    input: Transfer, name: String, codec: String, rate: Int, cut: Cut,
    registered: (Transfer) -> Unit = {}, report: (AudioUpdate) -> Unit = {}
): Transfer = inScratch { folder ->
    val converted = convertTemporary(input, folder, codec, rate, cut, report)
    report(AudioUpdate(AudioStep.SAVING))
    val result = importOutput(name, converted, true)
    registered(result)
    report(AudioUpdate(AudioStep.DONE))
    result
}
