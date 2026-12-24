package org.snapseal.nativeapp

import java.io.IOException
import java.net.URI

internal const val NATIVE_HLS_MANIFEST_LIMIT = 4 * 1024 * 1024
internal const val NATIVE_HLS_FRAGMENT_LIMIT = 512L * 1024 * 1024
internal const val NATIVE_HLS_OUTPUT_LIMIT = 64L * 1024 * 1024 * 1024

internal fun invalidHls(): Nothing = throw IOException("Formato no disponible.")
internal fun hlsRequire(condition: Boolean) {
    if (!condition) invalidHls()
}

internal fun hlsPublicUrl(value: String): String =
    publicAsset(value)?.substringBefore('#') ?: throw IOException("Enlace no válido.")

internal data class NativeHlsRange(val start: Long, val length: Long) {
    val end get() = start + length - 1
    val header get() = "bytes=$start-$end"
}

internal data class NativeHlsPart(
    val url: String, val range: NativeHlsRange?, val duration: Double, val init: Boolean = false
)

internal data class NativeHlsChoice(val url: String, val attributes: Map<String, String>)

internal class NativeHlsPlan(
    val url: String,
    val variants: List<NativeHlsChoice>,
    val audio: List<NativeHlsChoice>,
    val parts: List<NativeHlsPart>,
    val ended: Boolean,
    val sequence: Long,
    val subtitles: List<NativeHlsChoice> = emptyList(),
    val webm: NativeWebmTrack? = null,
    // An HLS initialization section may carry MPEG-TS tables. External
    // plans (notably DASH) still require their declared container.
    val allowTsMap: Boolean = false,
    val variables: Map<String, String> = emptyMap()
) {
    val master get() = variants.isNotEmpty()
    val hasInitialization get() = parts.firstOrNull()?.init == true
    val knownSize = if (parts.isNotEmpty() && parts.all { it.range != null })
        parts.sumOf { it.range!!.length } else 0L
}

private val rangePattern = Regex("""([0-9]{1,19})(?:@([0-9]{1,19}))?""")
private val validAttribute = Regex("""[A-Za-z0-9-]{1,64}""")
private val clearKey = Regex("""METHOD\s*=\s*NONE""", RegexOption.IGNORE_CASE)

/** Quoted attributes may contain commas, notably CODECS, NAME and URI. */
private fun attributes(line: String, variables: HlsVariables, defining: Boolean = false): Map<String, String> {
    val result = linkedMapOf<String, String>()
    var cursor = 0
    while (cursor < line.length) {
        val equals = line.indexOf('=', cursor)
        hlsRequire(equals > cursor && result.size < 64)
        val name = line.substring(cursor, equals).trim()
        hlsRequire(validAttribute.matches(name))
        cursor = equals + 1
        while (line.getOrNull(cursor) == ' ') cursor++
        val value = if (line.getOrNull(cursor) == '"') {
            val end = line.indexOf('"', ++cursor)
            hlsRequire(end >= cursor)
            variables.substitute(line.substring(cursor, end)).also { cursor = end + 1 }
        } else {
            hlsRequire(!defining)
            val end = line.indexOf(',', cursor).takeIf { it >= 0 } ?: line.length
            line.substring(cursor, end).trim().also { cursor = end }
        }
        hlsRequire(result.put(name.uppercase(), value) == null)
        while (line.getOrNull(cursor) == ' ') cursor++
        if (cursor == line.length) break
        hlsRequire(line[cursor++] == ',' && cursor < line.length)
    }
    hlsRequire(result.isNotEmpty())
    return result
}

private fun byteRange(value: String?, url: String, previous: NativeHlsPart?): NativeHlsRange? {
    if (value == null) return null
    val groups = rangePattern.matchEntire(value)?.groupValues ?: invalidHls()
    val length = groups[1].toLongOrNull() ?: invalidHls()
    hlsRequire(length in 1..NATIVE_HLS_FRAGMENT_LIMIT)
    val offset = if (groups[2].isNotEmpty()) groups[2].toLongOrNull() ?: invalidHls() else {
        val prior = previous?.takeIf { it.url == url && !it.init }?.range ?: invalidHls()
        prior.end + 1
    }
    hlsRequire(offset in 0..Long.MAX_VALUE - length)
    return NativeHlsRange(offset, length)
}

/** Parse an entire document before issuing any media requests. Only a
 * METHOD=NONE marker can occur on a clear playlist. Never fetch keys.
 */
internal fun parseNativeHls(
    input: String, address: String, parent: Map<String, String> = emptyMap(), checkActive: () -> Unit = {}
): NativeHlsPlan {
    if (input.length > NATIVE_HLS_MANIFEST_LIMIT) throw NativeLimit()
    val url = hlsPublicUrl(address)
    val base = URI(url)
    val variables = HlsVariables(base, parent)
    val addresses = MediaAddresses()
    var resolvedLength = 0
    fun resolve(raw: String?): String {
        hlsRequire(!raw.isNullOrBlank() && raw.length <= 8192 && '\\' !in raw && !raw.startsWith('#'))
        val absolute = try {
            val part = raw!!
            // URI.resolve("?query") would otherwise lose the last path component.
            if (part.startsWith('?')) url.substringBefore('?') + part else base.resolve(part).toString()
        } catch (_: IllegalArgumentException) { invalidHls() }
        resolvedLength += absolute.length
        if (resolvedLength > 12 * 1024 * 1024) throw NativeLimit()
        return addresses.asset(absolute)?.substringBefore('#') ?: invalidHls()
    }

    val variants = mutableListOf<NativeHlsChoice>()
    val audio = mutableListOf<NativeHlsChoice>()
    val subtitles = mutableListOf<NativeHlsChoice>()
    val parts = mutableListOf<NativeHlsPart>()
    var variant: Map<String, String>? = null
    var duration: Double? = null
    var totalDuration = 0.0
    var range: String? = null
    var sequence: Long? = null
    var sawMedia = false
    var sawPartial = false
    var ended = false
    var lines = 0
    val rows = input.removePrefix("\uFEFF").lineSequence().iterator()
    hlsRequire(rows.hasNext() && rows.next().trim() == "#EXTM3U")
    while (rows.hasNext()) {
        if (++lines > 100_000) throw NativeLimit()
        if (lines % 128 == 0) checkActive()
        val row = rows.next().trim()
        if (row.length > 16_384) throw NativeLimit()
        hlsRequire(row.none { it < ' ' && it != '\t' })
        if (row.isEmpty()) continue
        if (!row.startsWith('#')) {
            hlsRequire(!ended)
            val path = resolve(variables.substitute(row))
            if (variant != null) {
                hlsRequire(!sawMedia)
                if (variants.size >= 128) throw NativeLimit()
                variants += NativeHlsChoice(path, variant)
                variant = null
            } else {
                hlsRequire(variants.isEmpty())
                if (parts.size >= 20_000) throw NativeLimit()
                val seconds = duration ?: invalidHls()
                totalDuration += seconds
                if (totalDuration > 7 * 24 * 3600) throw NativeLimit()
                parts += NativeHlsPart(path, byteRange(range, path, parts.lastOrNull()), seconds)
                range = null
                duration = null
            }
            continue
        }
        val tag = row.substringBefore(':').trim().uppercase()
        val value = row.substringAfter(':', "").trim()
        when (tag) {
            "#EXTM3U" -> invalidHls()
            "#EXT-X-DEFINE" -> variables.define(attributes(value, variables, defining = true))
            "#EXT-X-KEY" -> if (!clearKey.matches(value)) throw ProtectedMedia()
            "#EXT-X-SESSION-KEY", "#EXT-X-DRM", "#EXT-X-PROTECTION" -> throw ProtectedMedia()
            "#EXT-X-STREAM-INF" -> {
                hlsRequire(variant == null && !sawMedia && !ended)
                variant = attributes(value, variables)
            }
            "#EXT-X-MEDIA" -> {
                val info = attributes(value, variables)
                val tracks = when (info["TYPE"]?.uppercase()) {
                    "AUDIO" -> audio
                    "SUBTITLES" -> subtitles
                    else -> null
                }
                if (tracks != null && info.containsKey("URI")) {
                    hlsRequire(!info["GROUP-ID"].isNullOrBlank())
                    if (tracks.size >= 64) throw NativeLimit()
                    tracks += NativeHlsChoice(resolve(info["URI"]), info)
                }
            }
            "#EXT-X-MEDIA-SEQUENCE" -> {
                hlsRequire(sequence == null && parts.none { !it.init })
                sequence = value.toLongOrNull()?.takeIf { it >= 0 } ?: invalidHls()
                sawMedia = true
            }
            "#EXTINF" -> {
                hlsRequire(duration == null && !ended && variants.isEmpty() && variant == null)
                val seconds = value.substringBefore(',').trim().toDoubleOrNull() ?: invalidHls()
                hlsRequire(seconds.isFinite() && seconds > 0 && seconds <= 86_400)
                duration = seconds
                sawMedia = true
            }
            "#EXT-X-BYTERANGE" -> {
                hlsRequire(range == null && !ended)
                range = value
                sawMedia = true
            }
            "#EXT-X-MAP" -> {
                hlsRequire(!ended)
                val info = attributes(value, variables)
                val path = resolve(info["URI"])
                val map = NativeHlsPart(path, byteRange(info["BYTERANGE"], path, null), 0.0, init = true)
                // Different decoder configurations cannot be byte-concatenated.
                if (parts.isEmpty()) parts.add(map) else hlsRequire(parts.first() == map)
                sawMedia = true
            }
            "#EXT-X-ENDLIST" -> {
                hlsRequire(!ended && duration == null && range == null && value.isEmpty())
                ended = true
                sawMedia = true
            }
            "#EXT-X-PART", "#EXT-X-PRELOAD-HINT" -> sawPartial = true
            "#EXT-X-I-FRAMES-ONLY", "#EXT-X-GAP", "#EXT-X-SKIP" -> invalidHls()
        }
    }
    checkActive()
    hlsRequire(variant == null && range == null && duration == null)
    if (variants.isEmpty()) {
        hlsRequire(audio.isEmpty() && subtitles.isEmpty() && (parts.any { !it.init } || sawPartial && !ended))
    } else hlsRequire(!sawMedia)
    val plan = NativeHlsPlan(url, variants, audio, parts, ended, sequence ?: 0L, subtitles, allowTsMap = true,
        variables = variables.export(variants.isNotEmpty()))
    if (plan.knownSize > NATIVE_HLS_OUTPUT_LIMIT) throw NativeLimit()
    return plan
}
