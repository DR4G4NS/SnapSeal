package org.snapseal.nativeapp

import org.json.JSONObject

private val disabled = setOf("false", "0", "no", "disabled")
private val enabled = setOf("true", "1", "yes", "required")
private fun JSONObject.off(key: String) = text(key).trim().lowercase() in disabled
private fun JSONObject.on(key: String) = text(key).trim().lowercase() in enabled

/** Call only after matching the requested track, album or playlist. Missing fields and
 * pending encodes are not refusals. A private child does not make its whole playlist private.
 */
internal fun JSONObject.checkMusicAccess(site: MusicSite, collection: Boolean = false) {
    socialGuard(this)
    if (!collection && (off("streamable") || off("downloadable"))) throw ProtectedMedia()
    val denied = when (site) {
        MusicSite.SOUND -> off("public") || text("sharing").lowercase() in setOf("private", "secret", "unlisted") ||
            text("policy").uppercase() in setOf("BLOCK", "BLOCKED", "RESTRICTED")
        MusicSite.PALCO -> on("bloqueada") || on("bloqueado") || on("privado") || on("privada") ||
            on("exigeLogin") || on("restrita") || off("publico") || off("publica") ||
            !collection && (off("podeBaixar") || off("permiteDownload") || off("downloadLiberado") ||
                off("downloadAllowed") || off("canDownload") || off("download"))
        MusicSite.BAND -> on("is_draft") || on("is_capped") || on("unreleased_track") || off("streaming")
        MusicSite.MIX -> off("isPlayable") || text("restrictedReason").isNotBlank() || on("isDraft") ||
            on("isUnlisted") || on("isExclusive") || on("isExclusivePreviewOnly") || on("isDisabledCopyright")
    }
    if (denied) throw ProtectedMedia()
}

/** A refusal on a child excludes just its row. Keep the original collection offsets. */
internal fun JSONObject.publicMusicRow(site: MusicSite): Boolean = try {
    checkMusicAccess(site)
    true
} catch (_: ProtectedMedia) {
    false
}
