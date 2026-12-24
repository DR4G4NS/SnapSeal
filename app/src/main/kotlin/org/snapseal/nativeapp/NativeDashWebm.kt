package org.snapseal.nativeapp

import java.io.RandomAccessFile
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.ensureActive

internal enum class NativeWebmTrack(val type: Int, val codecs: Set<String>) {
    AUDIO(2, setOf("A_OPUS", "A_VORBIS")),
    VIDEO(1, setOf("V_VP8", "V_VP9", "V_AV1"))
}

/** Read EBML headers on the local file, skipping encoded sample payloads by
 * length. The size of an element never controls a buffer allocation. This is
 * the single-track WebM DASH profile with a separate initialization segment. */
internal class NativeDashWebm(
    private val input: RandomAccessFile, start: Long, private val end: Long,
    private val context: CoroutineContext
) {
    private val buffer = ByteArray(8192)
    private var window = -1L
    private var available = 0
    private var position = start
    private var elements = 0

    private fun byte(bound: Long): Int {
        if (position >= bound) invalidDash()
        if (position >= window + available) {
            window = position
            input.seek(window)
            available = minOf(buffer.size.toLong(), end - window).toInt()
            input.readFully(buffer, 0, available)
        }
        return buffer[(position++ - window).toInt()].toInt() and 255
    }

    /** EBML element identifiers retain the length marker. Only element sizes
     * can use an all-ones payload to declare an unknown length. */
    private fun integer(bound: Long, id: Boolean): Long {
        val first = byte(bound)
        val width = first.countLeadingZeroBits() - 23
        if (width !in 1..(if (id) 4 else 8)) invalidDash()
        var value = if (id) first.toLong() else (first and (255 ushr width)).toLong()
        repeat(width - 1) { value = (value shl 8) or byte(bound).toLong() }
        return if (!id && value == (1L shl (7 * width)) - 1) -1 else value
    }

    private fun children(bound: Long, read: (Int, Long) -> Unit) {
        while (position < bound) {
            if (++elements > 100_000) throw NativeLimit()
            if (elements % 256 == 0) context.ensureActive()
            val id = integer(bound, true).toInt()
            val size = integer(bound, false)
            if (id == 0x6d80 || id == 0x6240 || id == 0x5035) throw ProtectedMedia()
            val limit = when {
                // The Segment header can describe the complete file while
                // only the initialization bytes are present in this record.
                id == SEGMENT && size in (bound - position + 1)..NATIVE_HLS_OUTPUT_LIMIT -> bound
                size < 0 && (id == SEGMENT || id == CLUSTER) -> bound
                size !in 0..(bound - position) -> invalidDash()
                else -> position + size
            }
            read(id, limit)
            position = limit
        }
    }

    private fun text(limit: Long): String {
        if (limit - position !in 1L..32L) invalidDash()
        return buildString { while (position < limit) append(byte(limit).toChar()) }.trimEnd('\u0000')
    }

    fun verify(track: NativeWebmTrack, init: Boolean) {
        if (!init) return media()
        var header = false
        var segment = false
        children(end) { id, limit ->
            when (id) {
                EBML -> {
                    if (header) invalidDash()
                    children(limit) { key, stop ->
                        if (key == 0x4282) {
                            if (header || text(stop) != "webm") invalidDash()
                            header = true
                        }
                    }
                    if (!header) invalidDash()
                }
                SEGMENT -> {
                    if (!header || segment) invalidDash()
                    initialization(track, limit)
                    segment = true
                }
                VOID, CRC -> Unit
                else -> invalidDash()
            }
        }
        if (!segment) invalidDash()
    }

    private fun initialization(track: NativeWebmTrack, bound: Long) {
        var info = false
        var tracks = false
        children(bound) { id, limit ->
            when (id) {
                0x1549a966 -> {
                    if (info || limit <= position) invalidDash()
                    info = true
                }
                0x1654ae6b -> {
                    if (!info || tracks) invalidDash()
                    children(limit) { entry, stop ->
                        if (entry == 0xae) {
                            if (tracks) invalidDash()
                            trackEntry(track, stop)
                            tracks = true
                        }
                    }
                    if (!tracks) invalidDash()
                }
                EBML, SEGMENT, CLUSTER -> invalidDash()
            }
        }
        if (!tracks) invalidDash()
    }

    private fun trackEntry(expected: NativeWebmTrack, limit: Long) {
        var type = false
        var codec = false
        children(limit) { field, stop ->
            when (field) {
                0x83 -> {
                    if (type || stop - position != 1L || byte(stop) != expected.type) invalidDash()
                    type = true
                }
                0x86 -> {
                    if (codec || text(stop) !in expected.codecs) invalidDash()
                    codec = true
                }
            }
        }
        if (!type || !codec) invalidDash()
    }

    private fun media() {
        var clusters = 0
        children(end) { id, limit ->
            when (id) {
                CLUSTER -> {
                    var timestamp = false
                    var samples = 0
                    children(limit) { field, stop ->
                        when (field) {
                            0xe7 -> {
                                if (timestamp || stop - position !in 1L..8L) invalidDash()
                                timestamp = true
                            }
                            0xa3 -> { block(stop); samples++ }
                            0xa0 -> children(stop) { key, boundary ->
                                if (key == 0xa1) { block(boundary); samples++ }
                            }
                            EBML, SEGMENT, CLUSTER, 0x1654ae6b -> invalidDash()
                        }
                    }
                    if (!timestamp || samples == 0) invalidDash()
                    clusters++
                }
                VOID, CRC, 0x1c53bb6b -> Unit // Padding, checksum or trailing Cues.
                else -> invalidDash()
            }
        }
        if (clusters == 0) invalidDash()
    }

    private fun block(bound: Long) {
        // Track number, two timestamp bytes, flags and non-empty media.
        if (integer(bound, false) <= 0 || bound - position < 4L) invalidDash()
    }

    private companion object {
        const val EBML = 0x1a45dfa3
        const val SEGMENT = 0x18538067
        const val CLUSTER = 0x1f43b675
        const val VOID = 0xec
        const val CRC = 0xbf
    }
}
