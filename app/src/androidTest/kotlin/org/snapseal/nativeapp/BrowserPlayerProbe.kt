package org.snapseal.nativeapp

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.test.platform.app.InstrumentationRegistry
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.net.URI
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assume.assumeTrue

/** Confirm what can be played by the *visible* browser controls, with an empty profile.
 * Never follow a recommendation, access a subframe's DOM, save a link or export a session.
 * Run CatalogProbeTest.cleanProbeProfiles in a fresh process afterwards.
 */
internal class BrowserPlayerProbe {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private fun String.removePrefixIfCreator() = replaceFirst(Regex("^/@[a-zA-Z0-9_.-]{1,64}/"), "/")
    private val profile = "SnapSealTest" + System.currentTimeMillis()

    data class Candidate(val kind: String, val item: Clip? = null)

    @SuppressLint("SetJavaScriptEnabled")
    fun find(activity: MainActivity, fixture: Clip): Candidate {
        assumeTrue(WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE))
        require(fixture.title in setOf("Vimeo", "Snapchat", "Funny or Die") && screenPageAllowed(fixture.url))
        val done = CountDownLatch(1)
        val main = Handler(Looper.getMainLooper())
        lateinit var view: WebView
        var result = Candidate("timeout")
        var closed = false
        fun finish(candidate: Candidate) {
            if (!closed && done.count > 0) {
                result = candidate
                done.countDown()
            }
        }
        fun scan() {
            if (closed || done.count == 0L) return
            val current = view.url ?: return finish(Candidate("empty"))
            val expected = URI(fixture.url)
            val actual = runCatching { URI(current) }.getOrNull()
            if (!screenPageAllowed(current) || expected.host != actual?.host) return finish(Candidate("redirect"))
            val original = expected.path.trimEnd('/')
            val destination = actual.path.trimEnd('/')
            // Spotlights can be canonicalized to /@creator/spotlight/{same post ID}.
            val sameSpotlight = fixture.title == "Snapchat" && original.startsWith("/spotlight/") &&
                destination.removePrefixIfCreator() == original
            if (!sameSpotlight && original != destination) return finish(Candidate("different post"))
            view.scanPublicPage(current) { found ->
                if (found.blocked) return@scanPublicPage finish(Candidate("blocked"))
                val direct = found.media.filter { !it.embedded && !it.audio }
                val videoId = expected.path.substringAfterLast('/')
                val frame = found.media.singleOrNull {
                    val uri = URI(it.item.url)
                    it.embedded && when (fixture.title) {
                        "Vimeo" -> uri.host == "player.vimeo.com" && uri.path == "/video/$videoId"
                        "Funny or Die" -> original.endsWith("/tell-me-when-a-comedic-short") &&
                            uri.host == "www.youtube.com" && uri.path == "/embed/i_P4tFRHfpM"
                        else -> false
                    }
                }
                val player = if (fixture.title == "Funny or Die") null else direct.singleOrNull()
                when {
                    player != null -> finish(Candidate("visible source", player.item))
                    frame != null -> finish(Candidate("embedded player", frame.item))
                    else -> finish(Candidate("no unambiguous video"))
                }
            }
        }
        instrumentation.runOnMainSync {
            view = WebView(activity)
            WebViewCompat.setProfile(view, profile)
            view.settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                allowContentAccess = false
                allowFileAccess = false
                blockNetworkImage = true
                mediaPlaybackRequiresUserGesture = true
                mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
            }
            view.webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(v: WebView, req: WebResourceRequest): Boolean =
                    webUrl(req.url.toString()) == null

                override fun onReceivedHttpError(v: WebView, req: WebResourceRequest, response: WebResourceResponse) {
                    if (req.isForMainFrame) finish(Candidate("HTTP ${response.statusCode}"))
                }

                override fun onReceivedError(v: WebView, req: WebResourceRequest, error: WebResourceError) {
                    if (req.isForMainFrame) finish(Candidate("network error"))
                }

                override fun onPageFinished(v: WebView, url: String) {
                    if (!closed && url.startsWith("https://")) main.postDelayed(::scan, 1400)
                }
            }
            activity.push(view)
            view.loadUrl(fixture.url)
        }
        try {
            done.await(24, TimeUnit.SECONDS)
        } finally {
            instrumentation.runOnMainSync {
                closed = true
                main.removeCallbacksAndMessages(null)
                if (activity.isTop(view)) activity.pop()
                view.webViewClient = WebViewClient()
                view.stopLoading()
                view.destroy()
            }
        }
        return result
    }
}
