package org.snapseal.nativeapp

import java.io.RandomAccessFile
import kotlinx.coroutines.currentCoroutineContext

internal enum class NativeHlsContainer(val suffix: String) {
    TS("ts"), MP4("mp4"), ADTS("aac"), MP3("mp3"), AC3("ac3"), EAC3("eac3"), WEBM("webm")
}

private val mpeg1Rates = intArrayOf(0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320)
private val mpeg2Rates = intArrayOf(0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160)
private val mpegSampleRates = intArrayOf(44_100, 48_000, 32_000)
private val ac3Rates = intArrayOf(32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 384, 448, 512, 576, 640)

/** The ID3 length is synchsafe and excludes the header and optional footer. */
internal fun packedTagLength(head: ByteArray): Int {
    if (head[0] != 0x49.toByte() || head[1] != 0x44.toByte() || head[2] != 0x33.toByte()) return 0
    var size = 0
    for (i in 6..9) {
        hlsRequire(head[i] >= 0)
        size = (size shl 7) or head[i].toInt()
    }
    if (head[3] == 4.toByte() && head[5].toInt() and 0x10 != 0) size += 10
    hlsRequire(size <= 4 * 1024 * 1024)
    return size + 10
}

/** Check packet boundaries as buffers arrive. In particular an HTTP 200 error
 * document must never be recorded as a completed segment. ID3 tags may precede
 * packed audio frames and need not fit in a single receive buffer.
 */
internal class NativeHlsProbe(
    private val map: Boolean, previous: NativeHlsContainer?, plan: NativeHlsPlan
) {
    private val webm = plan.webm
    private var kind = when {
        !map -> previous
        webm != null -> NativeHlsContainer.WEBM
        plan.allowTsMap -> null
        else -> NativeHlsContainer.MP4
    }
    private var packets = 0
    private val head = ByteArray(10)
    private var used = 0
    private var remaining = 0

    private fun byte(index: Int) = head[index].toInt() and 255

    private fun frame(type: NativeHlsContainer, length: Int) {
        hlsRequire((kind == null || kind == type) && length > used)
        kind = type
        remaining = length - used
        packets++
    }

    /** ADTS and MPEG Layer III share the initial sync byte. The layer bits
     * distinguish them. Decode the bitrate anew on each frame for VBR. */
    private fun mpegAudio() {
        if (byte(1) and 0xf6 == 0xf0) {
            hlsRequire(byte(2) and 0x3c != 0x3c)
            val size = ((byte(3) and 3) shl 11) or (byte(4) shl 3) or (byte(5) ushr 5)
            if (byte(1) and 1 == 0) hlsRequire(size > 9)
            return frame(NativeHlsContainer.ADTS, size)
        }
        val version = (byte(1) ushr 3) and 3
        val rate = byte(2) ushr 4
        val sample = (byte(2) ushr 2) and 3
        hlsRequire(byte(1) and 0xe6 == 0xe2 && version != 1 && rate in 1..14 && sample != 3 && byte(3) and 3 != 2)
        val sampleRate = mpegSampleRates[sample] / when (version) { 3 -> 1; 2 -> 2; else -> 4 }
        val slots = if (version == 3) 144_000 * mpeg1Rates[rate] else 72_000 * mpeg2Rates[rate]
        frame(NativeHlsContainer.MP3, slots / sampleRate + ((byte(2) ushr 1) and 1))
    }

    /** ETSI TS 102 366, section 4.3 and annex E. AC-3 lengths are in
     * 16-bit words. At 44.1 kHz the low size bit chooses the extra word. */
    private fun dolbyAudio() {
        hlsRequire(byte(1) == 0x77)
        val frequency = byte(4) ushr 6
        when (byte(5) ushr 3) {
            in 0..8 -> {
                val code = byte(4) and 63
                val rate = ac3Rates.getOrNull(code / 2) ?: invalidHls()
                val words = when (frequency) {
                    0 -> rate * 2
                    1 -> rate * 320 / 147 + (code and 1)
                    2 -> rate * 3
                    else -> invalidHls()
                }
                frame(NativeHlsContainer.AC3, words * 2)
            }
            in 11..16 -> {
                hlsRequire(byte(2) ushr 6 != 3 && (frequency != 3 || byte(4) and 0x30 != 0x30))
                val words = ((byte(2) and 7) shl 8) + byte(3) + 1
                frame(NativeHlsContainer.EAC3, words * 2)
            }
            else -> invalidHls()
        }
    }

    fun feed(buffer: ByteArray, size: Int) {
        // A TS initialization begins on a packet boundary. A valid MP4 box
        // cannot start with 0x47 in a fragment of at most 512 MiB.
        if (map && kind == null && size > 0) {
            kind = if (buffer[0] == 0x47.toByte()) NativeHlsContainer.TS else NativeHlsContainer.MP4
        }
        if (kind == NativeHlsContainer.MP4 || kind == NativeHlsContainer.WEBM) return
        var offset = 0
        while (offset < size) {
            if (remaining > 0) {
                val count = minOf(remaining, size - offset)
                remaining -= count
                offset += count
                continue
            }
            if (used == 0) head[used++] = buffer[offset++]
            if (map) hlsRequire(byte(0) == 0x47)
            val needed = when (byte(0)) {
                0x47 -> 4
                0x0b -> 6
                0xff -> 7
                0x49 -> 10
                else -> invalidHls()
            }
            val read = minOf(needed - used, size - offset)
            buffer.copyInto(head, used, offset, offset + read)
            used += read
            offset += read
            if (used != needed) break
            when (needed) {
                4 -> {
                    hlsRequire(kind == null || kind == NativeHlsContainer.TS)
                    if (byte(3) and 0xc0 != 0) throw ProtectedMedia()
                    hlsRequire(byte(3) and 0x30 != 0 && byte(1) and 0x80 == 0)
                    if (map) hlsRequire(packets < TS_MAP_MAX_PACKETS)
                    kind = NativeHlsContainer.TS
                    remaining = 188 - 4
                    packets++
                }
                6 -> dolbyAudio()
                7 -> mpegAudio()
                10 -> {
                    remaining = packedTagLength(head) - 10
                    hlsRequire(remaining >= 0)
                }
            }
            used = 0
        }
    }

    suspend fun finish(file: RandomAccessFile, start: Long, end: Long): NativeHlsContainer {
        when (kind) {
            NativeHlsContainer.MP4 -> try { validateBoxes(file, start, end, map) } finally { file.seek(end) }
            NativeHlsContainer.WEBM -> try {
                NativeDashWebm(file, start, end, currentCoroutineContext()).verify(checkNotNull(webm), map)
            } finally { file.seek(end) }
            else -> {
                hlsRequire(used == 0 && remaining == 0 && packets > 0)
                if (map) try {
                    validateTsMap(file, start, end)
                } finally { file.seek(end) }
            }
        }
        return kind ?: invalidHls()
    }
}

private val containerBoxes = setOf("moov", "trak", "mdia", "minf", "stbl", "moof", "traf")
private val protectedBoxes = setOf("pssh", "sinf", "tenc", "encv", "enca", "senc", "schm")

/** Follow declared box lengths, never search arbitrary payload bytes for tags.
 * Decoder and muxer validation of the assembled track still runs downstream.
 */
private fun validateBoxes(file: RandomAccessFile, start: Long, end: Long, init: Boolean) {
    var boxes = 0
    var movie = false
    var fragment = false
    var data = false
    val type = ByteArray(4)
    fun inspect(offset: Long, boundary: Long, depth: Int) {
        if (depth > 10) throw NativeLimit()
        var position = offset
        while (position < boundary) {
            if (++boxes > 4096) throw NativeLimit()
            hlsRequire(boundary - position >= 8)
            file.seek(position)
            val shortSize = file.readInt().toLong() and 0xffffffffL
            file.readFully(type)
            val name = String(type, Charsets.ISO_8859_1)
            val bytes = if (shortSize == 1L) {
                hlsRequire(boundary - position >= 16)
                file.readLong()
            } else shortSize
            val payload = file.filePointer
            hlsRequire(bytes >= payload - position && bytes <= boundary - position)
            val next = position + bytes
            if (name in protectedBoxes) throw ProtectedMedia()
            if (depth == 0) when (name) {
                "moov" -> movie = true
                "moof" -> fragment = true
                "mdat" -> data = data || next > payload
            }
            when {
                name in containerBoxes -> inspect(payload, next, depth + 1)
                name == "stsd" -> {
                    hlsRequire(next - payload >= 8)
                    inspect(payload + 8, next, depth + 1)
                }
            }
            position = next
        }
    }
    inspect(start, end, 0)
    hlsRequire(if (init) movie && !fragment && !data else fragment && data && !movie)
}
