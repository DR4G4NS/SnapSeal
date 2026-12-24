package org.snapseal.nativeapp

import java.net.URI

/** X appends an origin number and sometimes a share code to its public permalinks.
 * Never treat an arbitrary 's' flag as public, and never forward a tracking value. */
private val publicXHosts = setOf("x.com", "www.x.com", "mobile.x.com", "m.x.com",
    "twitter.com", "www.twitter.com", "mobile.twitter.com", "m.twitter.com")
private val xPath = Regex("""^/([A-Za-z0-9_]{1,32}|i/web)/status(?:es)?/([0-9]{3,32})(/(video|photo)(?:/([1-4]))?)?/?$""")
private val xShares = Regex("""(?:s=[0-9]{1,4}|t=[A-Za-z0-9_-]{1,160}|lang=[a-zA-Z-]{2,16}|ref_src=[a-zA-Z0-9_.%\-]{1,160})""")
private val xReservedHandles = setOf("login", "logout", "messages", "inbox", "dm", "account", "settings", "auth",
    "signup", "private", "checkout", "accounts", "signin", "payments", "direct", "compose", "notifications")

internal fun URI.xWebHost() = host?.lowercase() in publicXHosts && port in setOf(-1, 443) &&
    userInfo == null && scheme.equals("https", true)

internal fun xPage(raw: String?): Boolean {
    if (raw == null || !(raw.contains("x.com/", true) || raw.contains("twitter.com/", true))) return false
    return runCatching { URI(raw).xWebHost() }.getOrDefault(false)
}

/** Some WebView versions keep reporting the sign-in address after pushState.
 * A caller may check for a new, public X route, never inspect the sign-in view. */
internal fun xLoginEntry(raw: String): Boolean {
    if (!xPage(raw) || raw.length > 2048) return false
    val uri = URI(raw)
    return uri.rawPath.trimEnd('/') in setOf("/login", "/i/flow/login") &&
        uri.rawFragment.isNullOrEmpty() && publicAsset(raw) != null
}

/** Return only a public status and its attachment index. Query parameters are
 * never part of the publication identity used by the chooser or a saved job. */
internal fun xPermalink(raw: String?): SocialPost? {
    if (raw == null || !raw.contains("/status") || raw.length !in 9..2048) return null
    val uri = runCatching { URI(raw) }.getOrNull() ?: return null
    if (!uri.xWebHost() || !uri.rawFragment.isNullOrEmpty()) return null
    if (!uri.rawQuery.isNullOrEmpty()) {
        val fields = uri.rawQuery.split('&')
        if (fields.size > 4 || fields.any { !xShares.matches(it) } ||
            fields.map { it.substringBefore('=') }.distinct().size != fields.size) return null
    }
    val (user, id, suffix, kind, slot) = xPath.matchEntire(uri.rawPath.orEmpty())?.destructured ?: return null
    if (user.lowercase() in xReservedHandles || kind == "photo" && slot.isEmpty()) return null
    val canonical = "https://x.com/$user/status/$id$suffix"
    return SocialPost(SocialSite.X, canonical, id, user.takeUnless { it == "i/web" || it == "i" }.orEmpty(),
        slot.toIntOrNull() ?: 0, kind == "photo")
}

internal fun cleanXShare(raw: String): String =
    if ('?' in raw && raw.contains("/status")) xPermalink(raw)?.url ?: raw else raw
