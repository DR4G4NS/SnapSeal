package org.snapseal.nativeapp

import java.net.URI
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject

/** A Drive warning is an action for the browser. Do not submit it, retry, or switch extractors. */
internal class NativeDriveConfirmation :
    IllegalStateException("Google Drive necesita tu confirmación en el navegador.")

internal data class DriveAddress(val url: String, val id: String, val binary: Boolean)
internal data class DrivePublication(val link: DriveAddress, val title: String = "", val mime: String = "")

/** A public file can only come from the selected URL or a link explicitly declared by its viewer. */
internal object NativeDrive {
    private val viewerHosts = setOf("drive.google.com", "docs.google.com")
    private const val FILE_HOST = "drive.usercontent.google.com"
    private val fileId = Regex("""[A-Za-z0-9_-]{12,140}""")
    private val viewerPath = Regex("""/file/d/([A-Za-z0-9_-]{12,140})(?:/view|/preview)?/?""")
    private val publicOptions = setOf("id", "usp", "embedded", "hl", "rm")
    private val loginHosts = setOf("accounts.google.com", "consent.google.com")
    private val fileExt = mapOf("audio/mpeg" to "mp3", "audio/mp4" to "m4a", "audio/aac" to "aac",
        "audio/ogg" to "ogg", "audio/webm" to "weba", "audio/flac" to "flac", "audio/wav" to "wav",
        "audio/x-wav" to "wav", "video/mp4" to "mp4", "video/webm" to "webm", "video/ogg" to "ogv",
        "video/x-matroska" to "mkv", "video/quicktime" to "mov", "video/x-msvideo" to "avi")

    fun owns(host: String) = host in viewerHosts || host == FILE_HOST

    internal fun address(raw: String): DriveAddress? {
        val url = rememberedUrl(publicAsset(raw) ?: return null) ?: return null
        val uri = URI(url)
        val host = uri.host.lowercase()
        if (!owns(host) || uri.port !in listOf(-1, 443) || uri.rawPath != uri.path) return null
        val query = linkedMapOf<String, String>()
        for (field in uri.rawQuery.orEmpty().split('&')) {
            if (field.isEmpty()) continue
            val key = field.substringBefore('=')
            val value = field.substringAfter('=', "")
            if (key in query || value.length > 140 || value.any { !it.isLetterOrDigit() && it !in "_-" })
                return null
            query[key] = value
        }
        if (uri.path == "/uc" || host == FILE_HOST && uri.path == "/download") {
            if (query.keys.any { it !in setOf("id", "export") } ||
                query.getOrDefault("export", "download") != "download") return null
            val id = query["id"]?.takeIf(fileId::matches) ?: return null
            return DriveAddress(url, id, true)
        }
        if (host !in viewerHosts || query.keys.any { it !in publicOptions }) return null
        val id = if (uri.path == "/open") query["id"]?.takeIf(fileId::matches)
            else viewerPath.matchEntire(uri.path)?.groupValues?.get(1)
        if (id == null || query["id"]?.let { it != id } == true) return null
        return DriveAddress(url, id, false)
    }

    internal fun accepts(origin: DriveAddress, next: String): Boolean {
        val target = runCatching { URI(next) }.getOrNull() ?: return false
        val host = target.host?.lowercase() ?: return false
        if (host in loginHosts) throw ProtectedMedia()
        if (owns(host) && target.query.orEmpty().split('&').any { it.substringBefore('=') == "confirm" })
            throw NativeDriveConfirmation()
        val other = address(next) ?: return false
        return other.id == origin.id && other.binary == origin.binary
    }

    suspend fun extract(url: String): JSONObject? = read(url, { file ->
        NativeWeb.text(file.url, headers = mapOf("Accept" to "text/html,application/xhtml+xml")) { next ->
            if (!accepts(file, next)) throw ProtectedMedia()
            true
        }
    }, { identify(it) })

    internal suspend fun read(
        url: String, page: suspend (DriveAddress) -> String, probe: suspend (DrivePublication) -> NativeProbe
    ): JSONObject? {
        val original = publicAsset(url)?.let(::URI) ?: return null
        if (owns(original.host.lowercase())) {
            val keys = original.query.orEmpty().split('&').map { it.substringBefore('=').lowercase() }
            if ("confirm" in keys) throw NativeDriveConfirmation()
            if ("resourcekey" in keys || "authuser" in keys) throw ProtectedMedia()
        }
        val input = address(url) ?: return null
        val selected = if (input.binary) DrivePublication(input)
            else drivePublication(input, page(input)) ?: return null
        if (selected.mime.isNotEmpty() && selected.mime !in fileExt) return null
        val result = probe(selected)
        if (selected.mime.isNotEmpty() && result.kind.audio != selected.mime.startsWith("audio/")) return null
        val row = JSONObject().put("url", selected.link.url).put("format_id", "drive")
            .put("protocol", "https").put("ext", result.kind.ext)
        if (result.length > 0) row.put("filesize", result.length)
        if (result.kind.audio) row.put("vcodec", "none")
        val title = socialText(selected.title).take(200).ifBlank { "Google Drive" }
        return JSONObject().put("id", input.id).put("title", title).put("webpage_url", input.url)
            .put("extractor", "NativeDrive").put("formats", JSONArray().put(row))
    }

    internal suspend fun identify(
        publication: DrivePublication,
        open: suspend (String, Map<String, String>, (String) -> Boolean) -> HttpsURLConnection = NativeWeb::open
    ): NativeProbe {
        val file = publication.link
        val reader = NativeFile { url, headers ->
            val connection = open(url, headers) { next ->
                if (!accepts(file, next)) throw ProtectedMedia()
                true
            }
            val type = connection.contentType.orEmpty().substringBefore(';').trim().lowercase()
            if (type in setOf("text/html", "application/xhtml+xml")) stopOnHtml(connection)
            connection
        }
        return reader.probe(Source(file.url, emptyMap(), "https"), fileExt[publication.mime].orEmpty())
    }

    private suspend fun stopOnHtml(connection: HttpsURLConnection): Nothing {
        val context = currentCoroutineContext()
        val socket = NativeConnection(connection, context)
        try {
            val prefix = ByteArray(64 * 1024)
            var size = 0
            connection.inputStream.use { input ->
                while (size < prefix.size) {
                    context.ensureActive()
                    val n = input.read(prefix, size, prefix.size - size)
                    if (n <= 0) break
                    size += n
                }
            }
            driveGate(String(prefix, 0, size, Charsets.UTF_8))
            throw ProtectedMedia()
        } finally {
            socket.close()
        }
    }
}
