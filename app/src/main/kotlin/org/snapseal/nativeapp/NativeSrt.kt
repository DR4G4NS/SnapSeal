package org.snapseal.nativeapp

import java.io.IOException

/** Only used for an explicitly supplied public fmt=srt track. */
internal object NativeSrt {
    private const val TIME = """([0-9]{1,3}):([0-5][0-9]):([0-5][0-9])[,.]([0-9]{3})"""
    private val timing = Regex("""$TIME[ \t]+-->[ \t]+$TIME""")
    private val index = Regex("[0-9]{1,9}")

    private fun stamp(parts: List<String>, i: Int) = parts[i].toLong() * 3_600_000 +
        parts[i + 1].toLong() * 60_000 + parts[i + 2].toLong() * 1000 + parts[i + 3].toLong()

    fun read(input: String, emit: (Long, Long, String) -> Unit) {
        val lines = input.lineSequence().iterator()
        while (lines.hasNext()) {
            var line = lines.next().trim()
            if (line.isEmpty()) continue
            if (index.matches(line) && lines.hasNext()) line = lines.next().trim()
            val parts = timing.matchEntire(line)?.groupValues ?: throw IOException("Invalid SubRip timestamp")
            val start = stamp(parts, 1)
            val end = stamp(parts, 5)
            val text = StringBuilder()
            while (lines.hasNext()) {
                val row = lines.next()
                if (row.isBlank()) break
                if (text.isNotEmpty()) text.append('\n')
                if (text.length + row.length > NativeTimedText.MAX_TEXT || timing.matches(row.trim()))
                    throw IOException("Invalid SubRip cue")
                text.append(row)
            }
            if (text.isEmpty()) throw IOException("Missing SubRip text")
            emit(start, end, text.toString())
        }
    }
}
