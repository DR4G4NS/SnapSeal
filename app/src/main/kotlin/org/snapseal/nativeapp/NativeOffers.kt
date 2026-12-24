package org.snapseal.nativeapp

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Short-lived in-memory results. A download consumes its entry. Neither source URLs nor
 * credentials belong in the job database. Playback may reuse the same immutable result. */
internal class NativeOffers(
    private val elapsed: () -> Long = { System.nanoTime() / 1_000_000L },
    private val wall: () -> Long = System::currentTimeMillis,
    private val scope: CoroutineScope? = CoroutineScope(Dispatchers.Default)
) {
    private data class Resume(val task: String, val format: Format)
    private data class Key(
        val url: String, val index: Int, val route: String, val restricted: Boolean, val policy: String,
        val resume: Resume? = null
    )
    private var revision = 0L
    private class Entry(
        val media: Media, val created: Long, val ttl: Long, val expires: Long,
        val visible: XVisiblePost? = null
    )
    private val recent = linkedMapOf<Key, Entry>()
    private var cleanup: Job? = null
    private val expiration = Regex("""(?i)(?:[?&/])(?:exp|expires?|expiry)[=/](\d{10}|\d{13})(?=[&/]|$)""")

    private fun expirationOf(address: String): Long? =
        expiration.findAll(address.substringBefore('#')).minOfOrNull { match ->
            val date = match.groupValues[1]
            date.toLong() * if (date.length == 10) 1000L else 1L
        }

    @Synchronized fun clear() {
        revision++
        cleanup?.cancel()
        cleanup = null
        recent.clear()
    }

    @Synchronized fun remember(
        media: Media, restricted: Boolean, policy: String = "", visible: XVisiblePost? = null
    ) {
        val url = media.clip.url
        if (!shareablePage(url)) return
        val now = elapsed()
        val time = wall()
        val ttl = if (youtubeRequest(url)) 180_000L else 60_000L
        prune()
        val parts = media.parts
        val key = Key(url, 0, media.clip.pageSource, restricted, policy)
        // A parent entry is useful only if all the URLs in the gallery are reusable.
        var gallery = parts.size in 2..7
        var expiresAt = time + ttl
        for (item in parts.ifEmpty { listOf(media) }) {
            val entry = key.copy(index = item.clip.itemIndex, route = item.clip.pageSource)
            recent.remove(entry)
            if (item.clip.url != url || item.clip.live || item.nativeStreams.isEmpty()) {
                gallery = false
                continue
            }
            val sources = item.nativeStreams.values.asSequence().map { it.source.url } +
                item.subtitles.asSequence().map { it.url } + item.tracks.asSequence().map { it.source.url } +
                item.photos.asSequence().map { it.cover }
            val expires = sources.mapNotNull(::expirationOf).minOrNull() ?: Long.MAX_VALUE
            val until = minOf(expires - 10_000, time + ttl)
            if (until <= time) {
                gallery = false
                continue
            }
            recent[entry] = Entry(item, now, until - time, until, visible.takeIf { item === media })
            expiresAt = minOf(expiresAt, until)
        }
        if (parts.isNotEmpty()) {
            recent.remove(key)
            // The aggregate also owns the stills of mixed posts. A short-lived
            // picture must expire the gallery even if each video remains valid.
            if (gallery) {
                for (photo in media.photos) {
                    val expires = expirationOf(photo.cover) ?: continue
                    expiresAt = minOf(expiresAt, expires - 10_000)
                }
                if (expiresAt > time) recent[key] = Entry(media, now, expiresAt - time, expiresAt, visible)
            }
        }
        trim()
    }

    private fun trim() {
        while (recent.size > 8) recent.remove(recent.keys.first())
        schedule()
    }

    private fun prune() {
        val now = elapsed()
        val time = wall()
        recent.entries.removeAll { (_, entry) -> now - entry.created !in 0L until entry.ttl || time >= entry.expires }
    }

    /** One wakeup for the earliest deadline, independent of the number of lookups. */
    private fun schedule() {
        cleanup?.cancel()
        cleanup = null
        if (scope == null) return
        val soonest = recent.values.minOfOrNull { it.created + it.ttl } ?: return
        val wait = (soonest - elapsed()).coerceAtLeast(1)
        cleanup = scope.launch {
            delay(wait)
            synchronized(this@NativeOffers) {
                if (cleanup != coroutineContext[Job]) return@synchronized
                cleanup = null
                prune()
                schedule()
            }
        }
    }

    @Synchronized fun recentVisible(post: XVisiblePost, restricted: Boolean, policy: String): Media? {
        prune()
        val key = Key(post.post.url, post.post.slot, "native-social", restricted, policy)
        val entry = recent[key] ?: return null
        return entry.media.takeIf { entry.visible?.sameSelection(post) == true }
    }

    @Synchronized fun recent(url: String, index: Int, restricted: Boolean, policy: String): Media? {
        prune()
        return recent.entries.lastOrNull { (key, _) ->
            key.resume == null && key.url == url && key.index == index &&
                key.restricted == restricted && key.policy == policy
        }?.value?.media
    }

    fun take(url: String, format: Format, restricted: Boolean, policy: String = ""): Media? =
        claim(url, format, restricted, policy, null)?.media

    /** A cancellation may return a public segmented selection to the *same*
     * job only. A new selection, a failure or a new process resolves normally.
     * Keep both original expiry clocks, even across repeated pauses. */
    class Claim(val media: Media, val onPause: () -> Unit)

    @Synchronized fun claim(
        url: String, format: Format, restricted: Boolean, policy: String, task: String?
    ): Claim? {
        prune()
        val key = Key(url, format.playlistIndex, format.pageSource, restricted, policy)
        val paused = task?.takeIf { it.isNotBlank() }?.let { key.copy(resume = Resume(it, format)) }
        val previous = paused?.let { recent.remove(it) }
        val entry = previous ?: recent.remove(key) ?: return null
        if (previous == null && format.playlistIndex > 0) recent.entries.removeAll { (other, value) ->
            other.resume == null && other.index == 0 && other.url == url && value.media.parts.isNotEmpty()
        }
        if (recent.isEmpty()) {
            cleanup?.cancel()
            cleanup = null
        }
        val generation = revision
        return Claim(entry.media) {
            if (paused != null) synchronized(this) {
                if (revision == generation) {
                    recent[paused] = entry
                    prune()
                    trim()
                }
            }
        }
    }

    @Synchronized fun forgetTask(task: String) {
        if (recent.keys.removeAll { it.resume?.task == task }) schedule()
    }
}
