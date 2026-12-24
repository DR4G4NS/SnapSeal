package org.snapseal.nativeapp

import java.io.Closeable
import java.net.URI
import java.net.URISyntaxException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Limit extra reads to ordinary on-device videos. A content URI by itself
 * could also point at a cloud, picker or private provider. */
internal fun PlayEntry.localFrameUri(): String? {
    val file = local ?: return null
    if (clip != null || !recordHistory || music || short || live || file.stage != Stage.DONE ||
        file.privateDownload || file.sealedInput.isNotEmpty() || file.format.audio || file.image) return null
    val uri = try { URI(file.uri) } catch (_: URISyntaxException) { return null }
    if (uri.scheme != "content" || uri.path.isNullOrBlank() || uri.rawFragment != null) return null
    return when (uri.rawAuthority) {
        "media" -> file.uri.takeUnless { uri.path.startsWith("/picker") }
        "downloads", "com.android.providers.downloads.documents", "com.android.providers.media.documents",
        "com.android.externalstorage.documents" -> file.uri
        else -> null
    }
}

/** Constructed without opening the media. Both read and close run off the UI thread. */
internal interface SeekFrameReader<T : Any> : Closeable {
    fun read(timeUs: Long): T?
}

/** One decoder per drag. A slow sync-frame read cannot block input or publish
 * over a more recent request. All UI and cache access is confined to scope. */
internal class PlayerSeekFrames<T : Any>(
    private val scope: CoroutineScope,
    private val worker: CoroutineDispatcher,
    private val create: () -> SeekFrameReader<T>,
    private val publish: (T?) -> Unit,
    private val intervalMs: Long = 120L
) {
    private class Drag {
        val requests = Channel<Long>(Channel.CONFLATED)
        var latest = -1L
        var job: Job? = null
    }

    private var drag: Drag? = null

    fun seek(positionMs: Long, durationMs: Long) {
        if (!scope.isActive || durationMs <= 0L || durationMs > Long.MAX_VALUE / 1000) return
        val current = drag ?: Drag().also {
            drag = it
            it.job = scope.launch { decode(it) }
        }
        val step = if (durationMs < 10_000) 50L else 200L
        val at = positionMs.coerceIn(0L, durationMs - 1) / step * step
        if (at != current.latest) {
            current.latest = at
            current.requests.trySend(at)
        }
    }

    fun stop() {
        val previous = drag ?: return
        drag = null
        previous.requests.cancel()
        previous.job?.cancel()
        publish(null)
    }

    private suspend fun decode(session: Drag) {
        val cache = LinkedHashMap<Long, T>(6, .75f, true)
        val reader = create()
        try {
            for (at in session.requests) {
                val cached = cache[at]
                val result = cached ?: withContext(worker) { reader.read(at * 1000) }
                if (result != null && cached == null) {
                    if (cache.size >= 5) cache.remove(cache.keys.first())
                    cache[at] = result
                }
                if (session === drag && session.latest == at) publish(result)
                if (cached == null) delay(intervalMs)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Losing read access must never interrupt ordinary playback or seeking.
            if (session === drag) publish(null)
        } finally {
            cache.clear()
            withContext(worker + NonCancellable) {
                try { reader.close() } catch (_: Exception) { /* Reader is no longer in use. */ }
            }
        }
    }
}
