package org.snapseal.nativeapp

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** A reply cursor belongs to one thread, language and policy. It lives only
 * as long as the corresponding in-memory comment, never in history or files. */
internal class CommentReplies(
    private val videoId: String, private val parent: String,
    private val language: String, private val restricted: Boolean,
    initial: List<Comment>, first: String?,
    private val fetch: suspend (String) -> Batch?
) {
    class Batch(val items: List<Comment>, val next: String?)
    data class Page(val items: List<Comment>, val more: Boolean)

    private val lock = Mutex()
    private val seen = hashSetOf<String>()
    private var after = first
    private val comments = linkedMapOf<String, Comment>()

    init { append(initial) }

    private fun append(rows: List<Comment>) {
        for (item in rows) {
            if (comments.size >= 200) break
            if (item.parent == parent && item.id.isNotEmpty() && item.id != parent &&
                ('.' !in item.id || item.id.substringBefore('.') == parent))
                comments.putIfAbsent(item.id, item)
        }
    }

    fun matches(url: String, comment: String, locale: String, strict: Boolean) =
        language == locale && restricted == strict && parent == comment && NativeYouTube.page(url)?.id == videoId

    /** A tap reads at most one continuation. Reopening or simultaneous taps
     * reuse the same page. Cancellation leaves the last complete page intact. */
    suspend fun read(from: Int): Page = withContext(Dispatchers.Default) {
        lock.withLock {
            require(from in 0..comments.size)
            val cursor = after
            if (from == comments.size && cursor != null && seen.size < 20 && comments.size < 200) {
                val step = try { fetch(cursor) } catch (e: NativeHttpError) {
                    if (e.status in setOf(401, 403, 429, 451)) after = null
                    throw e
                } catch (e: ProtectedMedia) {
                    after = null
                    throw e
                }
                currentCoroutineContext().ensureActive()
                seen.add(cursor)
                if (step != null) append(step.items)
                after = step?.next?.takeIf { it !in seen && comments.size > from && seen.size < 20 &&
                    comments.size < 200 }
            }
            val items = comments.values.drop(from).take(20)
            Page(items, comments.size > from + items.size || after != null && comments.size < 200)
        }
    }
}
