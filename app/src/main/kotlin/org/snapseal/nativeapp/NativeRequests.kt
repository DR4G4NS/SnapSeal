package org.snapseal.nativeapp

import java.net.URI
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

private val watchHosts = setOf("www.youtube.com", "youtube.com", "m.youtube.com")
private val shortHosts = setOf("youtu.be", "www.youtu.be")
private val shareParameter = Regex("""(?:si|feature|t|start)=[a-zA-Z0-9_.-]{1,128}""")
private val youtubeReferral = Regex("""si=[a-zA-Z0-9_.-]{1,128}|feature=shared?""")

/** Share an inspection between search, Android shares and playback. A Short,
 * Music recording and watch page stay separate even for the same video ID.
 * Only the lookup key changes. Callers retain their original link. */
internal fun inspectionAddress(url: String): String {
    if (url.contains("/status/") || url.contains("/statuses/")) return cleanXShare(url)
    if (!url.contains("youtu", ignoreCase = true)) return url
    val uri = youtubeHttps(url) ?: return url
    if (uri.rawFragment != null) return url
    val host = uri.host.lowercase()
    val music = host == "music.youtube.com" && uri.rawPath == "/watch"
    val shorts = host in watchHosts && uri.rawPath.startsWith("/shorts/")
    val watch = music || host in watchHosts && uri.rawPath == "/watch"
    if (!watch && !shorts && host !in shortHosts) return url
    val page = NativeYouTube.page(url) ?: return url
    if (url == page.url) return url
    val params = uri.rawQuery?.split('&').orEmpty()
    // Keep offsets and any ambiguous or contextual query on Shorts and Music.
    val allowed = if (music || shorts) youtubeReferral else shareParameter
    if (params.any { !(watch && it == "v=${page.id}") && !allowed.matches(it) }) return url
    if ((music || shorts) && params.distinctBy { it.substringBefore('=') }.size != params.size) return url
    if (!shareablePage(url) || !shareablePage(page.url)) return url
    return page.url
}

/** Android can share an indexed video without a separate playlist index.
 * The visible player, requests in progress and the remembered result must
 * all use the same attachment. Unnumbered posts still describe the album. */
internal fun inspectionIndex(address: String, requested: Int): Int {
    if (requested != 0 || "/video/" !in address) return requested
    return xPermalink(address)?.takeUnless { it.photo }?.slot ?: requested
}

internal fun Media.requestedAt(url: String): Media = if (clip.url == url) this else
    copy(clip = clip.copy(url = url), parts = parts.map { it.requestedAt(url) })

/** A player and any visible format sheets can share one extraction. A late-arriving sheet
 * also sees the first size estimates. UI callbacks run in the subscriber's own context.
 * Cancelling the last subscriber releases the socket/process, including before first byte. */
internal class NativeRequests {
    private data class Key(val url: String, val index: Int, val policy: String)
    private class Pending(
        val response: Deferred<Media>, val preview: MutableStateFlow<YouTubePreview?>, var readers: Int = 0
    )
    private val active = mutableMapOf<Key, Pending>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Move a confirmed request to the queue without interrupting the ongoing inspection.
     * A reservation never starts network traffic. Completion clears the captured request. */
    fun retain(url: String, index: Int, policy: String): java.io.Closeable? {
        val key = Key(url, index, policy)
        val pending = synchronized(active) {
            active[key]?.also { it.readers++ }
        } ?: return null
        val release = java.util.concurrent.atomic.AtomicReference<(() -> Unit)?>({ done(key, pending) })
        val reservation = java.io.Closeable { release.getAndSet(null)?.invoke() }
        pending.response.invokeOnCompletion { reservation.close() }
        return reservation
    }

    private fun done(key: Key, request: Pending) {
        val last = synchronized(active) {
            request.readers--
            request.readers == 0 && active.remove(key) === request
        }
        if (last && !request.response.isCompleted) request.response.cancel()
    }

    suspend fun load(
        url: String, index: Int, policy: String,
        onPreview: ((YouTubePreview) -> Unit)? = null,
        read: suspend (((YouTubePreview) -> Unit)?) -> Media
    ): Media {
        if (!shareablePage(url)) return read(null)
        val key = Key(url, index, policy)
        val request = synchronized(active) {
            active.getOrPut(key) {
                val preview = MutableStateFlow<YouTubePreview?>(null)
                val report: ((YouTubePreview) -> Unit)? = if (youtubeRequest(url))
                    { value -> preview.value = value } else null
                Pending(scope.async(start = CoroutineStart.LAZY) { read(report) }, preview)
            }.also { it.readers++ }
        }
        try {
            if (onPreview == null || request.response.isCompleted) return request.response.await()
            return coroutineScope {
                val early = launch(start = CoroutineStart.UNDISPATCHED) {
                    onPreview(request.preview.filterNotNull().first())
                }
                try { request.response.await() }
                finally { early.cancel() }
            }
        } finally {
            done(key, request)
        }
    }
}

internal fun shareablePage(url: String) = rememberedUrl(url) == url &&
    NativeMature.name(URI(url).host) == null
