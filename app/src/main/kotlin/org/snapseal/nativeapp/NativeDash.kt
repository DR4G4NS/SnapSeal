package org.snapseal.nativeapp

import java.io.File
import java.io.IOException
import java.net.URI
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser

/** Clear static MPEG-DASH. A saved selection uses the same group and representation
 * identifier when reloading a manifest. Ambiguous selectors never reach the writer. */
internal object NativeDash {
    internal data class Track(val format: JSONObject, val segments: List<NativeHlsPart>)
    private const val MAX_TRACKS = 80
    private val safeName = Regex("[a-zA-Z0-9_.-]{1,96}")
    private val declarations = Regex("""(?i)<!\s*(?:DOCTYPE|ENTITY)\b""")
    private val protectionElements = setOf("contentprotection", "segmentencryption", "pssh", "laurl", "licenseurl",
        "sinf", "tenc", "senc", "encryption", "drminfo", "encrypteddata", "encryptedkey")
    private val encryptedCodecs = setOf("encv", "enca", "encs", "enct")

    internal fun checkElement(name: String) {
        if (name.substringAfter(':').lowercase(Locale.ROOT) in protectionElements) throw ProtectedMedia()
    }

    internal fun checkAttribute(name: String, value: String) {
        val key = name.lowercase(Locale.ROOT)
        when (key.substringAfter(':')) {
            "default_kid", "pssh", "keyuri", "licenseurl" -> throw ProtectedMedia()
            "encrypted", "encryption", "drm" ->
                if (value.lowercase(Locale.ROOT) !in setOf("", "0", "false", "none")) throw ProtectedMedia()
            "codecs" -> if (value.split(',').any {
                    it.trim().substringBefore('.').lowercase(Locale.ROOT) in encryptedCodecs
                }) throw ProtectedMedia()
        }
        if (key == "xml:base" || key.endsWith(":href")) invalidDash()
    }

    private fun manifest(source: String, xml: String): Element {
        if (xml.length !in 10..2_000_000 || declarations.containsMatchIn(xml) ||
            xml.count { it == '<' } > 150_000 || '#' in source || publicAsset(source) == null) invalidDash()
        val parser = Parser.xmlParser().setTrackErrors(1)
        val doc = Jsoup.parse(xml, source, parser)
        val mpd = doc.children().singleOrNull()?.takeIf { it.tagName().substringAfter(':') == "MPD" }
            ?: invalidDash()
        for (element in mpd.getAllElements()) {
            checkElement(element.tagName())
            for (attribute in element.attributes()) checkAttribute(attribute.key, attribute.value)
        }
        if (parser.errors.isNotEmpty() || mpd.attr("type") !in setOf("", "static")) invalidDash()
        return mpd
    }

    internal fun parse(source: Source, xml: String, embedded: Boolean = false): List<Track> {
        val mpd = manifest(source.url, xml)
        val period = mpd.dashChild("Period") ?: invalidDash()
        val length = dashPeriodNanos(mpd, period)
        val root = period.dashBase(mpd.dashBase(source.url))
        val tracks = mutableListOf<Track>()
        val ids = mutableSetOf<String>()
        val text = JSONArray()
        val budget = NativeDashBudget()
        var audioDeclared = false
        for ((group, adaptation) in period.dashChildren("AdaptationSet").withIndex()) {
            val current = adaptation.dashBase(root)
            val declaredIds = mutableSetOf<String>()
            for ((n, rep) in adaptation.dashChildren("Representation").withIndex()) {
                fun field(key: String) = rep.attr(key).ifBlank { adaptation.attr(key) }
                val mime = field("mimeType").substringBefore(';').trim().lowercase(Locale.ROOT)
                val type = field("contentType").ifBlank { mime.substringBefore('/') }
                if (type == "audio") audioDeclared = true
                val levels = listOf(rep, adaptation, period)
                val caption = dashCaptionType(mime, field("codecs"))
                if (caption != null) {
                    if (embedded && caption != DASH_TEXT) continue
                    val resource = try {
                        NativeDashSegments(source.url, rep.dashBase(current), levels, length, budget)
                            .caption(rep.attr("id"), field("bandwidth"), caption, embedded) ?: continue
                    } catch (limit: NativeLimit) { throw limit }
                    catch (_: IOException) { continue }
                    if (text.length() >= 64) throw NativeLimit()
                    val label = (rep.dashChildren("Label").firstOrNull()
                        ?: adaptation.dashChildren("Label").firstOrNull())?.text().orEmpty()
                    val item = manifestText(resource.url, field("lang"), label, source.headers, false) ?: continue
                    item.put("ext", caption)
                    if (resource.parts.isNotEmpty()) {
                        item.put("parts", JSONArray(resource.parts.map { part -> JSONObject().put("url", part.url)
                            .put("startMs", part.startMs).put("endMs", part.endMs) }))
                    }
                    text.put(item)
                    continue
                }
                val webm = !embedded && mime == "$type/webm"
                if (type != "audio" && type != "video" ||
                    !webm && mime.isNotEmpty() && mime != "$type/mp4" && mime != "application/mp4") continue
                if (tracks.size >= MAX_TRACKS) invalidDash()
                val base = rep.dashBase(current)
                val declared = rep.attr("id")
                if (declared.isNotBlank() && !declaredIds.add(declared)) invalidDash()
                val bitrate = field("bandwidth")
                val rate = if (bitrate.isEmpty()) 0L else dashNumber(bitrate)
                val parts = NativeDashSegments(source.url, base, levels, length, budget, webm).build(declared, bitrate)
                if (embedded && parts.isNotEmpty()) invalidDash()
                if (parts.isEmpty()) {
                    val resource = URI(base)
                    val path = resource.path.orEmpty()
                    if (resource == URI(source.url) || !resource.dashResource(webm)) continue
                    if (mime.isEmpty() && path.substringAfterLast('.').lowercase(Locale.ROOT)
                        !in setOf("mp4", "m4a", "m4v", "m4s")) continue
                }
                val id = declared.takeIf(safeName::matches) ?: n.toString()
                val selector = "dash-$group-$id"
                if (!ids.add(selector)) invalidDash()
                val address = if (parts.isEmpty()) base else source.url
                val audio = type == "audio"
                val row = JSONObject().put("format_id", selector).put("url", address)
                    .put("protocol", if (parts.isEmpty()) "https" else "dash")
                    .put("http_headers", JSONObject(hlsHeaders(address, source.headers)))
                    .put("ext", if (webm) "webm" else if (audio) "m4a" else "mp4")
                    .put("width", field("width").toIntOrNull()?.coerceAtLeast(0) ?: 0)
                    .put("height", field("height").toIntOrNull()?.coerceAtLeast(0) ?: 0)
                    .put(if (audio) "vcodec" else "acodec", "none")
                    .put(if (audio) "acodec" else "vcodec", field("codecs"))
                    .put(if (audio) "abr" else "tbr", rate / 1000L)
                    .put("language", field("lang"))
                if (audio) {
                    val channels = rep.dashChildren("AudioChannelConfiguration")
                        .ifEmpty { adaptation.dashChildren("AudioChannelConfiguration") }
                    val channel = channels.firstOrNull {
                        it.attr("schemeIdUri") == "urn:mpeg:dash:23003:3:audio_channel_configuration:2011"
                    }?.attr("value")?.toIntOrNull()
                    // Channel configurations 1-6 have matching channel counts.
                    // For higher layout indices do not infer count from the ID.
                    if (channel != null && channel in 1..6) row.put("audio_channels", channel)
                    field("audioSamplingRate").toIntOrNull()?.takeIf { it in 1..768_000 }?.let { row.put("asr", it) }
                } else {
                    val rateText = field("frameRate")
                    val n = rateText.substringBefore('/').toLongOrNull()
                    val d = rateText.substringAfter('/', "1").toLongOrNull()
                    if (n != null && d != null && n > 0 && d > 0 && n.toDouble() / d <= 1000.0)
                        row.put("fps", n.toDouble() / d)
                }
                if (parts.isNotEmpty() && parts.all { it.range != null }) {
                    row.put("filesize", parts.sumOf { it.range!!.length })
                } else if (length != null && rate > 0L) {
                    val bytes = length.toDouble() / 8_000_000_000.0 * rate
                    if (bytes >= Long.MAX_VALUE.toDouble()) invalidDash()
                    row.put("filesize_approx", bytes.toLong())
                }
                tracks.add(Track(row, parts))
            }
        }
        // An embedded MPD has no URL for a player to renegotiate unsupported tracks.
        // Prefer a declared progressive alternative to offering a silent rendition.
        if (embedded && audioDeclared && tracks.none { it.format.text("vcodec") == "none" }) invalidDash()
        if (text.length() > 0) for (track in tracks) {
            if (track.format.text("vcodec") != "none") track.format.put(MANIFEST_TEXT, text)
        }
        return tracks
    }

    private suspend fun load(source: Source) = withContext(Dispatchers.IO) {
        parse(source, NativeWeb.text(source.url, 2_000_000, source.headers))
    }
    suspend fun expand(source: Source): List<JSONObject> = load(source).map { it.format }
    suspend fun download(
        track: NativeStream, dir: File, key: String, limitKiB: Int, progress: (TransferProgress) -> Unit,
        client: NativeHlsClient, read: suspend (String, Int, Map<String, String>) -> String
    ): File {
        val xml = read(track.source.url, 2_000_000, track.source.headers)
        return downloadTrack(track, parse(track.source, xml), dir, key, limitKiB, progress, client)
    }

    /** A split audio/video transfer can share one immutable snapshot of its MPD. */
    internal suspend fun downloadTrack(
        track: NativeStream, tracks: List<Track>, dir: File, key: String, limitKiB: Int,
        progress: (TransferProgress) -> Unit, client: NativeHlsClient
    ): File {
        val match = tracks.singleOrNull { it.format.text("format_id") == originalTrackId(track.id) } ?: invalidDash()
        if (match.segments.isEmpty() || match.format.text("url") != track.source.url) invalidDash()
        val webm = match.format.text("ext") == "webm"
        if (webm != (track.ext == "webm")) invalidDash()
        val kind = when {
            !webm -> null
            match.format.text("vcodec") == "none" -> NativeWebmTrack.AUDIO
            else -> NativeWebmTrack.VIDEO
        }
        if (kind != null && track.video != (kind == NativeWebmTrack.VIDEO)) invalidDash()
        val plan = NativeHlsPlan(track.source.url, emptyList(), emptyList(), match.segments, true, 0, webm = kind)
        return client.downloadPlan(plan, track.source, dir, key, limitKiB, progress)
    }
}
