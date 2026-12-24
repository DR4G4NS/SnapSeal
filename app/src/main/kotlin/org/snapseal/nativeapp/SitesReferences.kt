package org.snapseal.nativeapp

import android.content.Context
import java.text.Normalizer
import org.json.JSONArray

internal enum class SiteAccess(val code: String, val title: String) {
    MANUAL("manual", "Solo por enlace"),
    SHORT("short", "Enlace acortado"),
    HISTORICAL("historical", "Histórico")
}

internal fun siteSearchKey(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFD)
    .filter { it.isLetterOrDigit() }.lowercase()

/** The optional 18+ directory uses an exact, local allowlist. Never infer a URL from a label. */
internal class SiteReference(
    val name: String,
    val aliases: List<String>,
    val access: SiteAccess,
    val notice: String,
    val alternative: Site?
) {
    val adultHome = NativeMature.homes[name]?.takeIf { access == SiteAccess.MANUAL }
    val accessLabel = if (adultHome != null) "18+" else access.title
    private val terms = listOf(name) + aliases + listOfNotNull(adultHome?.let { browserHost(it).removePrefix("www.") })
    private val keys = terms.map(::siteSearchKey).distinct()
    private val domains = terms.filter { '.' in it && ' ' !in it }.map { it.lowercase() }

    fun matchesKey(query: String) = query.isNotBlank() && keys.any { query in it }

    fun matchesHost(host: String): Boolean {
        if (host.isBlank()) return false
        if (domains.any { host == it || host.endsWith(".$it") }) return true
        // Some old extractors have no verified host. Match a typed service name
        // without constructing, storing or suggesting a domain for the user.
        return access == SiteAccess.MANUAL && domains.isEmpty() &&
            siteSearchKey(host.substringBeforeLast('.').substringAfterLast('.')) in keys
    }
}

internal class ReferenceCatalog(json: String) {
    val entries = JSONArray(json).items().mapNotNull { row ->
        val access = SiteAccess.entries.firstOrNull { it.code == row.text("status") } ?: return@mapNotNull null
        val name = row.text("name")
        if (name.isBlank() || row.text("url").isNotEmpty() || "/" in name) return@mapNotNull null
        val aliases = row.optJSONArray("aliases")?.let { values ->
            (0 until values.length()).map { values.optString(it).trim() }
                .filter { it.isNotBlank() && "/" !in it && ":" !in it }
        }.orEmpty()
        val alternative = if (access == SiteAccess.HISTORICAL)
            sites.firstOrNull { it.name == row.text("alternative") } else null
        SiteReference(name, aliases, access, row.text("notice"), alternative)
    }.distinctBy { it.name }.sortedBy { siteSearchKey(it.name) }

    fun forAddress(address: String?): List<SiteReference> {
        val host = address?.let(::browserHost)?.lowercase().orEmpty()
        return if (host.isEmpty()) emptyList() else entries.filter { it.matchesHost(host) }
    }

    fun search(text: String, access: SiteAccess? = null): List<SiteReference> {
        val key = siteSearchKey(text)
        val byHost = forAddress(browserInput(text))
        return entries.filter {
            (access == null || access == it.access) &&
                (text.isBlank() || it in byHost || it.matchesKey(key))
        }
    }

    // The site that published a clip can differ from the one hosting it. Preserve
    // the supplied URL exactly, and never expand or guess the old redirects.
    fun submittedUrl(text: String): String? {
        val url = publicAsset(text) ?: return null
        if (forAddress(url).any { it.access != SiteAccess.MANUAL }) return null
        return url
    }
}

internal fun Context.referenceCatalog() = assets.open("site_references.json").bufferedReader().use {
    ReferenceCatalog(it.readText())
}
