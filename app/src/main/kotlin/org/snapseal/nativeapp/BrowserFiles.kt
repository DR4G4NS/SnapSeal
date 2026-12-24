package org.snapseal.nativeapp

import android.view.View
import java.net.URI

internal enum class BrowserFileKind { PHOTO, AUDIO, VIDEO, DOCUMENT }

internal data class BrowserPublicFile(
    val url: String, val kind: BrowserFileKind, val name: String, val mime: String
)

private val readableWebDocuments = mapOf(
    "application/pdf" to setOf("pdf"),
    "text/plain" to setOf("txt", "srt", "vtt", "lrc"),
    "text/vtt" to setOf("vtt"),
    "application/x-subrip" to setOf("srt")
)

/** A document may be handed to a viewer by URL, never imported as media.
 * Discard server filenames. The URL and a matching declared type determine the action. */
internal fun browserPublicFile(raw: String?, declaredMime: String?): BrowserPublicFile? {
    val url = screenAsset(raw) ?: return null
    val type = declaredMime.orEmpty().substringBefore(';').trim().lowercase()
    val name = URI(url).path.orEmpty().substringAfterLast('/')
    val ext = name.substringAfterLast('.', "").lowercase()
    val kind = when {
        type in readableWebDocuments -> {
            if (ext !in readableWebDocuments.getValue(type)) return null
            BrowserFileKind.DOCUMENT
        }
        ext in setOf("pdf", "txt", "srt", "vtt", "lrc", "zip", "rar", "gz", "html", "htm", "svg") -> return null
        photoUrl(url, type) != null -> BrowserFileKind.PHOTO
        type.isNotEmpty() && type != "application/octet-stream" && !type.startsWith("video/") &&
            !type.startsWith("audio/") && type !in setOf("application/vnd.apple.mpegurl",
                "application/x-mpegurl", "application/dash+xml") -> return null
        mediaUrl(url, type) == null -> return null
        type.startsWith("audio/") || audioUrl(url) -> BrowserFileKind.AUDIO
        else -> BrowserFileKind.VIDEO
    }
    return BrowserPublicFile(url, kind, browserTitle(name, url), type)
}

/** The system can report an attachment instead of committing a navigation. Only grant
 * the direct-address path to that exact, explicitly requested URL, once. */
internal class BrowserFileRequest {
    private var address: String? = null
    fun begin(url: String) { address = screenAsset(url) }
    fun clear() { address = null }
    fun page(url: String, complete: Boolean) {
        if (complete || address != url) clear()
    }
    fun take(raw: String?): Boolean {
        val explicit = address ?: return false
        clear()
        return raw == explicit
    }
}

internal fun MainActivity.browserFilePrompt(file: BrowserPublicFile, accept: () -> Unit) {
    val button = when (file.kind) {
        BrowserFileKind.PHOTO -> "Ver foto"
        BrowserFileKind.DOCUMENT -> "Abrir con"
        else -> "Ver formatos"
    }
    val title = when (file.kind) {
        BrowserFileKind.PHOTO -> "Foto"
        BrowserFileKind.DOCUMENT -> "Abrir con otra aplicación"
        else -> "Enlace multimedia"
    }
    sheet(column().apply {
        put(heading(title), full, 50)
        put(label("https://" + URI(file.url).rawAuthority, 15, ink, true, 14).apply {
            textDirection = View.TEXT_DIRECTION_LTR
        }, left = 16, right = 16, bottom = 8)
        put(label(file.name, 15, ink, lines = 4), left = 16, right = 16, bottom = 4)
        if (file.mime.isNotBlank()) put(label(file.mime, 13, soft), left = 16, right = 16, bottom = 10)
        if (file.kind == BrowserFileKind.DOCUMENT) {
            put(uiLabel("La aplicación que elijas recibirá el enlace público.", 14, soft, lines = 4),
                left = 16, right = 16, bottom = 10)
        }
    }, row().apply {
        put(pill("Cancelar", false) { pop() }, 0, full, 1f, right = 6)
        put(pill(button) { pop(); accept() }, 0, full, 1f, left = 6)
    })
}
