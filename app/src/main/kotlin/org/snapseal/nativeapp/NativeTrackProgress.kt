package org.snapseal.nativeapp

/** Both tracks may update concurrently or be restored from a previous run. Publish a
 * coherent aggregate and a single finishing event, including files already on disk. */
internal class NativeTrackProgress(primary: Long, secondary: Long, private val emit: (TransferProgress) -> Unit) {
    private val weight = if (primary > 0 && secondary > 0)
        (primary * 100.0 / (primary.toDouble() + secondary)).toInt().coerceIn(1, 99) else 85
    private val totals = longArrayOf(primary, secondary)
    private val bytes = LongArray(2)
    private val speed = LongArray(2)
    private val percent = IntArray(2)
    private val savedBytes = LongArray(2)
    private val savedPercent = IntArray(2)
    private val reused = LongArray(2)
    private val finished = BooleanArray(2)
    private val estimate = booleanArrayOf(true, true)
    private var last = 0L

    @Synchronized fun update(index: Int, sample: TransferProgress) {
        if (finished[index]) return
        val final = sample.finishing
        bytes[index] = sample.downloadedBytes
        if (final) {
            finished[index] = true
            totals[index] = sample.downloadedBytes
            estimate[index] = false
        } else if (sample.totalBytes > 0) {
            totals[index] = sample.totalBytes
            estimate[index] = sample.estimated
        }
        speed[index] = if (final) 0 else sample.bytesPerSecond
        percent[index] = if (final) 100 else sample.percent
        savedBytes[index] = sample.savedBytes
        savedPercent[index] = if (final) 100 else sample.savedPercent
        reused[index] = sample.reusedBytes
        val now = System.nanoTime()
        if (!final && last != 0L && now - last < 140_000_000L) return
        last = now
        val ended = finished[0] && finished[1]
        val done = bytes[0] + bytes[1]
        val total = if (totals[0] > 0 && totals[1] > 0) totals[0] + totals[1] else 0L
        val exact = total > 0 && !estimate[0] && !estimate[1]
        fun aggregate(amount: Long, values: IntArray): Int = when {
            ended -> 99
            exact -> (100.0 * amount / total).toInt()
            values[0] < 0 || values[1] < 0 -> -1
            else -> (weight * values[0] + (100 - weight) * values[1]) / 100
        }.coerceIn(-1, 99)
        val saved = savedBytes[0] + savedBytes[1]
        emit(TransferProgress(aggregate(done, percent), done, if (total > 0) maxOf(done, total) else 0L,
            total > 0 && !exact, speed[0] + speed[1], ended, saved, aggregate(saved, savedPercent),
            reused[0] + reused[1]))
    }
}
