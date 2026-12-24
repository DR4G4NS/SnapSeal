package org.snapseal.nativeapp

import android.net.ConnectivityManager
import android.webkit.WebViewClient
import java.net.IDN
import java.net.URI
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

/** Resolve only text explicitly entered by the user. WebView redirects, embeds
 * and media must still pass the normal HTTPS parser without any rewriting. */
internal fun typedAddress(input: String): String? {
    val value = input.trim()
    if (value.isEmpty() || value.length > 8192 || value.any { it.isISOControl() || it == '\\' ||
            it.category == CharCategory.FORMAT }) return null
    val withoutScheme = when {
        value.startsWith("https://", true) -> value.substring(8)
        value.startsWith("http://", true) -> value.substring(7)
        else -> value
    }
    val cut = withoutScheme.indexOfAny(charArrayOf('/', '?', '#')).takeIf { it >= 0 } ?: withoutScheme.length
    val authority = withoutScheme.substring(0, cut)
    if (authority.isEmpty() || authority.any { it.isWhitespace() || it == '@' || it == '%' }) return null
    val domain = authority.substringBefore(':')
    val port = authority.substring(domain.length)
    if (port.isNotEmpty() && (port.length !in 2..6 || !port.drop(1).all { it in '0'..'9' })) return null
    val host = if (domain.all { it.code < 128 }) domain else runCatching {
        IDN.toASCII(domain, IDN.USE_STD3_ASCII_RULES)
    }.getOrNull() ?: return null
    val suffix = withoutScheme.substring(cut).replace(" ", "%20")
    return webUrl("https://" + host + (if (value.startsWith("http://", true) && port == ":80") "" else port) + suffix)
}

/** The search box also accepts typed domains, upgraded HTTP and IDNs.
 * An exact shared HTTPS link continues to use the media selector. */
internal fun typedSearchAddress(input: String, links: List<String>): String? {
    if (links.size > 1 || input == links.singleOrNull()) return null
    return browserInput(input)
}

internal fun addressSearchQuery(input: String): String? {
    val term = input.trim()
    if (term.isEmpty() || term.length >= 300) return null
    return term.takeUnless { query ->
        query.any { it in "/:@\\.?=#%" || it.isISOControl() || it.category == CharCategory.FORMAT }
    }
}

// Chromium adds a slash to a bare origin, removes :443 and percent-encodes
// non-ASCII path characters. Compare only the main resource, never fragments.
internal fun sameWebDocument(a: String?, b: String?): Boolean {
    if (a.isNullOrEmpty() || b.isNullOrEmpty()) return false
    if (a == b) return true
    fun key(url: String): String? {
        val parsed = URI(webUrl(url) ?: return null)
        val uri = URI(parsed.toASCIIString())
        val port = if (uri.port in listOf(-1, 443)) "" else ":${uri.port}"
        return uri.host.lowercase() + port + uri.rawPath.ifEmpty { "/" } +
            (uri.rawQuery?.let { "?$it" } ?: "")
    }
    val first = key(a) ?: return false
    return first == key(b)
}

internal open class BrowserNetwork(private val manager: ConnectivityManager?) {
    open fun offline() = runCatching { manager?.activeNetwork == null }.getOrDefault(false)
    open fun state() = runCatching { manager?.networkReadiness(false) }.getOrNull() ?: NetworkReadiness.UNSUITABLE
    open fun signals(): Flow<Unit> = manager?.defaultRouteSignals() ?: emptyFlow()
}

internal fun browserError(code: Int, offline: Boolean) = when (code) {
    WebViewClient.ERROR_HOST_LOOKUP, WebViewClient.ERROR_CONNECT, WebViewClient.ERROR_TIMEOUT -> when {
        offline -> "El dispositivo no tiene conexión a Internet. Comprueba la red."
        code == WebViewClient.ERROR_HOST_LOOKUP -> "No se encontró el sitio. Revisa la dirección y, si falla en varias páginas, la configuración de DNS o VPN."
        code == WebViewClient.ERROR_TIMEOUT -> "El sitio tardó demasiado en responder. Prueba de nuevo en unos instantes."
        else -> "No se pudo conectar con el sitio. Comprueba tu red e inténtalo de nuevo."
    }
    WebViewClient.ERROR_FAILED_SSL_HANDSHAKE -> "No se pudo establecer una conexión segura con el sitio."
    WebViewClient.ERROR_UNSAFE_RESOURCE -> "La navegación segura ha bloqueado esta dirección."
    else -> "El sitio no está disponible. Puedes volver a intentarlo."
}

private fun failedPageGet(code: Int, method: String) = method == "GET" &&
    (code == WebViewClient.ERROR_CONNECT || code == WebViewClient.ERROR_HOST_LOOKUP ||
        code == WebViewClient.ERROR_TIMEOUT)

private fun recoverablePage(original: String, attempted: String, privateTab: Boolean, sensitive: Boolean) =
    !privateTab && !sensitive && '#' !in original && sameWebDocument(original, attempted) &&
        screenPageAllowed(original) && mediaUrl(original) == null

/** While reopening, only the already stored title and address can survive a
 * browser close. Never save a redirect, a fragment or the loading document. */
internal fun pendingBrowserTab(
    saved: BrowserEntry?, attempted: String, privateTab: Boolean, sensitive: Boolean
): BrowserEntry? = saved?.takeIf {
    '#' !in attempted && rememberedUrl(it.url) == it.url &&
        recoverablePage(it.url, attempted, privateTab, sensitive)
}

/** Keep an existing public tab, including an ordinary query such as a video
 * ID. The failing callback cannot supply a new address or authorize a retry. */
internal fun retainedBrowserTab(
    saved: BrowserEntry?, attempted: String, code: Int, method: String, privateTab: Boolean,
    sensitive: Boolean, redirected: Boolean
): BrowserEntry? = if (redirected || !failedPageGet(code, method)) null
    else pendingBrowserTab(saved, attempted, privateTab, sensitive)

/** Only replay a public, explicitly entered GET. Never resubmit a form,
 * follow a redirect, or retry a query, token, file, private page or auth flow. */
internal fun browserRetryTarget(
    explicit: String?, attempted: String, code: Int, method: String, privateTab: Boolean, sensitive: Boolean
): String? = explicit?.takeIf {
    '?' !in it && failedPageGet(code, method) && recoverablePage(it, attempted, privateTab, sensitive)
}
