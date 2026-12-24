package org.snapseal.nativeapp

import android.annotation.SuppressLint
import android.os.SystemClock
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Opt-in public regression, independent of the default WebView profile.
 * The output consists of status codes, timings and counts only. */
@RunWith(AndroidJUnit4::class)
class XPublicBrowserTest {
    @SuppressLint("SetJavaScriptEnabled")
    @Test fun publicStatusInAnIsolatedWebView() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("xBrowser") == "public")
        val inst = InstrumentationRegistry.getInstrumentation()
        val ctx = inst.targetContext
        assumeTrue(ctx.publicFixtureWifi() && PrivateProfile.supported())
        val fixture = JSONArray(inst.context.assets.open("public_media.json").bufferedReader().use { it.readText() })
            .items().single { it.text("name") == "X" }.text("url")
        val nasa = InstrumentationRegistry.getArguments().getString("xSample") == "nasa"
        val url = if (nasa) "https://x.com/NASA/status/1902118174591521056" else fixture
        val post = checkNotNull(xPermalink(url))
        require(nasa || post.author == "SpaceX" && post.id == "2077785645645209727")
        val out = File(ctx.cacheDir, "x-browser.tsv")
        out.writeText("ms\tstatus\tplayers\tmedia\tpublic_files\tpictures\tcommitted\tprogress\n")
        val args = InstrumentationRegistry.getArguments()
        val inspect = args.getString("xInspect") == "true"
        val compat = args.getString("xCompat") == "true"
        val full = nasa && !compat && args.getString("xFull") == "true"
        var inspected = false
        val status = AtomicInteger(0)
        val committed = java.util.concurrent.atomic.AtomicBoolean()
        ActivityScenario.launch(MainActivity::class.java).use { screen ->
            lateinit var view: WebView
            val profile = PrivateProfile()
            screen.onActivity { a ->
                view = WebView(a)
                check(profile.attach(view))
                view.settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    mediaPlaybackRequiresUserGesture = true
                    allowContentAccess = false
                    allowFileAccess = false
                    setGeolocationEnabled(false)
                }
                view.webViewClient = object : WebViewClient() {
                    override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                        committed.set(false)
                    }
                    override fun onPageCommitVisible(view: WebView, url: String) {
                        if (post.samePost(xPermalink(url)) && view.url == url) committed.set(true)
                    }
                    override fun onPageFinished(view: WebView, url: String) {
                        if (post.samePost(xPermalink(url)) && view.url == url) committed.set(true)
                    }
                    override fun onReceivedError(view: WebView, request: WebResourceRequest,
                                                 error: android.webkit.WebResourceError) {
                        if (request.isForMainFrame) status.compareAndSet(0, -4)
                    }
                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                        if (!request.isForMainFrame) return false
                        if (post.samePost(xPermalink(request.url.toString()))) return false
                        status.set(-2)
                        return true
                    }
                    override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, error: WebResourceResponse) {
                        if (request.isForMainFrame) status.set(error.statusCode)
                    }
                }
                a.push(view, dispose = {
                    view.stopLoading()
                    view.destroy()
                    profile.release()
                })
                view.loadUrl(url)
            }
            val start = SystemClock.elapsedRealtime()
            for (delay in listOf(700L, 1800L, 3800L, 7000L, 13000L)) {
                SystemClock.sleep((start + delay - SystemClock.elapsedRealtime()).coerceAtLeast(0))
                val done = CountDownLatch(1)
                var players = -1
                var committedFrame = false
                var progress = 0
                var selected = BrowserSources()
                screen.onActivity {
                    val target = view.url
                    committedFrame = committed.get()
                    progress = view.progress
                    if (!committedFrame || status.get() != 0 || target == null || !post.samePost(xPermalink(target))) {
                        done.countDown()
                        return@onActivity
                    }
                    view.evaluateJavascript("document.querySelectorAll('video').length") { count ->
                        players = count?.toIntOrNull() ?: -1
                        view.scanPublicPage(target) { sources ->
                            if (sources.blocked) status.set(-3)
                            selected = sources
                            done.countDown()
                        }
                    }
                }
                assertTrue(done.await(7, TimeUnit.SECONDS))
                assertTrue(selected.media.all { post.samePost(it.xVideo?.post) })
                val files = selected.media.sumOf { it.xVideo?.sources?.size ?: 0 }
                val row = listOf(SystemClock.elapsedRealtime() - start, status.get(), players,
                    selected.media.size, files, selected.pictures.size, if (committedFrame) 1 else 0, progress)
                out.appendText(row.joinToString("\t") + "\n")
                val ready = files > 0
                if (inspect && (ready || compat && delay == 13000L && selected.media.isNotEmpty())) {
                    val visible = checkNotNull(selected.media.singleOrNull()?.xVideo)
                    assertTrue(post.samePost(visible.post))
                    assertTrue(ctx.publicFixtureWifi() && ctx.app.queue.items.value.none { it.downloading })
                    val report = File(ctx.cacheDir, "x-inspection.tsv")
                    report.writeText("source_count\tresolve_ms\tvideo_choices\taudio_choices\tnative\tplayer_seconds\tresolved_seconds\tresult\tkind\tsignature\tbytes\n")
                    val engine = Engine(ctx, nativeOnly = !compat)
                    if (!compat) assertFalse(engine.compatibility)
                    val begin = SystemClock.elapsedRealtime()
                    runBlocking {
                        withTimeoutOrNull(if (full) 130_000L else 45_000L) {
                            val result = engine.inspectVisibleVideo(visible)
                            val elapsed = SystemClock.elapsedRealtime() - begin
                            val native = result.clip.pageSource.startsWith("native-")
                            if (!compat || files > 0) assertTrue(native)
                            assertTrue(post.samePost(xPermalink(result.clip.url)))
                            assertTrue(result.formats.any { !it.audio })
                            val n = result.formats.count { it.audio }
                            report.appendText("$files\t$elapsed\t${result.formats.size - n}\t$n\t$native\t" +
                                "${visible.clip.seconds}\t${result.clip.seconds}\t")
                            if (visible.clip.seconds > 0 && result.clip.seconds > 0)
                                assertTrue(kotlin.math.abs(visible.clip.seconds - result.clip.seconds) <= 2)
                            if (full) {
                                ctx.verifyXFile(engine, visible.post, result, args.getString("xPause") == "true")
                                report.appendText("file\tvideo\tmp4\t" + File(ctx.cacheDir, "x-file.tsv")
                                    .readLines().single { it.startsWith("bytes\t") }.substringAfter('\t') + "\n")
                                inspected = true
                                return@withTimeoutOrNull true
                            }
                            val probe = SampleBytes(ctx, engine).probe(visible.post.url, result)
                            report.appendText("$probe\n")
                            val values = probe.split('\t')
                            assertTrue(values.size == 4 && values[2] in listOf("mp4", "ts") &&
                                values.last().toLong() >= 16_384L)
                            inspected = true
                            true
                        } ?: fail("Se agotó el tiempo de la muestra pública.")
                    }
                }
                if (ready || status.get() != 0) break
            }
        }
        assertTrue(out.readLines().size in 2..6)
        if (inspect) {
            assertEquals("La publicación no está disponible.", 0, status.get())
            assertTrue("No se detectó el vídeo de la muestra.", inspected)
        }
    }
}
