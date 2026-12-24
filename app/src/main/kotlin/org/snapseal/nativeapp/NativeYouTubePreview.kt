package org.snapseal.nativeapp

import org.json.JSONObject

/** Numerical hints for the pending picker. These values can never select a
 * stream or start a transfer. Unknown sizes are zero or absent. */
internal data class YouTubePreview(val audioBytes: Long, val mp3Bytes: Long, val videoBytes: Map<Int, Long>)

internal const val YT_MAX_MS = 604_800_000L
internal const val YT_MAX_RATE = 2_000_000_000L
internal const val YT_MAX_BYTES = YT_MAX_MS * YT_MAX_RATE / 8_000

internal fun JSONObject.youtubeNumber(key: String, maximum: Long) =
    text(key).toLongOrNull()?.takeIf { it in 1..maximum }

internal fun JSONObject.youtubeRate() =
    youtubeNumber("averageBitrate", YT_MAX_RATE) ?: youtubeNumber("bitrate", YT_MAX_RATE)

internal fun JSONObject.youtubeMillis(seconds: Long): Long = youtubeNumber("approxDurationMs", YT_MAX_MS)
    ?: if (seconds in 1..YT_MAX_MS / 1000) seconds * 1000 else 0L

private data class Estimate(
    val height: Int, val ext: String, val audio: Boolean, val bytes: Long, val rate: Long,
    val durationMs: Long, val stereo: Boolean, val primary: Boolean
)

private fun JSONObject.estimate(progressive: Boolean, seconds: Long): Estimate? {
    val encoding = youtubeEncoding(progressive) ?: return null
    val height = if (encoding.video == "none") 0 else youtubeQuality() ?: return null
    val durationMs = youtubeMillis(seconds)
    val rate = youtubeRate() ?: 0L
    val size = youtubeNumber("contentLength", YT_MAX_BYTES) ?: (durationMs * rate / 8_000)
    return Estimate(height, encoding.ext, encoding.audio != "none", size, rate, durationMs,
        optInt("audioChannels") <= 2, optJSONObject("audioTrack")?.optBoolean("audioIsDefault") == true)
}

/** Only inspect the quality table. No URL, identifier or request parameter
 * is read. The HTML may describe a track without offering its file. */
internal fun youtubePreview(streams: JSONObject, seconds: Long): YouTubePreview? {
    if (streams.ytProtected()) return null
    val duration = if (seconds in 1..YT_MAX_MS / 1000) seconds * 1000 else 0L
    val tracks = mutableListOf<Estimate>()
    for (key in listOf("formats", "adaptiveFormats")) {
        val rows = streams.optJSONArray(key) ?: continue
        if (rows.length() > 320) return null
        for (row in rows.ytRows(320)) {
            if (row.ytProtected()) return null
            row.estimate(key == "formats", seconds)?.let(tracks::add)
        }
    }
    val sound = tracks.filter { it.height == 0 && it.bytes > 0 }
        .sortedWith(compareByDescending<Estimate> { it.ext == "m4a" }
            .thenByDescending { it.stereo }.thenByDescending { it.primary }.thenByDescending { it.rate })
    val preferred = sound.firstOrNull { it.ext == "m4a" && (it.rate + 500) / 1000 == 128L } ?: sound.firstOrNull()
    val regular = sound.firstOrNull()
    val webm = sound.firstOrNull { it.ext == "webm" } ?: regular
    val videos = tracks.filter { it.height > 0 && it.bytes > 0 }
        .sortedWith(compareByDescending<Estimate> { it.ext == "mp4" }
            .thenByDescending { it.audio }.thenByDescending { it.rate })
    val heights = sortedMapOf<Int, Long>()
    for (video in videos) {
        if (video.height in heights) continue
        val other = if (video.ext == "webm") webm else regular
        val combined = if (video.audio) video.bytes else video.bytes + (other?.bytes ?: continue)
        heights[video.height] = combined
    }
    val audioBytes = preferred?.bytes ?: 0L
    val audio = tracks.firstOrNull { it.audio && (duration > 0 || it.durationMs > 0) }
    val mp3 = if (audio == null) 0L else (duration.takeIf { it > 0 } ?: audio.durationMs) * 40L
    if (audioBytes == 0L && mp3 == 0L && heights.isEmpty()) return null
    return YouTubePreview(audioBytes, mp3, heights)
}
