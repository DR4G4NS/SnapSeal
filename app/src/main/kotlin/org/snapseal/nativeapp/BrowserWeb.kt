package org.snapseal.nativeapp

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.view.View
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient

/** Browser popups are not allowed to create or retain a child WebView. Use the actual
 * anchor (including links around images), never the displayed image as the destination. */
internal fun WebView.focusedBrowserLink(onLink: (String?) -> Unit) {
    val hit = hitTestResult
    val anchor = hit.extra?.takeIf { hit.type == WebView.HitTestResult.SRC_ANCHOR_TYPE }
    val target = Handler(Looper.getMainLooper()) { message ->
        val url = message.data.getString("url")?.takeIf { it.isNotBlank() }
        onLink(url ?: anchor)
        true
    }
    requestFocusNodeHref(target.obtainMessage())
}

internal fun browserWindowLink(page: String, candidate: String?): String? =
    screenAsset(candidate)?.takeIf { screenPageAllowed(page) && it != page }

internal fun MainActivity.confirmBrowserWindow(link: String, hidden: Boolean, accept: () -> Unit) {
    val url = screenAsset(link) ?: return
    val parsed = java.net.URI(url)
    sheet(column().apply {
        put(uiLabel(if (hidden) "¿Abrir el enlace en otra pestaña de incógnito?"
            else "¿Abrir el enlace en otra pestaña?", 18, ink, true, 4),
            left = 16, right = 16, top = 8, bottom = 12)
        put(label("https://" + parsed.rawAuthority, 16, ink, true, 14).apply {
            textDirection = View.TEXT_DIRECTION_LTR
        }, left = 16, right = 16, bottom = 6)
        put(label(parsed.rawPath.orEmpty(), 14, soft, lines = 3).apply {
            textDirection = View.TEXT_DIRECTION_LTR
        }, left = 16, right = 16, bottom = 8)
    }, row().apply {
        put(pill("Cancelar", false) { pop() }, 0, full, 1f, right = 6)
        put(pill("Abrir") { pop(); accept() }, 0, full, 1f, left = 6)
    })
}

internal fun WebView.desktopMode(desktop: Boolean) {
    val normal = WebSettings.getDefaultUserAgent(context)
    settings.userAgentString = if (desktop)
        normal.replace(Regex("""\(Linux; Android [^)]*\)"""), "(X11; Linux x86_64)").replace(" Mobile ", " ")
    else normal
    settings.useWideViewPort = true
    settings.loadWithOverviewMode = desktop
    setInitialScale(0)
}

@SuppressLint("SetJavaScriptEnabled")
internal fun BrowserWindow.installClient(view: WebView, desktop: Boolean) {
    view.contentDescription = activity.uiText("Navegador web")
    view.isSaveEnabled = false
    view.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        view.importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
    }
    view.settings.apply {
        javaScriptEnabled = true
        javaScriptCanOpenWindowsAutomatically = false
        domStorageEnabled = true
        allowFileAccess = false
        allowContentAccess = false
        mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        mediaPlaybackRequiresUserGesture = true
        safeBrowsingEnabled = true
        setGeolocationEnabled(false)
        builtInZoomControls = true
        displayZoomControls = false
        setSupportMultipleWindows(true)
        if (active.privateTab) cacheMode = WebSettings.LOAD_NO_CACHE
    }
    view.desktopMode(desktop)
    CookieManager.getInstance().setAcceptThirdPartyCookies(view, false)
    installMediaSignals(view)
    view.webViewClient = object : WebViewClient() {
        private var loading = false
        private var latest: String? = null

        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val target = request.url
            if (!request.isForMainFrame) return target.scheme !in setOf("https", "about", "blob", "data")
            val block = webUrl(target.toString()) == null
            if (!block && request.hasGesture() && !request.isRedirect && request.method == "GET")
                rememberFileLink(view, target.toString())
            if (block && request.hasGesture() && isCurrent())
                activity.message("Solo se abren enlaces web HTTPS.")
            return block
        }

        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
            if (view !== web) return
            val target = webUrl(url)
            if (target == null) {
                view.stopLoading()
                showError("La dirección no es compatible.")
                return
            }
            loading = true
            latest = target
            changed(target, null, false)
            navigation.started(target)
            progress(1)
        }

        override fun onPageCommitVisible(view: WebView, url: String) {
            if (view !== web || view.url != url || !navigation.accepts(url)) return
            navigation.hideHint()
            // A usable post may already be visible while a subresource delays
            // onPageFinished, or a history change may supersede that callback.
            if (observedSite(url)) view.evaluateJavascript(watchPlayerChanges(url), null)
            if (active.session.checkpoint(url, committed = true)) active.session.save(view)
            committed(view, url)
            contentUpdated(view)
        }

        override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
            if (view !== web || latest == url || url == null || !navigation.accepts(url)) return
            val target = webUrl(url) ?: return
            if (loading && (!observedSite(target) || view.url != target)) return
            // Single-page applications often navigate through pushState rather than a full reload.
            latest = target
            changed(target, view.title, true)
        }

        override fun onPageFinished(view: WebView, url: String) {
            if (view !== web || view.url != url || webUrl(url) == null || !navigation.accepts(url)) return
            navigation.hideHint()
            loading = false
            latest = url
            if (observedSite(url)) view.evaluateJavascript(watchPlayerChanges(url), null)
            changed(url, view.title, true)
            progress(100)
        }

        override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, error: WebResourceResponse) {
            // Keep the site's own error or sign-in screen. Do not submit it to the extractor.
            if (view === web && request.isForMainFrame && error.statusCode >= 400 &&
                sameWebDocument(active.entry.url, request.url.toString())) restrictPage()
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (view !== web || !request.isForMainFrame) return
            val requested = request.url.toString()
            if (!sameWebDocument(active.entry.url, requested)) return
            loading = false
            navigation.error(view, requested, request.method, error.errorCode, request.isRedirect)
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            rendererGone(view)
            return true
        }
    }
    view.webChromeClient = object : WebChromeClient() {
        override fun onProgressChanged(view: WebView, newProgress: Int) {
            if (view === web) {
                progress(newProgress)
                if (newProgress == 100) contentUpdated(view)
            }
        }
        override fun onReceivedTitle(view: WebView, title: String?) {
            contentUpdated(view)
        }
        override fun onPermissionRequest(request: PermissionRequest) { request.deny() }
        override fun onGeolocationPermissionsShowPrompt(origin: String, callback: GeolocationPermissions.Callback) {
            callback.invoke(origin, false, false)
        }
        override fun onShowFileChooser(webView: WebView, filePathCallback: ValueCallback<Array<Uri>>,
                                       fileChooserParams: FileChooserParams): Boolean {
            chooseAttachments(webView, fileChooserParams, filePathCallback::onReceiveValue)
            return true
        }
        override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean,
                                    resultMsg: Message): Boolean {
            // Deny the child renderer. The user can approve a resolved public hyperlink instead.
            requestWindow(view, isUserGesture, isDialog)
            return false
        }
        override fun onShowCustomView(custom: View, callback: CustomViewCallback) {
            if (view === web) showVideo(custom, callback) else callback.onCustomViewHidden()
        }
        override fun onHideCustomView() { if (view === web) hideVideo() }
        override fun onConsoleMessage(consoleMessage: ConsoleMessage) = true
    }
    view.setDownloadListener { target, _, _, type, _ -> offerFile(view, target, type) }
    view.setOnLongClickListener {
        if (!canOfferContent(view)) return@setOnLongClickListener false
        val hit = view.hitTestResult
        when (hit.type) {
            WebView.HitTestResult.IMAGE_TYPE, WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE -> {
                val target = photoUrl(screenAsset(hit.extra), displayed = true) ?: return@setOnLongClickListener false
                picture(target)
                true
            }
            WebView.HitTestResult.SRC_ANCHOR_TYPE -> {
                val target = screenAsset(hit.extra) ?: return@setOnLongClickListener false
                linkMenu(target)
                true
            }
            else -> false
        }
    }
}
