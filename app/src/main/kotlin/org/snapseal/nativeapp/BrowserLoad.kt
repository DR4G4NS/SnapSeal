package org.snapseal.nativeapp

import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope

/** A loading hint must never hide a rendered page. An unvalidated default
 * route (for example a VPN) is not in itself a reason to block WebView. */
internal class BrowserLoad(
    private val owner: BrowserWindow, private val host: FrameLayout, private val network: BrowserNetwork
) {
    private val activity = owner.activity
    private var explicit: String? = null
    private var awaitingStart: String? = null
    private var retryNote: View? = null
    private val recovery = NetworkRecovery(
        activity.lifecycleScope, network::state, network::signals,
        changed = ::updateRetry
    )

    private val hint = Runnable {
        if (!owner.isCurrent() || owner.web == null || host.findViewWithTag<View>("web-error") != null)
            return@Runnable
        val text = when {
            network.offline() -> "El dispositivo no tiene conexión a Internet. Comprueba la red."
            network.state() == NetworkReadiness.OFFLINE -> "Android aún no ha verificado la conexión. Seguimos intentando abrir la página."
            else -> "Cargando la página…"
        }
        val label = activity.uiLabel(text, 14, activity.soft, lines = 4).apply {
            tag = "web-wait"
            gravity = Gravity.CENTER
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            background = activity.shape(activity.surface, 16)
            pad(16, 12)
        }
        host.place(label, wrap, wrap, Gravity.CENTER, 24, 8)
    }

    fun navigate(url: String, allowRetry: Boolean) {
        cancel()
        recovery.reset()
        awaitingStart = url
        explicit = url.takeIf { allowRetry }
        host.postDelayed(hint, HINT_MS)
    }

    // Between loadUrl(B) and onPageStarted(B), WebView can still finish A.
    fun accepts(url: String): Boolean = awaitingStart?.let { sameWebDocument(it, url) } ?: true

    fun started(url: String) {
        val keep = explicit?.takeIf { sameWebDocument(it, url) }
        cancel()
        explicit = keep
        host.postDelayed(hint, HINT_MS)
    }

    private fun updateRetry() {
        retryNote?.isVisible = recovery.waiting
    }

    fun cancel() {
        recovery.cancel()
        retryNote = null
        explicit = null
        awaitingStart = null
        hideHint()
    }

    fun hideHint() {
        host.removeCallbacks(hint)
        host.findViewWithTag<View>("web-wait")?.let(host::removeView)
    }

    fun error(view: WebView, url: String, method: String, code: Int, redirected: Boolean) {
        if (view !== owner.web || !sameWebDocument(owner.active.entry.url, url)) return
        val tab = owner.active
        val direct = browserRetryTarget(explicit, url, code, method, tab.privateTab, tab.sensitiveForm)
        val saved = retainedBrowserTab(tab.reopening, url, code, method, tab.privateTab, tab.sensitiveForm, redirected)
        owner.showError(browserError(code, network.offline()))
        if (saved != null) {
            // A transient connection error should not discard the tab the
            // user was reopening, even if the single retry also fails.
            tab.entry = saved.copy(desktop = tab.entry.desktop)
            tab.reopening = tab.entry
            tab.restoreAddress = true
        }
        if (direct == null || redirected) return
        val overlay = host.findViewWithTag<ViewGroup>("web-error") ?: return
        val content = overlay.findViewWithTag<ViewGroup>("web-error-content") ?: return
        val allowed = {
            owner.isCurrent() && owner.active === tab && owner.web === view &&
                !tab.sensitiveForm && sameWebDocument(tab.entry.url, url) && overlay.parent === host &&
                activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        }
        if (!recovery.schedule(allowed) { owner.navigate(direct, allowRetry = false) }) return
        // The route could already be back by the time registration returns.
        if (!recovery.waiting || overlay.parent !== host) return
        val note = activity.column().apply {
            gravity = Gravity.CENTER
            put(activity.uiLabel("Se volverá a intentar al recuperar una red sin límite de datos.", 13, activity.soft, lines = 6).apply {
                gravity = Gravity.CENTER
                pad(24, 8)
            })
            put(activity.pill("Cancelar reintento", primary = false) { cancel() }, wrap, 48)
        }
        content.addView(note, ViewGroup.LayoutParams(full, wrap))
        retryNote = note
    }

    private companion object {
        const val HINT_MS = 1_200L
    }
}
