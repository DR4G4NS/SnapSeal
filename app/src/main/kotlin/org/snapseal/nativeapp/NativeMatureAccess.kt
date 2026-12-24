package org.snapseal.nativeapp

import org.json.JSONObject
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

private val hiddenStyle = Regex("""(?i)(?:^|;)\s*(?:display\s*:\s*none|visibility\s*:\s*hidden)(?:\s*!important)?\s*(?:$|;)""")
private val nonContent = Regex(
    """(?i)(?:^|[\s_-])(?:ad|ads|advert|advertising|banner|sponsored|promoted|trailer|teaser|preview|related|suggestions?|suggested|recommendations?|recommended|thumbnail|sidebar|comments?|replies)(?:$|[\s_-])"""
)
private val blockedElement = setOf(
    "agegate", "agegateoverlay", "agegatecontainer", "agegatewrapper", "ageverification",
    "ageverificationmodal", "ageverificationoverlay", "ageverificationcontainer", "ageverificationform",
    "ageverificationscreen", "ageverificationpage", "ageverificationdialog", "agegateform", "agegatemodal",
    "agegatepage", "agegatescreen", "agecheck", "ageconfirm", "ageconfirmation",
    "agewall", "verifyage", "adultgate", "confirmage", "over18", "captcha", "recaptcha",
    "challengeform", "consentrequired", "membershiprequired", "subscribersonly", "signinrequired",
    "loginrequired", "lockedplayer", "novideo", "removedvideoinfo", "geoblocked", "paywall", "privatevideo"
)
private val requirementWords = Regex(
    """(?i)^(?:please )?(?:age (?:check|gate|verification|confirmation)|verify your age|confirm your age|are you (?:at least |over )?18|i am (?:at least |over )?18|eres mayor de 18|tienes más de 18|você tem (?:mais de )?18|verifica tu edad|confirma tu edad|verificación de edad|confirmar idade|verificação de idade|sou maior de 18|soy mayor de 18|acceso restringido|inicia sesión|sign in to (?:view|watch)|log in to (?:view|watch)|access denied|members only|private video|video (?:unavailable|is disabled|removed)|consent required|just a moment|security check|captcha)\b"""
)
private val blockedBoolean = Regex(
    """(?i)["'](?:age[-_]?(?:gate|verification|check)(?:[-_]?required)?|requires[-_]?age[-_]?verification|is[-_]?age[-_]?restricted|locked[-_]?player|(?:is[-_]?)?(?:private|premium|locked|paywalled|restricted|protected|encrypted)|geo[-_]?blocked|(?:has[-_]?)?drm|requires[-_]?login|login[-_]?required|paywall|no[-_]?download|disable[-_]?download|download[-_]?blocked)["']\s*:\s*["']?(?:true|1|required)\b"""
)
private val deniedBoolean = Regex(
    """(?i)["'](?:age[-_]?verified|is[-_]?age[-_]?verified|isAccessibleForFree|is[-_]?public|allow[-_]?download|download[-_]?(?:enabled|allowed)|can[-_]?(?:download|play|view))["']\s*:\s*["']?(?:false|0|no|disabled)\b"""
)
private val blockedMode = Regex(
    """(?i)["'](?:visibility|access|privacy|availability|status)["']\s*:\s*["'](?:private|protected|paywall(?:ed)?|premium|restricted|age_verification_required|login_required|locked|members_only|blocked)["']"""
)
private val restrictedData = Regex(
    """(?i)["'](?:drm|drm[-_]?data|drm[-_]?info|content[-_]?protection|license[-_]?url)["']\s*:\s*(?:\{|\[|["'](?:https?:|widevine|fairplay|playready))"""
)
private val accessAttrs = listOf("data-age-gate", "data-age-verification", "data-verify-age",
    "data-drm", "data-locked", "data-paywall", "data-login-required", "data-requires-login",
    "data-age-check", "data-age-verification-required", "data-download-disabled", "data-no-download", "data-private")

internal fun Element.matureHidden(): Boolean {
    var node: Element? = this
    while (node != null) {
        if (node.hasAttr("hidden") || node.hasAttr("inert") || node.attr("aria-hidden").equals("true", true) ||
            node.normalName() in setOf("template", "noscript") || hiddenStyle.containsMatchIn(node.attr("style")))
            return true
        node = node.parent()
    }
    return false
}

/** Keep album placeholders in the original order, never navigation or suggestion blocks. */
internal fun Element.matureContainer(): Boolean {
    var node: Element? = this
    while (node != null) {
        if (node.normalName() in setOf("aside", "footer", "nav", "template", "noscript") ||
            node.hasAttr("data-related") || node.hasAttr("data-recommendation") ||
            node.attr("role").equals("navigation", true) ||
            nonContent.containsMatchIn(node.className() + " " + node.id())) return false
        node = node.parent()
    }
    return true
}

internal fun Element.matureContent() = !matureHidden() && matureContainer()

/** Share the access and preview vocabulary with the manual WebView probe.
 * These expressions are constants, never strings supplied by the page. */
internal fun matureBrowserRules(): String {
    fun Regex.js() = pattern.removePrefix("(?i)")
    return JSONObject()
        .put("markers", org.json.JSONArray(blockedElement.toList()))
        .put("attributes", org.json.JSONArray(accessAttrs))
        .put("labels", requirementWords.js())
        .put("reference", barrierReference.js())
        .put("extras", nonContent.js())
        .put("flags", org.json.JSONArray(listOf(blockedBoolean, deniedBoolean, blockedMode, restrictedData)
            .map { it.js() }))
        .toString()
}

private fun isBarrier(node: Element): Boolean {
    if (node.attr("controlslist").contains("nodownload", true) ||
        node.attr("data-allow-download").lowercase() in setOf("0", "false", "no") ||
        node.attr("itemprop").equals("isAccessibleForFree", true) &&
            node.attr("content").ifBlank { node.ownText() }.trim().lowercase() in setOf("false", "no", "0"))
        return true
    if (accessAttrs.any { node.hasAttr(it) && node.attr(it).lowercase() !in setOf("false", "0", "no", "off") })
        return true
    if (node.normalName() == "input" && node.attr("type").equals("password", true)) return true
    if (node.normalName() in setOf("form", "iframe") &&
        barrierReference.containsMatchIn(node.attr("action") + " " + node.attr("src"))) return true
    if (node.normalName() in setOf("title", "h1", "h2", "button", "legend") &&
        requirementWords.containsMatchIn(node.text().trimStart(' ', '¿'))) return true
    val markers = node.id() + " " + node.className() + " " + node.attr("name")
    return markers.lowercase().split(' ').any { it.replace("-", "").replace("_", "") in blockedElement }
}
private val barrierReference = Regex("""(?i)age[-_]?(?:gate|check|verif|confirm)|verify[-_]?age|captcha|consent[-_]?required|checkpoint""")

/** A preview, poster or structured-data URL cannot grant access to a gated page. */
internal fun checkMatureAccess(doc: Document, html: String) {
    if (blockedBoolean.containsMatchIn(html) || deniedBoolean.containsMatchIn(html) ||
        blockedMode.containsMatchIn(html) || restrictedData.containsMatchIn(html)) throw ProtectedMedia()
    for (node in doc.select("title,h1,h2,button,legend,input,form,iframe,[id],[class],[name],[controlslist]," +
        "[itemprop],[data-allow-download]," + accessAttrs.joinToString(",") { "[$it]" })) {
        // Optional, hidden account forms are common in otherwise public pages. An explicit age
        // gate or restriction still counts even if CSS or a later script would control its visibility.
        if (node.normalName() == "input" && node.attr("type").equals("password", true) && node.matureHidden())
            continue
        if (isBarrier(node)) throw ProtectedMedia()
    }
}

internal fun checkMatureRecord(obj: JSONObject) {
    socialGuard(obj)
    for (field in listOf("access", "restrictions", "permissions", "player", "playback")) {
        socialGuard(obj.optJSONObject(field))
    }
    if (obj.optBoolean("lockedPlayer") || obj.optBoolean("ageVerificationRequired") ||
        obj.optBoolean("isPremium") || obj.optBoolean("isLocked")) throw ProtectedMedia()
}
