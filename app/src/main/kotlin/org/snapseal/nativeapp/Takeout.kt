package org.snapseal.nativeapp

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.URI
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal const val CSV_WRONG = "Elige el CSV de suscripciones o de los vídeos de una lista de YouTube."
internal const val CSV_OVERSIZE = "El archivo CSV supera los 4 MB."

internal data class Takeout(val subscriptions: Boolean, val entries: List<Clip>, val discarded: Int)

private val videoCode = Regex("[A-Za-z0-9_-]{11}")
private val channelCode = Regex("UC[A-Za-z0-9_-]{22}")
private val titleNoise = Regex("""[\p{Cc}\p{Cf}\s]+""")

/** A single UTF-8 YouTube CSV, never a whole account archive. */
internal suspend fun InputStream.readTakeout(): Takeout {
    val bytes = ByteArrayOutputStream()
    val buffer = ByteArray(16384)
    while (true) {
        currentCoroutineContext().ensureActive()
        val count = read(buffer)
        if (count < 0) break
        check(count > 0 && count + bytes.size() <= 4 * 1024 * 1024) { CSV_OVERSIZE }
        bytes.write(buffer, 0, count)
    }
    val text = bytes.toByteArray().decodeToString(throwOnInvalidSequence = true)
    return parseTakeout(text)
}

private fun csvLines(text: String): Sequence<List<String>> = sequence {
    val delimiter = if (text.substringBefore('\n').count { it == ';' } >
        text.substringBefore('\n').count { it == ',' }) ';' else ','
    val row = ArrayList<String>(3)
    val field = StringBuilder()
    var quoted = false
    var closed = false
    var i = 0
    while (i < text.length) {
        val c = text[i++]
        when {
            quoted && c == '"' && text.getOrNull(i) == '"' -> { field.append('"'); i++ }
            quoted && c == '"' -> { quoted = false; closed = true }
            quoted -> field.append(c)
            c == delimiter || c == '\n' || c == '\r' -> {
                row += field.toString().trim()
                field.clear()
                closed = false
                if (c != delimiter) {
                    if (c == '\r' && text.getOrNull(i) == '\n') i++
                    if (row.any { it.isNotEmpty() }) yield(row.toList())
                    row.clear()
                }
            }
            closed && c.isWhitespace() -> Unit
            closed || c == '"' && field.isNotEmpty() -> error(CSV_WRONG)
            c == '"' -> quoted = true
            else -> field.append(c)
        }
        check(field.length <= 16384 && row.size <= 12) { CSV_WRONG }
    }
    check(!quoted) { CSV_WRONG }
    row += field.toString().trim()
    if (row.any { it.isNotEmpty() }) yield(row)
}

private fun takeoutChannel(row: List<String>): Clip? {
    if (row.size != 3 || !channelCode.matches(row[0])) return null
    val id = row[0]
    val address = runCatching { URI(row[1]) }.getOrNull() ?: return null
    if (address.scheme !in setOf("http", "https") || address.host !in setOf("www.youtube.com", "youtube.com") ||
        address.userInfo != null || address.port != -1 || address.rawPath?.trimEnd('/') != "/channel/$id" ||
        address.query != null || address.fragment != null) return null
    val title = row[2].replace(titleNoise, " ").trim().take(180).trimEnd { it.isHighSurrogate() }
    return Clip("https://www.youtube.com/channel/$id", title.ifBlank { id }, playlist = true)
}

private fun takeoutVideo(row: List<String>): Clip? {
    if (row.size != 2 || !videoCode.matches(row[0])) return null
    val id = row[0]
    // YouTube playlist exports contain an ID and a timestamp, without the video's title.
    return Clip("https://www.youtube.com/watch?v=$id", "YouTube · $id", automaticName = true)
}

internal fun parseTakeout(csv: String): Takeout {
    check('\u0000' !in csv) { CSV_WRONG }
    val iterator = csvLines(csv.removePrefix("\uFEFF")).iterator()
    check(iterator.hasNext()) { CSV_WRONG }
    val header = iterator.next().map(::siteSearchKey)
    val subscriptions = when {
        header.size == 3 && header[1].contains("url") &&
            header[0] in setOf("channelid", "iddelcanal", "idcanal", "iddocanal", "identificadordelcanal") -> true
        header.size == 2 && header[0] in setOf("videoid", "iddelvideo", "iddovideo", "idvideo",
            "identificadordelvideo") &&
            listOf("time", "fecha", "hora", "data", "momento").any { it in header[1] } -> false
        else -> error(CSV_WRONG)
    }
    val entries = linkedMapOf<String, Clip>()
    var skipped = 0
    for (row in iterator) {
        val item = if (subscriptions) takeoutChannel(row) else takeoutVideo(row)
        if (item == null || entries.putIfAbsent(item.url, item) != null) skipped++
    }
    check(entries.isNotEmpty()) { CSV_WRONG }
    return Takeout(subscriptions, entries.values.toList(), skipped)
}

internal fun takeoutAdditions(existing: List<Clip>, requested: List<Clip>): List<Clip> {
    val found = existing.mapTo(hashSetOf()) { it.url }
    return requested.filter { found.add(it.url) }.take((LIST_CAPACITY - existing.size).coerceAtLeast(0))
}
