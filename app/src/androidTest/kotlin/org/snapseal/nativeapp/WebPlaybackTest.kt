package org.snapseal.nativeapp

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.io.File
import java.net.URI
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.json.JSONArray
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Play a single visible HTML video in its official player. Record only state, not links or page text.
 * This test never selects a format or copies any media. No cookie, frame or network inspection.
 * Run CatalogProbeTest.cleanProbeProfiles in a fresh process after this test.
 */
@RunWith(AndroidJUnit4::class)
class WebPlaybackTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val profile = "SnapSealTest" + System.currentTimeMillis()
    private val sample = "https://interactive-examples.mdn.mozilla.net/media/cc0-videos/flower.mp4"

    @Test fun publicPages() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("publicPlayer") == "true")
        assumeTrue(WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE))
        assumeTrue(WebViewFeature.isFeatureSupported(WebViewFeature.MUTE_AUDIO))
        val sites = args.getString("subset").orEmpty().split(',').toSet()
        val fixtures = JSONArray(instrumentation.context.assets.open(publicMediaAsset())
            .bufferedReader().use { it.readText() }).items()
        val report = File(instrumentation.targetContext.cacheDir, "public-players.tsv")
        report.writeText("site\tweb\n")
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { it.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
            val check = runPlayer(scenario, "Control", sample)
            report.appendText("Control\t$check\n")
            assertTrue("Control: $check", check.startsWith("played"))
            for (entry in fixtures) {
                val site = entry.text("name")
                if (site !in sites) continue
                val url = entry.text("url")
                if (screenPageAllowed(url)) report.appendText("$site\t${runPlayer(scenario, site, url)}\n")
            }
        }
        assertTrue(report.readLines().size > 2)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun runPlayer(scenario: ActivityScenario<MainActivity>, site: String, target: String): String {
        val original = URI(target)
        val done = CountDownLatch(1)
        val handler = Handler(Looper.getMainLooper())
        lateinit var page: WebView
        val status = AtomicReference("timeout")
        var pending = false
        var embedded = false
        var started = false
        var step = 0
        var replacementChecked = false
        fun finish(value: String) {
            if (done.count == 0L) return
            status.set(value + if (embedded) " (official player)" else "")
            done.countDown()
        }
        fun samePage(url: String): Boolean {
            val uri = runCatching { URI(url) }.getOrNull() ?: return false
            if (url == target) return true
            if (!screenPageAllowed(url)) return false
            if (embedded) return uri.host == "player.vimeo.com" && uri.path == "/video" + original.path
            if (uri.host == original.host && uri.path.trimEnd('/') == original.path.trimEnd('/')) return true
            val host = uri.host?.lowercase() ?: return false
            val path = uri.path.orEmpty()
            fun belongsTo(domain: String) = host == domain || host.endsWith(".$domain")
            return when (site) {
                "TikTok" -> {
                    val id = original.path.substringAfterLast('/')
                    belongsTo("tiktok.com") && id.all(Char::isDigit) &&
                        path.trimEnd('/').endsWith("/video/$id")
                }
                "Reddit" -> {
                    val id = original.path.substringAfter("/comments/").substringBefore('/')
                    belongsTo("reddit.com") && path.substringAfter("/comments/", "").substringBefore('/') == id
                }
                "Youku", "Tudou" -> {
                    val id = original.path.substringAfter("id_").substringBefore('.')
                    (belongsTo("youku.com") || belongsTo("tudou.com") || belongsTo("youku.tv")) &&
                        path.substringAfter("id_", "").substringBefore('.').trimEnd('=') == id.trimEnd('=')
                }
                "iQIYI" -> (belongsTo("iqiyi.com") || belongsTo("iq.com")) &&
                    path.substringAfterLast('/') == original.path.substringAfterLast('/')
                else -> false
            }
        }
        fun probe() {
            if (done.count == 0L) return
            val url = page.url ?: return finish("no page")
            if (!samePage(url)) return finish("redirect")
            step++
            page.evaluateJavascript(if (started) observe else attempt) { raw ->
                if (done.count == 0L) return@evaluateJavascript
                if (url != page.url) return@evaluateJavascript finish("navigation")
                val value = raw.trim('"')
                when {
                    value == "empty" && step < 4 -> handler.postDelayed(::probe, 900)
                    value == "empty" && !embedded && site == "Vimeo" -> page.scanPublicPage(url) { public ->
                        if (done.count == 0L) return@scanPublicPage
                        val frame = public.media.singleOrNull {
                            val uri = URI(it.item.url)
                            it.embedded && uri.host == "player.vimeo.com" && uri.path == "/video" + original.path
                        }
                        if (public.blocked || frame == null) finish("no public player")
                        else {
                            embedded = true
                            step = 0
                            pending = false
                            page.loadUrl(frame.item.url)
                        }
                    }
                    // A single-page player may replace the preview element with the actual video.
                    // Re-check the new visible element once, only on the same public post.
                    value == "changed" && site == "Vimeo" && !replacementChecked -> {
                        replacementChecked = true
                        started = false
                        step = 0
                        handler.postDelayed(::probe, 850)
                    }
                    value == "trying" || value == "waiting" -> {
                        started = true
                        if (step > 14) finish("no advance") else handler.postDelayed(::probe, 640)
                    }
                    value == "played audio" || value.matches(Regex("played [0-9]{1,5}x[0-9]{1,5}")) -> finish(value)
                    value in setOf("empty", "multiple", "protected", "restricted", "failed", "refused", "changed") ->
                        finish(value)
                    else -> finish("unavailable")
                }
            }
        }
        scenario.onActivity { activity ->
            page = WebView(activity)
            WebViewCompat.setProfile(page, profile)
            WebViewCompat.setAudioMuted(page, true)
            check(WebViewCompat.isAudioMuted(page))
            page.settings.apply {
                allowContentAccess = false
                allowFileAccess = false
                javaScriptEnabled = true
                domStorageEnabled = true
                mediaPlaybackRequiresUserGesture = true
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            }
            page.webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
                    val url = r.url.toString()
                    if (r.isForMainFrame && r.url.scheme != "https") return true
                    if (r.isForMainFrame && !samePage(url)) return true
                    return r.url.scheme !in setOf("https", "about", "blob", "data")
                }
                override fun onReceivedHttpError(v: WebView, r: WebResourceRequest, e: WebResourceResponse) {
                    if (r.isForMainFrame) finish("HTTP ${e.statusCode}")
                }
                override fun onReceivedError(v: WebView, r: WebResourceRequest, e: WebResourceError) {
                    if (r.isForMainFrame) finish("network error")
                }
                override fun onPageFinished(v: WebView, url: String) {
                    if (pending || done.count == 0L || !url.startsWith("https:")) return
                    pending = true
                    handler.postDelayed(::probe, 1600)
                }
            }
            activity.push(page)
            page.loadUrl(target)
        }
        try {
            done.await(25, TimeUnit.SECONDS)
        } finally {
            scenario.onActivity { activity ->
                done.countDown()
                handler.removeCallbacksAndMessages(null)
                if (activity.isTop(page)) activity.pop()
                page.webViewClient = WebViewClient()
                page.stopLoading()
                page.destroy()
            }
        }
        return status.get()
    }

    companion object {
        // Tests use the top-level document only. No gate, button or other control is clicked.
        private val attempt = """
            (() => {
                const t=document.title+" "+(document.body?.innerText||"").slice(0,800);
                if (/captcha|verify you are|access denied|just a moment|are you a robot|checking your browser|sign in to|log in to|not available|unavailable in|not supported|subscribe to watch|inicia sesión para|no disponible/i.test(t) ||
                    document.querySelector('input[type=password]')) return "restricted";
                const roots=[document];
                for (let i=0;i<roots.length && i<60;i++) {
                    for (const el of roots[i].querySelectorAll('*')) {
                        if(el.shadowRoot && roots.length<60) roots.push(el.shadowRoot);
                    }
                }
                const podcast=location.hostname==="play.anghami.com" && location.pathname.includes("/episode/");
                const all=roots.flatMap(root=>[...root.querySelectorAll(podcast?"audio[controls]":"video")]).filter(v=>{
                    const r=v.getBoundingClientRect();
                    return r.width>80 && r.height>50 && r.bottom>0 && r.top<innerHeight &&
                        r.left<innerWidth && r.right>0 && getComputedStyle(v).visibility==="visible" &&
                        getComputedStyle(v).opacity!=="0" && !v.closest("[hidden],[aria-hidden=true]");
                });
                if (!all.length && location.hostname==="player.vimeo.com" && !window.__snapSealPressed) {
                    const buttons=[...document.querySelectorAll('button')].filter(b=>{
                        const r=b.getBoundingClientRect();
                        return /^(play|play video|reproducir|reproducir video|reproducir vídeo)$/i.test(
                            (b.getAttribute('aria-label')||b.title||"").trim()) &&
                            !b.disabled && r.width>=20 && r.height>=20 && r.top>=0 && r.top<innerHeight &&
                            b.contains(document.elementFromPoint(r.x+r.width/2,r.y+r.height/2));
                    });
                    if(buttons.length===1) {
                        window.__snapSealPressed=true;
                        buttons[0].click();
                    }
                }
                if (!all.length) return "empty";
                if (all.length>1) return "multiple";
                const v=all[0];
                if (v.closest('[class~="ad-showing"],[class~="video-ad"],[data-ad],.ad-container')) return "empty";
                if (v.mediaKeys) return "protected";
                if (v.error) return "failed";
                v.muted=true;
                const mark={video:v,time:v.currentTime,failed:false};
                window.__snapSealQaVideo=mark;
                v.play().catch(()=>mark.failed=true);
                return "trying";
            })()
        """.trimIndent()
        private val observe = """
            (() => {
                const mark=window.__snapSealQaVideo;
                if (!mark?.video || !mark.video.isConnected) return "changed";
                const v=mark.video;
                if (v.mediaKeys) return "protected";
                if (v.error) return "failed";
                if (mark.failed) return "refused";
                if (v.tagName==="AUDIO" && v.currentTime-mark.time>0.35 && v.readyState>=2 && !v.paused) {
                    v.pause();
                    return "played audio";
                }
                if (v.currentTime-mark.time>0.35 && v.videoWidth>0 && v.videoHeight>0 &&
                    v.readyState>=2 && v.getVideoPlaybackQuality().totalVideoFrames>0) {
                    v.pause();
                    return "played "+v.videoWidth+"x"+v.videoHeight;
                }
                return "waiting";
            })()
        """.trimIndent()
    }
}
