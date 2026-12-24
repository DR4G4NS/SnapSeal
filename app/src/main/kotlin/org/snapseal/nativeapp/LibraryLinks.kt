package org.snapseal.nativeapp

import java.net.URI
import java.util.UUID
import org.json.JSONObject

private val localAuthority = Regex("[A-Za-z0-9._-]+")
private val localExtension = Regex("[A-Za-z0-9]{1,12}")
private val nestedAddress = Regex("""(?i)(?:https?|file|content|blob)(?::|%3a)(?:/|%2f)""")

/** An Android document ID is opaque. Never strip query parameters to fabricate
 * another ID, and never treat the address of a remote file as a local grant. */
internal fun localDocumentUri(value: String, tree: Boolean = false): Boolean {
    if (!value.startsWith("content://") || '?' in value || '#' in value) return false
    val uri = runCatching { URI(value) }.getOrNull() ?: return false
    if (!localAuthority.matches(uri.rawAuthority.orEmpty())) return false
    val path = uri.path ?: return false
    if (path.length < 2 || path.any(Char::isISOControl) || nestedAddress.containsMatchIn(path)) return false
    if (!tree) return true
    val id = uri.rawPath.removePrefix("/tree/")
    return id != uri.rawPath && id.isNotBlank() && '/' !in id
}

// Keep ordinary local names literal, including accents and case. A stale
// provider response can return the URL itself in place of a display name.
internal fun String.localDisplayName(): String =
    if (isBlank() || "://" in this || nestedAddress.containsMatchIn(this) || '?' in this && '=' in this)
        "Archivo local" else this

private fun localTransfer(
    id: String, title: String, uri: String, bytes: Long, extension: String, audio: Boolean, destination: String = ""
): Transfer {
    val ext = extension.takeIf(localExtension::matches).orEmpty()
    val tree = destination.takeIf { localDocumentUri(it, tree = true) }.orEmpty()
    return Transfer(id, title.localDisplayName(), "", Format(ext.uppercase(), "local", audio),
        stage = Stage.DONE, progress = 100, uri = uri, size = bytes.coerceAtLeast(0L), extension = ext,
        destination = tree)
}

/** A new local file has its own identity. Never copy selectors, source,
 * download state, temporary images or private input into the public queue. */
internal fun Transfer.localRecord(
    entryId: String, bytes: Long, uri: String = "", extension: String = this.extension,
    destination: String = this.destination
) = localTransfer(entryId, title, uri, bytes, extension, format.audio, destination)

private fun localLink(
    id: String, title: String, uri: String, bytes: Long, extension: String, audio: Boolean
): Transfer? {
    if (!localDocumentUri(uri)) return null
    val key = runCatching { UUID.fromString(id).toString() }.getOrNull()
        ?: UUID.nameUUIDFromBytes(uri.toByteArray()).toString()
    return localTransfer(key, title, uri, bytes, extension, audio)
}

/** No routing fields, captured headers, source URL, artwork or destination.
 * Rebuild the in-memory row as well, so opening a file cannot restore an old origin. */
internal fun Transfer.asLocalLink(): Transfer? {
    if (stage != Stage.DONE || privateDownload || sealedInput.isNotEmpty()) return null
    return localLink(id, title, uri, size, extension, format.audio)
}

internal fun Transfer.encodeLocalLink(): JSONObject = JSONObject().put("id", id).put("name", title)
    .put("uri", uri).put("size", size).put("ext", extension).put("audio", format.audio)

internal fun readLocalLink(row: JSONObject): Transfer? {
    // A previous release wrote whole Transfer records. Only a public terminal
    // record may migrate, even when the older row also has the six local fields.
    if (row.has("stage") && row.getString("stage") != Stage.DONE.name ||
        row.optBoolean("private") || row.text("sealedInput").isNotEmpty()) return null
    return localLink(row.getString("id"), row.getString("name"), row.getString("uri"),
        row.optLong("size"), row.text("ext"), row.getBoolean("audio"))
}
