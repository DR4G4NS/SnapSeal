package org.snapseal.nativeapp

import org.json.JSONObject
import java.util.Locale
import kotlin.math.roundToInt

/** Display-only metadata. Never store the provider response or stream URLs with a job. */
data class FormatDetails(val badge: String = "", val info: String = "", val estimated: Boolean = false)

internal fun FormatDetails.sizeText(bytes: Long): String =
    (if (bytes > 0 && estimated) "≈ " else "") + bytesText(bytes)

private fun codec(value: String): String? = when (value.lowercase(Locale.ROOT).substringBefore('.')) {
    "avc", "avc1", "avc3", "h264" -> "H.264"
    "hvc1", "hev1", "hevc", "h265" -> "H.265"
    "vp09", "vp9" -> "VP9"
    "vp08", "vp8" -> "VP8"
    "av01", "av1" -> "AV1"
    "mp4a", "aac" -> "AAC"
    "ac-3", "ac3" -> "AC-3"
    "ec-3", "eac3" -> "E-AC-3"
    "opus" -> "Opus"
    "vorbis" -> "Vorbis"
    "mp3" -> "MP3"
    "flac" -> "FLAC"
    "alac" -> "ALAC"
    else -> null
}

private val videoRanges = setOf("HDR", "HDR10", "HDR10+", "HLG", "DV")

internal fun formatDetails(format: Format, sources: Map<String, JSONObject>): FormatDetails {
    val converted = format.mp3 || format.conversion.isNotEmpty()
    if (converted) return FormatDetails(estimated = true)
    val input = sources[format.selector.substringBefore('+')] ?: return FormatDetails()
    val companion = if ('+' in format.selector) sources[format.selector.substringAfter('+')] else null
    val sound = companion ?: input
    val width = input.optInt("width").takeIf { it in 1..32768 }
    val height = input.optInt("height").takeIf { it in 1..32768 }
    val shortEdge = if (width != null && height != null) minOf(width, height) else height ?: 0
    val badge = when {
        format.audio -> ""
        shortEdge >= 4320 -> "8K"
        shortEdge >= 2160 -> "4K"
        shortEdge >= 1440 -> "QHD"
        shortEdge >= 1080 -> "FHD"
        shortEdge >= 720 -> "HD"
        else -> ""
    }
    val info = buildList {
        if (!format.audio) {
            if (width != null && height != null) add("$width×$height")
            input.optDouble("fps", 0.0).takeIf { it in 1.0..480.0 }?.let { add("${it.roundToInt()} fps") }
            val range = input.text("dynamic_range").uppercase(Locale.ROOT)
            if (range in videoRanges) add(range)
            codec(input.text("vcodec"))?.let { add(it) }
        }
        codec(sound.text("acodec"))?.let { add(it) }
        if (format.audio) {
            sound.optInt("asr").takeIf { it in 8000..768000 }?.let { add("$it Hz") }
            sound.optInt("audio_channels").takeIf { it in 1..32 }?.let { add("$it ch") }
        }
    }
    val estimate = input.optLong("filesize") <= 0 ||
        (companion != null && companion.optLong("filesize") <= 0)
    return FormatDetails(badge, info.joinToString(" · "), estimate)
}
