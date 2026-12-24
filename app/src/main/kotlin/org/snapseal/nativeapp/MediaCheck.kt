package org.snapseal.nativeapp

import java.io.File
import java.io.RandomAccessFile

internal enum class MediaDefect(val message: String) {
    INVALID("La descarga está incompleta o dañada. Vuelve a intentarlo."),
    PAGE("El sitio devolvió una página en lugar de un archivo multimedia."),
    TRACK("Falta una pista de audio o vídeo. Elige otro formato.")
}

private class BrokenBox : Exception()

/**
 * Inspect ISO BMFF headers without decoding media or allocating based on a remote size.
 * Only known container levels are visited. An unfamiliar format is left to the player.
 */
private class MovieBoxes(private val data: RandomAccessFile) {
    var fragmented = false
        private set
    private var remaining = 100_000
    private var movie = false
    private var payload = false
    private var sound = false
    private var video = false
    private var unknownHandler = false

    fun check(format: Format): MediaDefect? {
        try {
            scan(0L, data.length(), 0)
        } catch (_: BrokenBox) {
            return MediaDefect.INVALID
        }
        // A very long fragmented movie may exceed the work budget. Do not treat that as corruption.
        if (remaining <= 0) return null
        if (!movie || !payload) return MediaDefect.INVALID
        if (!sound && !video && unknownHandler) return null
        val separate = !format.audio && '+' in format.selector && '/' !in format.selector
        return when {
            !sound && !video -> MediaDefect.TRACK
            format.audio && !sound -> MediaDefect.TRACK
            separate && !(sound && video) -> MediaDefect.TRACK
            else -> null // Allow intentional silent clips.
        }
    }

    private fun scan(start: Long, end: Long, level: Int) {
        var pos = start
        while (pos < end && remaining-- > 0) {
            val left = end - pos
            // Some QuickTime encoders terminate the movie box with four zero bytes.
            if (left == 4L && level == 1) {
                data.seek(pos)
                if (data.readInt() == 0) return
            }
            if (left < 8) throw BrokenBox()
            data.seek(pos)
            val size32 = data.readInt().toLong() and 0xffffffffL
            val name = data.readInt()
            val size = when (size32) {
                0L -> left
                1L -> if (left >= 16) data.readLong() else throw BrokenBox()
                else -> size32
            }
            val header = if (size32 == 1L) 16L else 8L
            if (size < header || size > left) throw BrokenBox()
            val body = pos + header
            val next = pos + size
            when {
                level == 0 && name == MOOV -> { movie = true; scan(body, next, 1) }
                level == 0 && name == MOOF -> fragmented = true
                level == 0 && name == MDAT && body < next -> payload = true
                level == 1 && name == TRAK -> scan(body, next, 2)
                level == 2 && name == MDIA -> scan(body, next, 3)
                level == 3 && name == HDLR -> {
                    if (next - body < 12L) throw BrokenBox()
                    data.seek(body + 8)
                    when (data.readInt()) {
                        SOUN -> sound = true
                        VIDE -> video = true
                        else -> unknownHandler = true
                    }
                }
            }
            pos = next
        }
    }

    private companion object {
        const val MOOF = 0x6d6f6f66
        const val MOOV = 0x6d6f6f76
        const val MDAT = 0x6d646174
        const val TRAK = 0x7472616b
        const val MDIA = 0x6d646961
        const val HDLR = 0x68646c72
        const val SOUN = 0x736f756e
        const val VIDE = 0x76696465
    }
}

private val moviePrefixes = setOf("ftyp", "moov", "mdat", "wide", "free", "skip", "moof", "styp", "sidx")

internal fun inspectDownload(file: File, format: Format, onFragmented: (() -> Unit)? = null): MediaDefect? =
    RandomAccessFile(file, "r").use { data ->
        if (data.length() < 12L) return MediaDefect.INVALID
        val head = ByteArray(minOf(data.length(), 512L).toInt())
        data.readFully(head)
        val text = head.toString(Charsets.ISO_8859_1)
        val first = text.removePrefix("\u00ef\u00bb\u00bf").trimStart().lowercase()
        when {
            first.startsWith("<!doctype html") || first.startsWith("<html") ||
                first.startsWith("<head") || first.startsWith("<body") ||
                first.startsWith("#extm3u") || first.startsWith("<error>") -> MediaDefect.PAGE
            text.substring(4, 8) in moviePrefixes -> {
                val boxes = MovieBoxes(data)
                val defect = boxes.check(format)
                if (defect == null && boxes.fragmented) onFragmented?.invoke()
                defect
            }
            else -> null
        }
    }

/** An invalid finished file would make --continue report success again on every retry. */
internal fun validateDownload(file: File, format: Format, onFragmented: (() -> Unit)? = null): File {
    val failure = inspectDownload(file, format, onFragmented) ?: return file
    file.delete()
    error(failure.message)
}
