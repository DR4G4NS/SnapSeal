package org.snapseal.nativeapp

import java.net.URI

/** One direct, user-chosen publication. Directory and profile URLs are never sent to a player. */
internal data class MaturePost(val page: URI, val site: String, val id: String) {
    fun accepts(next: String): Boolean {
        val other = maturePost(next) ?: return false
        if (site == "Erome" && page.path.startsWith("/a/") != other.page.path.startsWith("/a/")) return false
        return other.site == site && other.id == id
    }
}

private val barrierRoute = Regex(
    """(?i)(?:^|[./_-])(?:age[-_]?(?:gate|check|verif(?:y|ication)|wall)|verify[-_]?age|signin|login|register|captcha|consent|challenge|checkpoint|paywall|subscribe|membership|blocked)(?:$|[./_-])"""
)
private val forbiddenQuery = Regex(
    """(?i)(?:^|[&;])(?:private|access_?key|authkey|hash|password|age_?verified|verify_?age|age_?check|bypass)(?:=|&|;|$)"""
)
private val publicationKey = Regex("""[a-zA-Z0-9._~-]{2,220}""")
private val numberedRoute = Regex("""video[.-]?([a-zA-Z0-9_-]{3,48})""")
private val listingNames = setOf("index", "index.html", "home", "search", "category", "categories", "profile",
    "suggestions", "recent", "popular", "featured", "channels", "account", "premium", "members", "trending",
    "feed", "recommended", "recommendations", "latest", "new", "profiles", "channel", "users", "user", "tags")

internal fun maturePrivateQuery(query: String?) = forbiddenQuery.containsMatchIn(query.orEmpty())

internal fun maturePost(raw: String): MaturePost? {
    val url = publicAsset(raw) ?: return null
    val page = URI(url)
    val site = NativeMature.name(page.host) ?: return null
    if (page.port !in listOf(-1, 443)) return null
    if (barrierRoute.containsMatchIn(page.host + page.path)) throw ProtectedMedia()
    if (rememberedUrl(url) == null || maturePrivateQuery(page.query) || page.rawPath.startsWith("//") ||
        page.rawPath.endsWith("//") ||
        page.rawFragment != null || page.rawPath.contains("%2f", true) || page.rawPath.contains("%5c", true)) return null
    val parts = page.path.trim('/').split('/')
    if (parts.size !in 1..6 || parts.any { it.isBlank() || it == "." || it == ".." }) return null
    val first = parts.first().lowercase()
    if (first in listingNames) return null
    val second = parts.getOrNull(1)
    val key = when {
        first in setOf("video", "videos", "watch", "embed", "v") -> second
        site == "Erome" && first == "a" && parts.size == 2 -> second
        site == "Pornhub" && first == "view_video.php" && parts.size == 1 -> page.rawQuery.orEmpty().split('&')
            .filter { it.startsWith("viewkey=") }.singleOrNull()?.substringAfter('=')
        site == "Pornhub" && first == "shorties" -> second
        site == "SpankBang" && second in setOf("video", "embed") -> parts[0]
        site == "Tube8" && first == "porn-video" && parts.size >= 2 -> parts.last()
        site == "EPorner" && first == "hd-porn" -> second
        site in setOf("EPorner", "XVideos", "XNXX") && first in setOf("quickies", "embedframe") -> second
        site in setOf("EPorner", "XVideos", "XNXX") -> numberedRoute.matchEntire(parts[0])?.groupValues?.get(1)
        site in setOf("Beeg", "Redtube") && parts.size == 1 && first.removePrefix("-").all(Char::isDigit) -> first
        else -> null
    } ?: return null
    if (!publicationKey.matches(key) || key.contains("..") || key.lowercase() in listingNames) return null
    return MaturePost(page, site, key)
}
