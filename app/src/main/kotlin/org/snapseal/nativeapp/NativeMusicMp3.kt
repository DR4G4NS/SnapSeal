package org.snapseal.nativeapp

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

internal data class MusicMp3(val seconds: Int, val bytes: Long)

private val mpeg1Rates = intArrayOf(0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320)
private val mpeg2Rates = intArrayOf(0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160)
private val sampleRates = intArrayOf(44_100, 48_000, 32_000)
private data class MusicFrame(
    val rate: Int, val hz: Int, val samples: Int, val length: Int, val xingOffset: Int
)

private fun ByteArray.number(index: Int) = this[index].toInt() and 255
private fun ByteArray.unsignedWord(offset: Int): Long {
    var result = 0L
    for (i in offset..offset + 3) result = (result shl 8) or number(i).toLong()
    return result
}

private fun ByteArray.frame(offset: Int): MusicFrame? {
    if (offset < 0 || offset + 4 > size || number(offset) != 255) return null
    val second = number(offset + 1)
    if (second and 0xe6 != 0xe2) return null
    val version = (second ushr 3) and 3
    if (version == 1) return null
    val parameters = number(offset + 2)
    val rateIndex = parameters ushr 4
    if (rateIndex !in 1..14) return null
    val half = version != 3
    val rate = (if (half) mpeg2Rates else mpeg1Rates)[rateIndex]
    val base = sampleRates.getOrNull((parameters ushr 2) and 3) ?: return null
    val hz = base / when (version) { 0 -> 4; 2 -> 2; else -> 1 }
    val samples = if (half) 576 else 1152
    val length = samples / 8 * rate * 1000 / hz + ((parameters ushr 1) and 1)
    val mono = number(offset + 3) ushr 6 == 3
    val side = if (half) { if (mono) 9 else 17 } else { if (mono) 17 else 32 }
    return MusicFrame(rate, hz, samples, length, offset + 4 + side + if (second and 1 == 0) 2 else 0)
}

internal fun musicAudioOffset(header: ByteArray): Int? {
    if (header.size < 10) return null
    if (String(header, 0, 3, Charsets.ISO_8859_1) != "ID3") return 0
    var start = 0
    for (i in 6..9) {
        if (header.number(i) > 127) return null
        start = (start shl 7) or header.number(i)
    }
    val footer = header.number(3) == 4 && header.number(5) and 16 != 0
    return start + if (footer) 20 else 10
}

/** Distinguish a public preview from the length of the complete recording.
 * Prefer Xing/Info frame counts. Estimate CBR only after matching consecutive
 * frames of the same rate. No audio is retained after this bounded inspection.
 */
internal fun musicMp3Info(header: ByteArray, bytes: Long): MusicMp3? {
    if (header.size < 12) return null
    val start = musicAudioOffset(header) ?: return null
    for (offset in start until minOf(start + 2048, header.size - 4)) {
        val first = header.frame(offset) ?: continue
        val marker = first.xingOffset
        if (marker + 12 > header.size || header.frame(offset + first.length)?.hz != first.hz) continue
        val tag = String(header, marker, 4, Charsets.ISO_8859_1)
        val duration = if (tag == "Xing" || tag == "Info") {
            val flags = header.number(marker + 7)
            if (flags and 1 == 0) return MusicMp3(0, bytes)
            val count = header.unsignedWord(marker + 8)
            val seconds = count * first.samples.toDouble() / first.hz
            // A clipped or truncated MP3 can retain the original full-length
            // tag. Do not use that duration when it exceeds the available data.
            if (bytes > 0) {
                val expected = when {
                    flags and 2 != 0 && marker + 16 <= header.size -> header.unsignedWord(marker + 12)
                    tag == "Info" -> (seconds * first.rate * 125).toLong()
                    else -> 0L
                }
                if (expected > bytes - offset + maxOf(4096L, expected / 100)) return null
            }
            seconds
        } else {
            var next = offset
            var count = 0
            while (count < 12) {
                val frame = header.frame(next) ?: break
                if (frame.hz != first.hz || frame.rate != first.rate) return MusicMp3(0, bytes)
                next += frame.length
                count++
            }
            if (count < 4 || bytes < next) return MusicMp3(0, bytes)
            (bytes - offset) * 8.0 / (first.rate * 1000)
        }
        return MusicMp3(duration.takeIf { it in 0.0..604800.0 }?.roundToInt() ?: 0, bytes)
    }
    return null
}

private const val MP3_WINDOW = 32_768
private class MusicWindow(val data: ByteArray, val total: Long, val tag: String?)

private suspend fun musicWindow(song: MusicRecording, start: Int): MusicWindow? = withContext(Dispatchers.IO) {
    val range = "bytes=$start-${start + MP3_WINDOW - 1}"
    val response = NativeWeb.open(song.asset, mapOf("Range" to range)) {
        if (it != song.asset) PageMedia.checkRedirect(it)
        song.link.site.asset(it) != null
    }
    val socket = NativeConnection(response, coroutineContext)
    try {
        ensureActive()
        response.requireMediaBody()
        val span = responseSpan(response.responseCode, response.contentLengthLong,
            response.getHeaderField("Content-Range")) ?: return@withContext null
        if (span.from != start.toLong() || response.contentEncoding.orEmpty().lowercase() !in setOf("", "identity"))
            return@withContext null
        val buffer = ByteArray(MP3_WINDOW)
        var read = 0
        response.inputStream.use { stream ->
            while (read < buffer.size) {
                ensureActive()
                val n = stream.read(buffer, read, buffer.size - read)
                if (n <= 0) break
                read += n
            }
        }
        ensureActive()
        if (span.length >= 0 && read.toLong() < minOf(span.length, MP3_WINDOW.toLong())) return@withContext null
        MusicWindow(buffer.copyOf(read), span.total.coerceAtLeast(0L), response.getHeaderField("ETag"))
    } finally { socket.close() }
}

/** Large cover images can occupy the whole first range. Read a second range
 * from the declared ID3 boundary instead of loading a multi-megabyte cover.
 */
internal suspend fun inspectMusicMp3(song: MusicRecording): MusicMp3? {
    val head = musicWindow(song, 0) ?: return null
    val offset = musicAudioOffset(head.data) ?: return null
    if (offset == 0 || offset + 8192 <= head.data.size) return musicMp3Info(head.data, head.total)
    if (offset > 8_388_608 || offset >= head.total) return null
    val audio = musicWindow(song, offset) ?: return null
    if (audio.total != head.total || audio.tag != head.tag) return null
    return musicMp3Info(audio.data, audio.total - offset)?.copy(bytes = head.total)
}
