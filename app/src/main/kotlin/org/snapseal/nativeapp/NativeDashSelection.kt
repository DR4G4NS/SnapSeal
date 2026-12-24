package org.snapseal.nativeapp

import java.io.IOException
import java.security.MessageDigest
import org.json.JSONObject

/**
 * A provider's format_id is opaque. A similarly named representation or a
 * matching height alone cannot identify it in a freshly loaded MPD. Retain an
 * in-memory fingerprint of all the ordered URLs, never the adapter JSON.
 */
class NativeDashSelection private constructor(
    private val count: Int,
    private val addresses: ByteArray,
    private val codec: String,
    private val width: Int,
    private val height: Int,
    private val fps: Double,
    private val language: String,
    private val channels: Int,
    private val sampleRate: Int
) {
    internal fun matches(stream: NativeStream, track: NativeDash.Track): Boolean {
        val row = track.format
        val parts = track.segments
        if (parts.size != count || !parts.first().init || row.text("url") != stream.source.url ||
            row.text("protocol") != "dash" || row.text("ext") != stream.ext ||
            (row.text("vcodec") == "none") != stream.audio) return false
        // The displayed quality may use the short edge for portrait video.
        // Match the actual encoded width and height from the provider row.
        if (stream.video && (height != row.optInt("height") || width > 0 && width != row.optInt("width") ||
                fps > 0.0 && kotlin.math.abs(fps - row.optDouble("fps", 0.0)) > 0.1)) return false
        if (stream.audio && (channels > 0 && channels != row.optInt("audio_channels") ||
                sampleRate > 0 && sampleRate != row.optInt("asr"))) return false
        if (language.isNotBlank() && !language.equals(row.text("language"), true)) return false
        if (codec.isNotBlank() && !codec.equals(row.text(if (stream.video) "vcodec" else "acodec"), true))
            return false
        val digest = MessageDigest.getInstance("SHA-256")
        for (part in parts) {
            if (part.range != null) return false
            digest.addAddress(part.url)
        }
        return addresses.contentEquals(digest.digest())
    }

    internal companion object {
        private val unsupported = setOf("cookies", "fragment_headers", "extra_param_to_segment_url",
            "extra_param_to_key_url", "hls_aes", "decrypt_info")
        private val privateHeaders = setOf("cookie", "authorization", "proxy-authorization", "range", "if-range")
        private val fragmentFields = setOf("path", "url", "duration")

        private fun MessageDigest.addAddress(address: String) {
            update(address.toByteArray())
            update(0.toByte())
        }

        private fun isPublic(value: String): Boolean = value.length in 1..8192 && '#' !in value &&
            value.startsWith("https://") && publicAsset(value) == value

        /** Only rows containing a public MPD and an explicit initialization
         * plus whole fragments are eligible. All actual requests will come
         * from NativeDash.parse after its static/clear checks. */
        fun from(stream: NativeStream, row: JSONObject, budget: NativeDashBudget): NativeStream? {
            if (stream.source.protocol != "http_dash_segments" || stream.video == stream.audio ||
                stream.video && (row.optInt("height") <= 0 || stream.ext !in setOf("mp4", "webm")) ||
                stream.audio && stream.ext !in setOf("m4a", "webm")) return null
            if (row.optBoolean("is_live") || row.text("live_status") == "is_live" ||
                unsupported.any { !row.isNull(it) }) return null
            val headers = row.optJSONObject("http_headers")
            if (headers != null && headers.keys().asSequence().any { it.lowercase() in privateHeaders }) return null
            val manifest = row.text("manifest_url")
            val base = row.text("fragment_base_url").ifEmpty { stream.source.url }
            if (!isPublic(manifest) || !isPublic(base)) return null
            val fragments = row.optJSONArray("fragments") ?: return null
            if (fragments.length() !in 2..20_000) return null
            val codec = row.text(if (stream.video) "vcodec" else "acodec")
            val language = row.text("language")
            val fps = row.optDouble("fps", 0.0)
            if (codec.length > 128 || language.length > 64 || fps !in 0.0..1000.0) return null
            val digest = MessageDigest.getInstance("SHA-256")
            try {
                for (index in 0 until fragments.length()) {
                    val item = fragments.optJSONObject(index) ?: return null
                    if (item.keys().asSequence().any { it !in fragmentFields }) return null
                    val path = item.opt("path") as? String
                    val absolute = item.opt("url") as? String
                    if (item.has("path") == item.has("url") || (path == null) == (absolute == null)) return null
                    val url = if (absolute != null) absolute.takeIf(::isPublic) ?: return null
                        else dashAddress(base, path ?: return null)
                    if (url == manifest) return null
                    budget.consume(url)
                    digest.addAddress(url)
                }
            } catch (_: IOException) { return null }
            val descriptor = NativeDashSelection(fragments.length(), digest.digest(), codec,
                row.optInt("width"), row.optInt("height"), fps, language, row.optInt("audio_channels"), row.optInt("asr"))
            return stream.copy(source = Source(manifest, hlsHeaders(manifest, stream.source.headers), "dash"),
                adapterDash = descriptor)
        }
    }
}

internal fun NativeStream.sameDashOffer(other: NativeStream): Boolean =
    if (adapterDash == null) other.adapterDash == null
    else other.adapterDash != null && source == other.source

internal fun NativeStream.bindDashOffer(tracks: List<NativeDash.Track>?): NativeStream {
    val choice = adapterDash ?: return this
    val row = tracks?.singleOrNull { choice.matches(this, it) } ?: invalidDash()
    return copy(id = row.format.text("format_id"), adapterDash = null)
}
