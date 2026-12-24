package org.snapseal.nativeapp

import android.webkit.CookieManager
import android.webkit.WebView
import androidx.webkit.Profile
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.net.URI
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

/**
 * Track only transitions, never URLs, form fields or cookie values. Some sites
 * finish authentication with pushState, without another main frame load.
 */
internal class BrowserSession(private val privateTab: Boolean) {
    private var returning = false
    private var onXHome = false

    fun checkpoint(address: String, committed: Boolean): Boolean {
        if (privateTab) return false
        val page = runCatching { URI(address) }.getOrNull() ?: return false
        if (!page.scheme.equals("https", true) || page.host == null || page.userInfo != null) return false
        if (browserAccountPath(page)) {
            returning = true
            onXHome = false
            return false
        }
        if (!committed) return false
        val home = page.xWebHost() && page.rawPath.trimEnd('/') == "/home"
        val save = returning || home && !onXHome
        returning = false
        onXHome = home
        return save
    }

    fun save(view: WebView) {
        if (privateTab) return
        val manager = runCatching {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
                val profile = WebViewCompat.getProfile(view)
                if (profile.name != Profile.DEFAULT_PROFILE_NAME) return
                profile.cookieManager
            } else CookieManager.getInstance()
        }.getOrNull() ?: return
        SessionWrites.request(manager)
    }
}

/**
 * Only WebView owns the session and its expiration policy. Its synchronous
 * flush can perform disk I/O. Keep at most one pending write behind the active
 * one, even if a pause, a tab switch and destruction happen together.
 */
private object SessionWrites {
    private val requests = Channel<CookieManager>(Channel.CONFLATED)
    init {
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            for (manager in requests) {
                try {
                    manager.flush()
                } catch (_: RuntimeException) {
                    // WebView can shut down during teardown. A later save retries.
                }
            }
        }
    }
    fun request(manager: CookieManager) { requests.trySend(manager) }
}
