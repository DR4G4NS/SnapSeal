package org.snapseal.nativeapp

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.webkit.*
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONArray
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Explicit opt-in. Uses an isolated, ephemeral WebView profile. Logs only a public
 * site name and load status, never cookies, body text, query strings or history.
 */
@RunWith(AndroidJUnit4::class)
class CatalogProbeTest {
    // WebView keeps profiles loaded until this process exits on some providers.
    // Run this test in a fresh instrumentation process after the catalog probe.
    @Test fun cleanProbeProfiles() {
        assumeTrue(WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE))
        val testName = Regex("SnapSealTest[0-9]{13}")
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val store = ProfileStore.getInstance()
            store.allProfileNames.filter(testName::matches).forEach { store.deleteProfile(it) }
            assertTrue(store.allProfileNames.none(testName::matches))
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    @Test fun catalogInWebView() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("sites") == "true")
        assumeTrue(WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE))
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val catalog = JSONArray(InstrumentationRegistry.getInstrumentation().context.assets.open("sites_catalog.json").bufferedReader().use { it.readText() })
        val fixtures = if (args.getString("samplePages") == "true") {
            JSONArray(InstrumentationRegistry.getInstrumentation().context.assets.open(publicMediaAsset())
                .bufferedReader().use { it.readText() }).items().associate { it.text("name") to it.text("url") }
        } else emptyMap()
        val inspectPage = args.getString("inspectPage") == "true"
        val report = File(ctx.cacheDir, when {
            inspectPage -> "onscreen-check.tsv"
            args.getString("international") == "true" -> "international-check.tsv"
            fixtures.isEmpty() -> "site-check.tsv"
            else -> "sample-pages.tsv"
        })
        report.writeText("site\tresult\n")
        val profile = "SnapSealTest" + System.currentTimeMillis()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { it.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
            val international = args.getString("international") == "true"
            val testSites = args.getString("subset").orEmpty().split('|', ',').filter { it.isNotBlank() }
            for (i in 0 until catalog.length()) {
                    val item = catalog.getJSONObject(i)
                    if (item.getString("status") != "direct") continue
                    val title = item.getString("name")
                    if (testSites.isNotEmpty() && title !in testSites) continue
                    if (args.getString("additional") == "true" && title !in fixtures) continue
                    val target = if (international) sites.single { it.name == title }.international ?: continue
                        else fixtures[title] ?: item.getString("url")
                    assertTrue(target.startsWith("https://"))
                    val status = AtomicReference("timeout")
                    val callback = Handler(Looper.getMainLooper())
                    val loaded = CountDownLatch(1)
                    lateinit var page: WebView
                    scenario.onActivity { activity ->
                        page = WebView(activity)
                        WebViewCompat.setProfile(page, profile)
                        page.settings.apply {
                            javaScriptEnabled = true
                            domStorageEnabled = true
                            allowContentAccess = false
                            allowFileAccess = false
                            blockNetworkImage = true
                            mediaPlaybackRequiresUserGesture = true
                            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                        }
                        activity.push(page)
                        page.webViewClient = object : WebViewClient() {
                            var rechecks = 0
                            override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest) =
                                r.url.scheme != "https" || r.url.userInfo != null
                            override fun onReceivedError(v: WebView, r: WebResourceRequest, e: WebResourceError) {
                                if (r.isForMainFrame) {
                                    status.set("network " + e.errorCode)
                                    loaded.countDown()
                                }
                            }
                            override fun onReceivedHttpError(v: WebView, r: WebResourceRequest, e: WebResourceResponse) {
                                if (r.isForMainFrame) {
                                    status.set("HTTP " + e.statusCode)
                                    loaded.countDown()
                                }
                            }
                            override fun onPageFinished(v: WebView, url: String) {
                                if (!url.startsWith("https://") || loaded.count == 0L) return
                                if (rechecks++ == 0) {
                                    callback.postDelayed({ onPageFinished(v, url) }, 900)
                                    return
                                }
                                v.evaluateJavascript("""
                                    (function() {
                                        const s=(document.title+' '+(document.body?.innerText || '').slice(0,250)).toLowerCase();
                                        if (/captcha|verify you are|access denied|just a moment|are you a robot|checking your browser/.test(s)) return "challenge";
                                        if (/sign in|log in|inicia sesión|login/.test(s)) return "login visible";
                                        if ((document.body?.innerText || '').trim().length > 0) return "rendered";
                                        let budget=2400;
                                        function visible(root, depth) {
                                            if (depth>8 || !root) return false;
                                            for (const el of root.querySelectorAll('*')) {
                                                if (--budget < 0) return false;
                                                if (el.shadowRoot && visible(el.shadowRoot,depth+1)) return true;
                                                if (el.matches('video,audio,canvas,[role=button],input,button,a') &&
                                                    el.getBoundingClientRect().width>12 && el.getBoundingClientRect().height>12 &&
                                                    getComputedStyle(el).visibility==='visible') return true;
                                            }
                                            return false;
                                        }
                                        return visible(document.body,0) ? "visual" : "empty";
                                    })()
                                """.trimIndent()) { value ->
                                    val result = value.trim('"')
                                    if (result == "empty" && rechecks < 4 && loaded.count > 0) {
                                        callback.postDelayed({ onPageFinished(v, url) }, 1650)
                                        return@evaluateJavascript
                                    }
                                    if (inspectPage && result in setOf("rendered", "visual") &&
                                        v.url == url && screenPageAllowed(url) && loaded.count > 0) {
                                        v.scanPublicPage(url) { sources ->
                                            val direct = sources.media.count { !it.embedded }
                                            val embedded = sources.media.size - direct
                                            val summary = if (sources.blocked) "blocked" else
                                                "media=$direct,links=$embedded,pictures=${sources.pictures.size}"
                                            status.compareAndSet("timeout", summary)
                                            loaded.countDown()
                                        }
                                        return@evaluateJavascript
                                    }
                                    if (result in setOf("challenge", "login visible", "rendered", "visual", "empty"))
                                        status.compareAndSet("timeout", result)
                                    loaded.countDown()
                                }
                            }
                        }
                        page.loadUrl(target)
                    }
                    loaded.await(18, TimeUnit.SECONDS)
                    loaded.countDown()
                    scenario.onActivity { activity ->
                        callback.removeCallbacksAndMessages(null)
                        activity.pop()
                        page.webViewClient = WebViewClient()
                        page.stopLoading()
                        page.destroy()
                    }
                    report.appendText("$title\t${status.get()}\n")
            }
        }
        assertTrue(report.readLines().size > 1)
    }
}
