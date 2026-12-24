package org.snapseal.nativeapp

import java.io.EOFException
import java.io.InputStream
import java.net.URI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

internal typealias HlsReceive = suspend (InputStream, Long, ByteArray) -> Unit
internal typealias HlsOpen = suspend (NativeHlsPart, HlsReceive) -> Unit

/** Bound a single, already validated HTTP response to the original fragment.
 * The writer still checks and journals every piece independently. Only the
 * final slice is allowed to test for surplus bytes on a chunked response. */
private class HlsSlice(
    private val input: InputStream, length: Long, private val last: Boolean
) : InputStream() {
    var remaining = length
        private set

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining == 0L) {
            if (last) hlsRequire(input.read(buffer, offset, 1) < 0)
            return -1
        }
        val n = input.read(buffer, offset, minOf(length.toLong(), remaining).toInt())
        if (n < 0) throw EOFException()
        hlsRequire(n > 0 && n <= remaining)
        remaining -= n
        return n
    }

    override fun read(): Int {
        val byte = ByteArray(1)
        return if (read(byte, 0, 1) < 0) -1 else byte[0].toInt() and 255
    }
}

/** Hide round-trip latency by opening the next segment responses while the current
 * segment is consumed. Socket buffers supply backpressure. Only the writer consumes
 * media, validates it and commits progress, in playlist order. */
internal class NativeHlsWindow(
    private val scope: CoroutineScope, private val plan: NativeHlsPlan, width: Int,
    private val open: HlsOpen
) {
    private val parallel = width.coerceIn(1, 3)
    private val pending = mutableMapOf<Int, Request>()
    private var group: RangeGroup? = null
    private var separateRanges = false
    private var last = -2
    private var origin = ""

    private class Response(val body: InputStream, val length: Long, val validator: ByteArray)

    private inner class Request(part: NativeHlsPart) {
        val ready = CompletableDeferred<Response>()
        val consumed = CompletableDeferred<Unit>()
        private var closeError: Exception? = null
        val worker = scope.launch {
            try {
                open(part) { body, length, validator ->
                    ready.complete(Response(body, length, validator))
                    consumed.await()
                }
            } catch (cancel: CancellationException) {
                ready.cancel(cancel)
                throw cancel
            } catch (error: Exception) {
                // An access refusal on a later request must interrupt a
                // blocked predecessor and must never be forgotten on retry.
                if (error is ProtectedMedia ||
                    error is NativeHttpError && error.status in setOf(401, 403, 429, 451)) {
                    ready.completeExceptionally(error)
                    throw error
                }
                // A prefetched error belongs to that segment. Apply the writer's normal
                // terminal-error or bounded retry policy at the correct offset.
                if (!ready.completeExceptionally(error)) closeError = error
            }
        }

        suspend fun finish() {
            consumed.complete(Unit)
            worker.join()
            closeError?.let { throw it }
        }
    }

    suspend fun read(index: Int, receive: HlsReceive) {
        val part = plan.parts[index]
        if (parallel == 1) return open(part, receive)
        val current = URI(part.url).rawAuthority
        // The next read means the preceding fragment has passed the writer's
        // media validation. In particular an encrypted init must stop here,
        // before any media request can be launched.
        val continuity = index == last + 1 && !part.init && current == origin
        try {
            when {
                !continuity -> {
                    clear()
                    open(part, receive)
                }
                part.range != null -> readRange(index, part, receive)
                else -> readAhead(index, current, receive)
            }
        } catch (error: Throwable) {
            clear()
            throw error
        }
        last = index
        origin = current
    }

    private suspend fun readAhead(index: Int, current: String, receive: HlsReceive) {
        // Once a prefetched request has failed, do not extend the window until
        // the writer has handled that error at its own offset.
        if (scope.coroutineContext.transferUnlimited && pending.values.none { it.ready.isCancelled }) {
            for (next in index..minOf(index + parallel - 1, plan.parts.lastIndex)) {
                if (next in pending) continue
                val candidate = plan.parts[next]
                if (candidate.init || candidate.range != null || URI(candidate.url).rawAuthority != current) break
                pending[next] = Request(candidate)
            }
        }
        val request = pending.remove(index) ?: return open(plan.parts[index], receive)
        try {
            val reply = request.ready.await()
            receive(reply.body, reply.length, reply.validator)
        } catch (error: Throwable) {
            // A failed close must not replace a denial, cancellation or media
            // validation error already reported by the reader.
            request.worker.cancel()
            throw error
        }
        request.finish()
    }

    private inner class RangeGroup(val end: Int, val call: Request)

    /** One contiguous GET can cover up to the window width on the exact same
     * public resource. No gaps, init boxes, cross-URL joins or unbounded reads.
     * Slicing the live stream avoids buffering a group in memory or on disk. */
    private fun adjacent(index: Int, part: NativeHlsPart): RangeGroup? {
        val range = part.range ?: return null
        var end = index
        var length = range.length
        while (end + 1 < index + parallel && end < plan.parts.lastIndex) {
            val next = plan.parts[end + 1]
            val span = next.range ?: break
            if (next.init || next.url != part.url || span.start != range.start + length ||
                length + span.length > 4L * 1024 * 1024) break
            end++
            length += span.length
        }
        if (end == index) return null
        return RangeGroup(end, Request(part.copy(range = NativeHlsRange(range.start, length))))
    }

    private suspend fun readRange(index: Int, part: NativeHlsPart, receive: HlsReceive) {
        if (separateRanges || group == null && !scope.coroutineContext.transferUnlimited) return open(part, receive)
        val batch = group ?: adjacent(index, part)?.also { group = it } ?: return open(part, receive)
        val reply = try {
            batch.call.ready.await()
        } catch (error: NativeHttpError) {
            // A server may limit the size of a single range. Only 416 before
            // receiving the body permits retry with the original boundaries.
            if (error.status != 416) throw error
            group = null
            separateRanges = true
            batch.call.finish()
            return open(part, receive)
        }
        val length = checkNotNull(part.range).length
        val slice = HlsSlice(reply.body, length, index == batch.end)
        receive(slice, length, reply.validator)
        hlsRequire(slice.remaining == 0L)
        if (index == batch.end) {
            group = null
            batch.call.finish()
        }
    }

    fun clear() {
        last = -2
        group?.call?.worker?.cancel()
        group = null
        pending.values.forEach { it.worker.cancel() }
        pending.clear()
    }
}
