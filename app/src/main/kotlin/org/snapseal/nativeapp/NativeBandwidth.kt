package org.snapseal.nativeapp

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/**
 * A single budget follows the app's Kotlin transfers through dispatcher switches,
 * track jobs, range requests and ordered segment reads. No lock or timer on the
 * unlimited path. The FIFO coroutine mutex limits a turn to one small block.
 */
internal class NativeBandwidth(
    initialKiB: Int,
    private val clock: () -> Long = System::nanoTime,
    private val testWait: (suspend (Long) -> Unit)? = null
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<NativeBandwidth> {
        const val BUFFER = 65_536
        private const val SECOND = 1_000_000_000L
        private const val CREDIT = SECOND / 8
    }

    private class Policy(val kib: Int, val start: Long) {
        val bytes = kib * 1024L
        val block = if (bytes == 0L) BUFFER else (bytes / 8L).coerceAtMost(BUFFER.toLong()).toInt()
    }

    private val policy = MutableStateFlow(Policy(initialKiB.coerceAtLeast(0), clock()))
    private val turn = Mutex()
    private var charged = policy.value
    private var due = charged.start
    val limitKiB: Int get() = policy.value.kib
    val readSize: Int get() = policy.value.block

    fun setLimit(kib: Int) {
        val value = kib.coerceAtLeast(0)
        if (policy.value.kib != value) policy.value = Policy(value, clock())
    }

    suspend fun consume(count: Int) {
        if (count <= 0 || policy.value.kib == 0) return
        var remaining = count
        while (remaining > 0) {
            currentCoroutineContext().ensureActive()
            turn.withLock {
                val rate = policy.value
                if (rate.kib == 0) return
                if (charged !== rate) {
                    charged = rate
                    due = rate.start
                }
                val n = minOf(rate.block, remaining)
                val now = clock()
                // Account for network latency but do not bank idle time during a pause.
                val start = if (now - due > CREDIT) now - CREDIT else due
                val end = start + (n * SECOND + rate.bytes - 1L) / rate.bytes
                if (end > now) {
                    val millis = (end - now + 999_999L) / 1_000_000L
                    if (testWait != null) testWait.invoke(millis)
                    else withTimeoutOrNull(millis) { policy.first { it !== rate } }
                }
                val latest = policy.value
                if (latest === rate) {
                    due = end
                    remaining -= n
                } else {
                    // A changed limit cancels the timer immediately. Only the yet
                    // unpaid share of this block follows the new rate.
                    val elapsed = (latest.start - start).coerceIn(0L, end - start)
                    remaining -= minOf(n.toLong(), elapsed * rate.bytes / SECOND).toInt()
                }
            }
        }
    }
}

internal suspend fun nativeBandwidth(limitKiB: Int): NativeBandwidth =
    currentCoroutineContext()[NativeBandwidth] ?: NativeBandwidth(limitKiB)

/** A newly configured app-wide limit may supersede the snapshot supplied
 * when a queued transfer was created. Existing responses can still drain. */
internal val CoroutineContext.transferUnlimited: Boolean
    get() = (this[NativeBandwidth]?.limitKiB ?: 0) == 0
