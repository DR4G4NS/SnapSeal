package org.snapseal.nativeapp

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** First and last positions are in milliseconds. An empty end means EOF. */
data class Cut(val start: Long, val end: Long) {
    fun valid(duration: Long) = start >= 0 && (end == 0L || end > start) &&
        (duration <= 0 || start < duration && (end <= duration || end - duration <= 50))

    fun length(duration: Long): Long {
        val final = when {
            duration <= 0 -> end
            end == 0L -> duration
            else -> minOf(end, duration)
        }
        return if (final > start && start >= 0) final - start else 0L
    }
}

fun parseTimestamp(value: String): Long? {
    if (value.isBlank()) return 0
    val parts = value.trim().replace(',', '.').split(':')
    if (parts.size !in 1..3 || !parts.last().matches(Regex("[0-9]{1,7}(?:\\.[0-9]{1,3})?"))) return null
    val seconds = parts.last().toDoubleOrNull() ?: return null
    if (parts.size > 1 && seconds >= 60) return null
    val units = parts.dropLast(1).map {
        if (!it.matches(Regex("[0-9]{1,5}"))) return null
        it.toLong()
    }
    if (units.size == 2 && units.last() >= 60) return null
    return units.fold(0L) { total, n -> total * 60 + n } * 60000L + Math.round(seconds * 1000)
}

/** A timestamp entered explicitly as zero is not the same as leaving the end blank. */
internal fun audioCut(start: String, end: String, duration: Long): Cut? {
    val first = parseTimestamp(start) ?: return null
    val last = parseTimestamp(end) ?: return null
    if (last == 0L && end.isNotBlank()) return null
    return Cut(first, last).takeIf { it.valid(duration) }
}

/** The separate -progress pipe emits microseconds under both keys. Only
 * monotonic positions reach the UI. Log messages, totals and EOF are ignored.
 */
internal class LibraryAudioClock(private val report: (Long) -> Unit) {
    private var last = -1L

    fun read(line: String) {
        if (line.length > 40 || !(line.startsWith("out_time_us=") || line.startsWith("out_time_ms="))) return
        val micros = line.substringAfter('=').toLongOrNull() ?: return
        if (micros < 0) return
        val millis = micros / 1_000
        if (millis <= last) return
        last = millis
        report(millis)
    }
}

internal enum class AudioStep { READING, CONVERTING, CHECKING, SAVING, DONE }

internal data class AudioUpdate(val step: AudioStep, val position: Long = 0, val total: Long = 0) {
    val percent: Int get() = when {
        step == AudioStep.DONE -> 100
        total <= 0L -> -1
        else -> (position.toDouble() / total * 100).toInt().coerceIn(0, 99)
    }
}

internal fun expectedAudioBytes(durationMs: Long, rate: Int): Long {
    if (durationMs <= 0 || rate !in 64..320) return 0
    return if (durationMs > Long.MAX_VALUE / rate) Long.MAX_VALUE else durationMs * rate / 8
}

internal fun audioSpaceFits(available: Long, source: Long, output: Long): Boolean =
    available > 0 && source >= 0 && output >= 0 && source < available && output < available - source

internal fun validAudioLength(expected: Long, observed: Long): Boolean {
    if (observed <= 0) return false
    if (expected <= 0) return true
    // Encoder delay and end padding are usually one or two frames. Allow
    // small container rounding, but never accept a tiny fraction of a cut.
    val tolerance = (expected / 200).coerceIn(250L, 1500L)
    return observed >= expected / 2 && kotlin.math.abs(expected - observed) <= tolerance
}

internal class AudioOutOfSpace : IllegalStateException("No queda suficiente espacio.")

/** Retain successful indices so that retry and cancellation cannot create
 * another copy of a finished song, even if the input names are identical.
 */
internal class LibraryAudioBatch<T>(val items: List<T>) {
    private val done = BooleanArray(items.size)
    var saved = 0
        private set

    /** Publication may complete before the final cancellable return from the
     * private scratch directory. Record this boundary once, including on retry.
     */
    fun registered(index: Int) {
        if (done[index]) return
        done[index] = true
        saved++
    }

    suspend fun run(operation: suspend (Int, T) -> Unit): Exception? {
        var first: Exception? = null
        for ((index, item) in items.withIndex()) {
            currentCoroutineContext().ensureActive()
            if (done[index]) continue
            try {
                operation(index, item)
                registered(index)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: AudioOutOfSpace) {
                return error
            } catch (error: Exception) {
                if (first == null) first = error
            }
        }
        return first
    }
}
