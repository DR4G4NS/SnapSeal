package org.snapseal.nativeapp

import java.net.URI
import org.json.JSONArray
import org.jsoup.Jsoup
import org.jsoup.nodes.Document

private val driveItem = Regex("""(?<![\w$])["']?itemJson["']?\s*[:=]\s*\[""")
private val explicitDenial = Regex(
    """(?i)["'](?:(?:downloadDisabled|disableDownload|downloadRestricted|viewersCanCopyContentDisabled|isPrivate|isProtected|hasDrm|requiresLogin)["']\s*:\s*["']?(?:true|1)|(?:isAccessibleForFree|canDownload|allowDownload|downloadEnabled)["']\s*:\s*["']?(?:false|0))\b"""
)
private val blockedHeading = Regex(
    """(?i)^(?:access denied|you need access|you need permission|request access|sign in|unable to access|quota exceeded|se necesita acceso|necesitas acceso|solicitar acceso|acceso denegado|inicia sesión|permissão necessária|acesso negado)\b"""
)

/** Test the interstitial structure only. Never read or post any confirmation values. */
internal fun driveGate(raw: String): Document {
    val doc = Jsoup.parse(raw)
    if (doc.select("form[action*=accounts.google.com],form[action*=captcha],input[type=password]," +
            "[data-download-disabled=true],[itemprop=isAccessibleForFree][content=false]," +
            "[controlslist*=nodownload],video[data-drm]").isNotEmpty() ||
        blockedHeading.containsMatchIn(doc.title().trim()) ||
        doc.select("h1").any { blockedHeading.containsMatchIn(it.text().trim()) } ||
        explicitDenial.containsMatchIn(raw)) throw ProtectedMedia()
    if (doc.select("form#download-form,form input[name=confirm],#uc-download-link,.uc-warning-caption")
            .isNotEmpty()) throw NativeDriveConfirmation()
    return doc
}

internal fun drivePublication(file: DriveAddress, html: String): DrivePublication? {
    if (file.binary || html.length !in 1..4_000_000 || '<' !in html) return null
    val doc = driveGate(html)
    val canonical = doc.selectFirst("link[rel=canonical][href]")?.attr("href")
    val og = doc.selectFirst("meta[property=og:url]")?.attr("content")
    for (raw in listOfNotNull(canonical, og)) {
        if (raw.isBlank()) continue
        val value = runCatching { URI(file.url).resolve(raw.trim()) }.getOrNull() ?: return null
        // A canonical link is only an identity check. Ignore all sharing fields, never follow it.
        if (value.scheme != "https" || value.host !in setOf("drive.google.com", "docs.google.com") ||
            value.userInfo != null || value.port !in listOf(-1, 443)) return null
        val identity = if (value.path == "/open") NativeDrive.address(value.toString())
            else NativeDrive.address("https://" + value.host + value.rawPath)
        if (identity?.id != file.id || identity.binary) return null
    }
    val title = doc.selectFirst("meta[property=og:title]")?.attr("content").orEmpty()
        .ifBlank { doc.title().removeSuffix(" - Google Drive") }
    val publications = linkedMapOf<String, DrivePublication>()
    fun offer(raw: String, label: String, mime: String) {
        val target = NativeDrive.address(raw) ?: return
        if (target.binary && target.id == file.id) {
            val type = mime.substringBefore(';').trim().lowercase()
            val old = publications[target.url]
            if (old == null || old.mime.isEmpty() && type.isNotEmpty())
                publications[target.url] = DrivePublication(target, label.ifBlank { title }, type)
        }
    }
    // A public viewer may expose the file in a media element or an ordinary download link.
    for (node in doc.select("video[src],audio[src],video source[src],audio source[src],a[download][href]").take(12)) {
        if (node.closest("form,template,[hidden],[aria-hidden=true]") != null) continue
        offer(node.attr("src").ifBlank { node.attr("href") }, title, node.attr("type"))
    }
    // Read just the declared file descriptor. Do not interpret the viewer configuration as
    // executable code or inspect account information, API keys or sharing tokens.
    for (script in doc.select("script:not([src])").take(120)) {
        val text = script.data()
        if (text.length > 512_000 || "viewerData" !in text || "itemJson" !in text || file.id !in text) continue
        for (match in driveItem.findAll(text).take(3)) {
            val row = socialJson(text, match.range.last) as? JSONArray ?: continue
            val content = row.optString(11).lowercase()
            if (!content.startsWith("audio/") && !content.startsWith("video/")) continue
            val declaredId = row.optJSONArray(34)?.optJSONArray(2)?.optString(0).orEmpty()
            if (declaredId.isNotEmpty() && declaredId != file.id) continue
            offer(row.optString(18), row.optString(1), content)
        }
    }
    return publications.values.singleOrNull()
}
