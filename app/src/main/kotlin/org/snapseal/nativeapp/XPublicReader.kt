package org.snapseal.nativeapp

import android.annotation.SuppressLint
import android.content.Context
import android.os.SystemClock
import android.view.View
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import java.io.ByteArrayInputStream
import java.net.URI
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** A notification only shortens a wait. It never authenticates a post or
 * supplies a URL. The main frame and every attachment are rechecked below.
 * Bound event storms while keeping quiet pages on a low polling rate. */
internal class XPlayerSignal {
    private val changes = kotlinx.coroutines.flow.MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    fun changed() { changes.tryEmit(Unit) }

    suspend fun await(waitMs: Long, minimumMs: Long) {
        val started = System.nanoTime()
        withTimeoutOrNull(waitMs) { changes.first() }
        val remaining = minimumMs - (System.nanoTime() - started) / 1_000_000
        if (remaining > 0) delay(remaining)
    }
}

internal fun xNextCheck(attempt: Int, confirming: Boolean): Long = when {
    confirming -> 120L
    attempt == 0 -> 80L
    attempt == 1 -> 150L
    attempt == 2 -> 240L
    attempt == 3 -> 320L
    else -> 440L
}

/** Wait until the same numbered players and media are present twice. Rerendering
 * or replacing just one attachment restarts the observation. */
internal class XStableSelection(private val post: SocialPost) {
    private var previous: List<Pair<Int, String>>? = null
    private var previousReplay: XReplay? = null
    val confirming get() = previous != null

    /** A /video/1 URL can become the unnumbered status before any player
     * mounts. A stable, single attachment in that same public article is
     * unambiguous. Never infer the order of an album, a feed or a mixed post. */
    fun fromPage(data: BrowserSources): XVisiblePost? {
        val exact = XVisiblePost.from(post, data)
        if (exact != null || post.slot != 1 || post.photo || post != xPermalink(post.url) ||
            data.blocked || data.pictures.isNotEmpty()) return accept(exact)
        val page = xPermalink(data.renderedPage)
        val video = data.media.singleOrNull()?.xVideo
        if (page == null || page.photo || page.slot != 0 || !post.samePost(page) ||
            video == null || !video.soleAttachment || video.post.slot != 0 || video.post.photo ||
            !post.samePost(video.post) || video.sources.isEmpty()) return accept(null)
        val chosen = XVisibleVideo(post, video.clip.copy(url = post.url, itemIndex = 1),
            video.sources, video.replay)
        return accept(XVisiblePost.single(chosen), confirm = true)
    }

    fun accept(value: XVisiblePost?, confirm: Boolean = false): XVisiblePost? {
        if (value == null || !post.samePost(value.post) || value.videos.any { it.sources.isEmpty() }) {
            previous = null
            previousReplay = null
            return null
        }
        if (!confirm && (post.slot != 0 || !value.numbered)) return value
        val keys = value.videos.map { it.post.slot to it.sources.first().key }
        val replay = value.videos.singleOrNull()?.replay
        val stable = keys == previous && (replay?.samePlayer(previousReplay) ?: (previousReplay == null))
        previous = keys
        previousReplay = replay
        return value.takeIf { stable }
    }
}

internal class XPageTimeout : java.io.IOException()

/** Re-resolve a user-selected permalink after the short-lived offer has expired,
 * or when the user shares a public X link from another app. No access to an
 * existing tab or the default profile. No playback, controls, popups or downloads.
 * Work stops immediately on an access barrier or cross-post navigation. */
internal object XPublicReader {
    private val mutex = Mutex()
    private val origins = setOf("x.com", "twitter.com", "twimg.com", "pscp.tv")
    private val deniedRoutes = Regex("""(?:^|/)(?:login|logout|challenge|captcha|signup|oauth|account|messages)(?:/|$)""",
        RegexOption.IGNORE_CASE)

    internal fun allowed(address: String, main: Boolean, post: SocialPost): Boolean {
        if (main) {
            val candidate = xPermalink(address) ?: return false
            return post.samePost(candidate) && !candidate.photo
        }
        if (!address.startsWith("https://") || address.length !in 12..8192) return false
        val uri = runCatching { URI(address) }.getOrNull() ?: return false
        val host = uri.host?.lowercase() ?: return false
        if (uri.userInfo != null || uri.port !in setOf(-1,443) ||
            origins.none { host == it || host.endsWith(".$it") }) return false
        if (deniedRoutes.containsMatchIn(uri.path)) return false
        // The reader uses only page metadata and the player's playlist name.
        // Do not prefetch media fragments from this or adjacent posts.
        return !uri.path.substringAfterLast('.').lowercase().let {
            it in setOf("mp4", "m4v", "mp3", "ts", "m4s", "aac", "webm", "cmfa", "cmfv")
        }
    }

    private class Client(val post: SocialPost) : WebViewClient() {
        var failed = false
        var denied = false
        var gone = false
        val signal = XPlayerSignal()
        override fun onPageCommitVisible(view: WebView, url: String) = signal.changed()
        override fun onPageFinished(view: WebView, url: String) = signal.changed()
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val block = !allowed(request.url.toString(), request.isForMainFrame, post)
            if (block && request.isForMainFrame) denied = true
            return block
        }
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
            if (allowed(request.url.toString(), request.isForMainFrame, post)) return null
            return WebResourceResponse("text/plain", "utf-8", 204, "No Content",
                emptyMap(), ByteArrayInputStream(ByteArray(0)))
        }
        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (request.isForMainFrame) failed = true
        }
        override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, error: WebResourceResponse) {
            if (request.isForMainFrame) {
                failed = true
                if (error.statusCode in setOf(401, 403, 429, 451)) denied = true
            }
        }
        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            gone = true
            failed = true
            return true
        }
    }

    suspend fun resolve(
        context: Context, post: SocialPost, index: Int, timings: ((String, Long) -> Unit)? = null
    ): XVisiblePost? {
        if (post.site != SocialSite.X || post.photo || index !in 0..4 ||
            !post.samePost(xPermalink(post.url)) || post.slot != 0 && index != 0 && post.slot != index) return null
        val slot = if (index > 0) index else post.slot
        val requested = if (slot == 0 || post.slot == slot) post else
            xPermalink(post.url.removeSuffix("/video") + "/video/$slot") ?: return null
        // The test observer receives only fixed stage names after the WebView has been released.
        val milestones = timings?.let { linkedMapOf<String, Long>() }
        return try { readInProfile(context, requested, milestones) } finally {
            if (timings != null) milestones?.forEach { (stage, time) -> timings(stage, time) }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun readInProfile(
        context: Context, requested: SocialPost, milestones: MutableMap<String, Long>?
    ): XVisiblePost? {
        return mutex.withLock {
            withContext(Dispatchers.Main.immediate) {
                if (!PrivateProfile.supported()) return@withContext null
                val profile = PrivateProfile()
                val view = runCatching { WebView(context.applicationContext) }.getOrNull() ?: return@withContext null
                val client = Client(requested)
                try {
                    if (!profile.attach(view)) return@withContext null
                    view.settings.apply {
                        javaScriptEnabled = true
                        domStorageEnabled = true
                        mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                        mediaPlaybackRequiresUserGesture = true
                        javaScriptCanOpenWindowsAutomatically = false
                        allowContentAccess = false
                        allowFileAccess = false
                        cacheMode = WebSettings.LOAD_NO_CACHE
                        setGeolocationEnabled(false)
                    }
                    view.webViewClient = client
                    val metrics = context.resources.displayMetrics
                    val width = (metrics.density * 400).toInt().coerceIn(360, 1440)
                    val height = width * 2
                    fun exact(size: Int) = View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY)
                    view.measure(exact(width), exact(height))
                    view.layout(0, 0, width, height)
                    view.loadUrl(requested.url)
                    withTimeoutOrNull(10_000) { waitForVideo(view, client, milestones) }
                        ?: if (client.failed) null else throw XPageTimeout()
                } finally {
                    if (!client.gone) view.stopLoading()
                    view.destroy()
                    profile.release()
                }
            }
        }
    }

    private suspend fun waitForVideo(
        view: WebView, client: Client, milestones: MutableMap<String, Long>?
    ): XVisiblePost? {
        val start = SystemClock.elapsedRealtime()
        val post = client.post
        var wait = 175L
        val stable = XStableSelection(post)
        while (!client.failed && !client.denied) {
            client.signal.await(if (stable.confirming) 120L else wait, 90)
            if (client.gone || client.failed || client.denied) break
            val address = view.url ?: continue
            if (address == "about:blank") continue
            if (!allowed(address, true, post)) throw ProtectedMedia()
            if (view.progress < 20) continue
            val raw = suspendCancellableCoroutine<String?> { continuation ->
                view.evaluateJavascript(inspectXPlayers) { text ->
                    if (continuation.isActive) continuation.resume(text)
                }
            }
            if (client.gone || client.failed || client.denied) break
            if (address != view.url) continue
            val data = parseBrowserSources(raw, address)
            if (data.blocked) throw ProtectedMedia()
            if (data.renderedPage != null && !post.samePost(xPermalink(data.renderedPage))) throw ProtectedMedia()
            if (milestones != null) {
                val now = SystemClock.elapsedRealtime() - start
                if (data.renderedPage != null) milestones.putIfAbsent("x-page", now)
                if (data.media.isNotEmpty()) milestones.putIfAbsent("x-player", now)
                if (data.media.any { it.item.seconds > 0 }) milestones.putIfAbsent("x-duration", now)
                if (data.media.any { it.xVideo?.sources?.isNotEmpty() == true }) {
                    milestones.putIfAbsent("x-source", now)
                    val player = data.media.singleOrNull()?.xVideo
                    if (player != null && player.post.slot == 0 && data.pictures.isEmpty())
                        milestones.putIfAbsent("x-single-unindexed", now)
                    if (xPermalink(data.renderedPage)?.slot == 0)
                        milestones.putIfAbsent("x-canonical", now)
                    if (player?.soleAttachment == true) milestones.putIfAbsent("x-sole", now)
                    if (player?.post?.slot == post.slot)
                        milestones.putIfAbsent("x-matched", now)
                }
            }
            stable.fromPage(data)?.let { return it }
            wait = (wait + 60).coerceAtMost(520)
        }
        if (client.denied) throw ProtectedMedia()
        return null
    }
}

internal class XPostChanged : IllegalStateException("La publicación ha cambiado. Selecciona el vídeo que quieres guardar.")

/** X can canonicalize the first numbered video to its article. A different
 * attachment, a photo, or the reverse transition is a change of selection. */
internal fun SocialPost.firstXVideoOn(article: SocialPost?) =
    site == SocialSite.X && !photo && slot == 1 && article != null &&
        article.slot == 0 && !article.photo && samePost(article)

private data class XTabRead(val data: BrowserSources, val inArticle: Boolean, val feedVideo: XVisibleVideo?)

/** Track the original WebView and its selected post through both the first
 * scans and a possibly much later response from the public reader. */
internal class XTabSelection(
    private val tab: WebView, private val post: SocialPost, private val page: String
) {
    private val initial = tab.url
    private val originalPost = xPermalink(page)

    private suspend fun read(): XTabRead {
        if (initial == null || !tab.isAttachedToWindow) throw XPostChanged()
        val address = tab.url ?: throw XPostChanged()
        if (!xPage(address) || address != initial && !post.samePost(xPermalink(address))) throw XPostChanged()
        val data = suspendCancellableCoroutine<BrowserSources> { continuation ->
            tab.scanPublicPage(address) { if (continuation.isActive) continuation.resume(it) }
        }
        if (!tab.isAttachedToWindow || address != tab.url) throw XPostChanged()
        if (data.blocked) throw ProtectedMedia()
        val path = data.renderedPage ?: address
        val shown = xPermalink(path)
        if (post.samePost(shown) && shown?.photo == false &&
            (originalPost == null || shown.slot == originalPost.slot || originalPost.firstXVideoOn(shown)))
            return XTabRead(data, true, null)
        if (originalPost == null && shown == null && path == page && !xLoginEntry(path)) {
            val video = data.media.singleOrNull { it.xVideo?.post?.url == post.url }?.xVideo
                ?: throw XPostChanged()
            return XTabRead(data, false, video)
        }
        throw XPostChanged()
    }

    /** The public lookup may outlive the short wait for an in-page source.
     * Its result is usable only while the same article or feed card remains. */
    suspend fun confirm() = withContext(Dispatchers.Main.immediate) {
        val current = withTimeoutOrNull(1600L) { read() } ?: throw XPostChanged()
        if (post.slot > 0 && current.inArticle) {
            val data = current.data
            val exact = data.media.any { it.xVideo?.post?.slot == post.slot }
            val single = data.media.singleOrNull()?.xVideo
            if (!exact && (data.pictures.isNotEmpty() || data.media.isNotEmpty() &&
                !(post.slot == 1 && single?.post?.slot == 0 && single.soleAttachment)))
                throw XPostChanged()
        }
    }

    suspend fun awaitPlayer(signal: XPlayerSignal, publicReady: (Boolean) -> Boolean): XVisiblePost? =
        withContext(Dispatchers.Main.immediate) {
            val started = SystemClock.elapsedRealtime()
            var placeholderSince = 0L
            // A finished navigation to an explicit /video/N may leave a
            // viewer shell with no player at all. Only speculate after a tap
            // on an already loaded viewer, never during navigation or on a feed.
            val loadedViewer = post.slot > 0 && post == originalPost && tab.progress == 100
            var emptySince = 0L
            val stable = XStableSelection(post)
            withTimeoutOrNull(4100L) {
                for (attempt in 0 until 32) {
                    signal.await(xNextCheck(attempt, stable.confirming), if (attempt == 0) 60L else 100L)
                    if (SystemClock.elapsedRealtime() - started > 3900) break
                    val current = read()
                    val data = current.data
                    val selected = if (current.inArticle) stable.fromPage(data)
                    else stable.accept(current.feedVideo?.takeIf { it.sources.isNotEmpty() }?.let { XVisiblePost.single(it) })
                    selected?.let { return@withTimeoutOrNull it }
                    val single = data.media.singleOrNull()?.xVideo
                    val placeholder = current.inArticle && originalPost != null && tab.progress == 100 &&
                        single != null && post.samePost(single.post) && !single.post.photo &&
                        single.sources.isEmpty() && data.pictures.isEmpty()
                    val now = SystemClock.elapsedRealtime()
                    if (!placeholder) placeholderSince = 0L
                    else if (placeholderSince == 0L) placeholderSince = now
                    val emptyViewer = loadedViewer && current.inArticle && tab.progress == 100 &&
                        data.media.isEmpty() && data.pictures.isEmpty() && xPermalink(data.renderedPage) == post
                    if (!emptyViewer) emptySince = 0L
                    else if (emptySince == 0L) emptySince = now
                    if (publicReady(placeholder && now - placeholderSince >= 360L ||
                            emptyViewer && now - emptySince >= 720L)) return@withTimeoutOrNull null
                }
                null
            }
        }
}
