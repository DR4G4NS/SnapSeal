package org.snapseal.nativeapp

import java.io.RandomAccessFile

internal const val TS_MAP_MAX_PACKETS = 3

/**
 * RFC 8216 §3.2. A transport stream can put its PAT and PMT in EXT-X-MAP
 * instead of repeating them in each media segment. Support a single program,
 * one whole section per packet, optionally preceded by a service table.
 * NativeHlsProbe has already checked the transport headers as bytes arrived.
 */
internal fun validateTsMap(file: RandomAccessFile, start: Long, end: Long) {
    val packet = ByteArray(188)
    val size = end - start
    hlsRequire(size % 188 == 0L && size / 188 in 2L..TS_MAP_MAX_PACKETS.toLong())
    file.seek(start)

    fun byte(i: Int) = packet[i].toInt() and 255
    fun word(i: Int) = (byte(i) shl 8) or byte(i + 1)

    // Return the complete section excluding its four-byte MPEG-2 CRC.
    fun section(pid: Int, table: Int): IntRange {
        file.readFully(packet)
        hlsRequire(byte(0) == 0x47 && word(1) and 0x1fff == pid && byte(1) and 0x40 != 0)
        hlsRequire(byte(3) and 0x10 != 0)
        val pointer = if (byte(3) and 0x20 != 0) 5 + byte(4) else 4
        hlsRequire(pointer < packet.size)
        val pos = pointer + 1 + byte(pointer)
        hlsRequire(pos + 8 <= packet.size && byte(pos) == table && byte(pos + 1) and 0x80 != 0)
        val next = pos + 3 + (word(pos + 1) and 0xfff)
        hlsRequire(next in (pos + 12)..packet.size)
        hlsRequire(byte(pos + 5) and 1 == 1 && word(pos + 6) == 0)
        // Neither a preceding section tail nor a second table can be
        // carried in the stuffing of our single-section initialization.
        for (i in pointer + 1 until pos) hlsRequire(byte(i) == 0xff)
        for (i in next until packet.size) hlsRequire(byte(i) == 0xff)
        var crc = -1
        for (i in pos until next) {
            crc = crc xor (byte(i) shl 24)
            repeat(8) { crc = (crc shl 1) xor (if (crc < 0) 0x04c11db7 else 0) }
        }
        hlsRequire(crc == 0)
        return pos until next - 4
    }

    if (size == 3 * 188L) section(0x11, 0x42) // Optional SDT for the current transport
    val pat = section(0, 0)
    var program = 0
    var tablePid = 0
    var offset = pat.first + 8
    while (offset <= pat.last) {
        hlsRequire(offset + 3 <= pat.last)
        val number = word(offset)
        if (number != 0) { // A zero entry announces the network information table.
            hlsRequire(program == 0)
            program = number
            tablePid = word(offset + 2) and 0x1fff
        }
        offset += 4
    }
    hlsRequire(program != 0 && tablePid in 0x10..0x1ffe)
    val pmt = section(tablePid, 2)
    hlsRequire(pmt.first + 11 <= pmt.last && word(pmt.first + 3) == program)
    offset = pmt.first + 12 + (word(pmt.first + 10) and 0xfff)
    hlsRequire(offset <= pmt.last)
    while (offset <= pmt.last) {
        hlsRequire(offset + 4 <= pmt.last)
        val streamPid = word(offset + 1) and 0x1fff
        hlsRequire(streamPid in 0x10..0x1ffe && streamPid != tablePid)
        offset += 5 + (word(offset + 3) and 0xfff)
    }
    hlsRequire(offset == pmt.last + 1)
}
