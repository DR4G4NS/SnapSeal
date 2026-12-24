package org.snapseal.nativeapp

import java.net.URI
import java.security.MessageDigest
import kotlin.math.roundToInt
import org.json.JSONArray
import org.json.JSONObject

private val publicNames = listOf("Accept", "Accept-Language", "User-Agent", "Referer", "Origin", "YouTube-Restrict")
private val audioCodecs = setOf("mp4a", "aac", "mp3", "ac-3", "ec-3", "ac-4", "opus", "vorbis", "flac", "alac")
private val videoCodecs = setOf("avc1", "avc3", "av01", "hev1", "hvc1", "dvhe", "dvh1", "vp09", "vp9", "vp8", "mp4v")
private val dimensions = Regex("""([0-9]{1,5})[xX]([0-9]{1,5})""")
private val safeLanguage = Regex("""[a-zA-Z0-9_-]{1,32}""")

internal fun hlsHeaders(url: String, input: Map<String, String>): Map<String, String> {
    val clean = NativeWeb.headersFor(url, input)
    return buildMap {
        for (key in publicNames) clean.entries.firstOrNull { it.key.equals(key, true) }?.let { put(key, it.value) }
    }
}

private fun NativeHlsChoice.codec(allowed: Set<String>) =
    attributes["CODECS"].orEmpty().split(',').map { it.trim() }
        .firstOrNull { it.length in 1..80 && it.substringBefore('.').lowercase() in allowed }

/** A master with explicit video and in-band audio can be the complete
 * table. Missing CODECS, audio groups and leaf-only guesses are excluded. */
internal fun List<JSONObject>.declaresMuxedHls(): Boolean =
    size in 1..16 && all { row ->
        row.text("protocol") == "m3u8_native" && row.text("format_id").startsWith("hls-v-") &&
            row.optInt("height") > 0 && row.text("hls_audio_group").isEmpty() &&
            row.text("vcodec").substringBefore('.').lowercase() in videoCodecs &&
            row.text("acodec").substringBefore('.').lowercase() in audioCodecs
    }

private fun NativeHlsChoice.group() = attributes["GROUP-ID"].orEmpty().take(256)

private fun NativeHlsChoice.defaultAudio() = attributes["DEFAULT"].equals("YES", true)

/** Some masters repeat the complete, identical video ladder for each
 * language. The media can share an audio selector only when every URL
 * (including its query) and every other variant attribute agrees. */
private fun NativeHlsPlan.commonAudioGroups(groups: Set<String>): Map<String, String> {
    if (groups.size < 2) return emptyMap()
    val owners = mutableMapOf<Set<NativeHlsChoice>, String>()
    return buildMap {
        for ((group, choices) in variants.groupBy { it.attributes["AUDIO"] }) {
            if (group == null || group !in groups || choices.any {
                    it.attributes["RESOLUTION"] == null && it.codec(videoCodecs) == null
                }) continue
            val ladder = choices.mapTo(mutableSetOf()) { it.copy(attributes = it.attributes - "AUDIO") }
            put(group, owners.getOrPut(ladder) { group })
        }
    }
}

/** IDs are refreshed from public attributes and paths, never from an expiring
 * query string or its signature. A collision is disambiguated in playlist order.
 */
internal fun manifestId(vararg fields: String): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(fields.joinToString("\u0000").toByteArray())
    val digits = "0123456789abcdef"
    return buildString {
        for (i in 0 until 8) {
            val byte = digest[i].toInt() and 255
            append(digits[byte ushr 4])
            append(digits[byte and 15])
        }
    }
}

internal fun NativeHlsPlan.formats(headers: Map<String, String>): List<JSONObject> {
    val identifiers = mutableSetOf<String>()
    val groups = audio.groupBy { it.group() }
    val aliases = commonAudioGroups(groups.keys)
    fun row(path: String, sound: Boolean, group: String, detail: String): JSONObject {
        val id = manifestId(url.substringBefore('?'), path.substringBefore('?'), group, detail)
        val root = if (sound) "hls-a-$id" else "hls-v-$id"
        var unique = root
        var index = 1
        while (!identifiers.add(unique)) unique = "$root-${++index}"
        val filtered = JSONObject()
        hlsHeaders(path, headers).forEach { (name, value) -> filtered.put(name, value) }
        return JSONObject().apply {
            put("format_id", unique)
            put("protocol", "m3u8_native")
            put("url", path)
            put("manifest_url", url)
            withHlsVariables(variables)
            put("http_headers", filtered)
            put("ext", if (sound) "m4a" else "mp4")
            if (sound) put("vcodec", "none")
            if (group.isNotEmpty()) put("hls_audio_group", aliases[group] ?: group)
        }
    }

    if (!master) {
        val extension = parts.firstOrNull()?.url?.let { URI(it).path.substringAfterLast('.', "").lowercase() }
        val sound = extension in setOf("m4a", "cmfa", "aac", "ac3", "ec3", "eac3", "mp3")
        return listOf(row(url, sound, "", "leaf").apply {
            when (extension) {
                "mp3" -> put("ext", "mp3").put("acodec", "mp3")
                "ac3" -> put("acodec", "ac-3")
                "eac3", "ec3" -> put("acodec", "ec-3")
            }
            put("is_live", !ended)
            if (ended) put("duration", parts.sumOf { it.duration })
            if (knownSize > 0) put("filesize", knownSize)
        })
    }

    val textGroups = subtitles.groupBy { it.group() }.mapValues { (_, tracks) ->
        val definitions = tracks.sortedByDescending { it.defaultAudio() }.mapNotNull { track ->
            val language = track.attributes["LANGUAGE"] ?: return@mapNotNull null
            manifestText(track.url, language, track.attributes["NAME"].orEmpty(), headers, true)
                ?.withHlsVariables(variables)
        }
        JSONArray(definitions)
    }
    // An unreferenced set of renditions can be used across the whole
    // program only if no variant names a group and each language is unique.
    val sharedText = if (subtitles.isNotEmpty() && variants.none { "SUBTITLES" in it.attributes } &&
        subtitles.distinctBy { it.attributes["LANGUAGE"]?.lowercase() }.size == subtitles.size)
        JSONArray(textGroups.values.flatMap { it.items() }) else null
    val codecsByGroup = mutableMapOf<String, String?>()
    return buildList {
        for (choice in variants) {
            val info = choice.attributes
            val resolution = dimensions.matchEntire(info["RESOLUTION"].orEmpty())
            val bandwidth = (info["AVERAGE-BANDWIDTH"] ?: info["BANDWIDTH"])?.toLongOrNull()
                ?.takeIf { it in 1..1_000_000_000 }
            val soundCodec = choice.codec(audioCodecs)
            val videoCodec = choice.codec(videoCodecs)
            val sound = resolution == null && videoCodec == null && soundCodec != null
            val group = info["AUDIO"].orEmpty().take(256)
            if (group.isNotBlank() && group !in codecsByGroup) codecsByGroup[group] = soundCodec
            val external = !sound && groups[group]?.any { it.url != choice.url } == true
            val detail = listOf(resolution?.value.orEmpty(), bandwidth, videoCodec, soundCodec).joinToString("-")
            add(row(choice.url, sound, group, detail).apply {
                if (sound && soundCodec.equals("mp3", true)) put("ext", "mp3")
                if (resolution != null) {
                    put("width", resolution.groupValues[1].toInt())
                    put("height", resolution.groupValues[2].toInt())
                }
                val texts = info["SUBTITLES"]?.let { textGroups[it] } ?: sharedText
                if (!sound && texts != null && texts.length() > 0) put(MANIFEST_TEXT, texts)
                if (bandwidth != null) put(if (sound) "abr" else "tbr", (bandwidth / 1000.0).roundToInt())
                info["FRAME-RATE"]?.toDoubleOrNull()?.takeIf { it > 0 && it <= 1000 }?.let { put("fps", it) }
                videoCodec?.let { put("vcodec", it) }
                when {
                    external -> put("acodec", "none")
                    soundCodec != null -> put("acodec", soundCodec)
                    videoCodec != null && group.isEmpty() -> put("acodec", "none")
                }
            })
        }
        for (track in audio.sortedByDescending { it.defaultAudio() }) {
            val info = track.attributes
            val group = track.group()
            val language = info["LANGUAGE"].orEmpty().takeIf { safeLanguage.matches(it) }
            val name = info["NAME"].orEmpty().take(128)
            val codec = codecsByGroup[group]
            add(row(track.url, true, group, "$language-$name").apply {
                if (codec.equals("mp3", true)) put("ext", "mp3")
                put("hls_audio_default", track.defaultAudio())
                if (name.isNotEmpty()) put("format_note", name)
                language?.let { put("language", it) }
                codec?.let { put("acodec", it) }
                info["CHANNELS"]?.substringBefore('/')?.toIntOrNull()?.takeIf { it in 1..64 }?.let {
                    put("audio_channels", it)
                }
            })
        }
    }
}
