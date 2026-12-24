package org.snapseal.nativeapp

import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Parallelism is an optimization for large, directly probed files, never a prerequisite.
 * A server ignoring Range or replacing the representation must get a clean serial request. */
private class RangeChanged : IOException()
internal const val RANGE_THRESHOLD = 4L * 1024 * 1024
private const val checkpointBytes = 4L * 1024 * 1024
internal const val RANGE_LANES = 3
private const val lanes = RANGE_LANES

/** Discard a sparse file and its cursors together once the serial replacement
 * has a verified media header, or when the checkpoint itself is invalid. */
internal fun discardRanges(dir: File, key: String) {
    require(key.matches(Regex("[a-z0-9-]{1,40}")))
    for (ext in listOf("ranges.tmp", "ranges", "ranges.part")) {
        val file = File(dir, "$key.$ext")
        if (file.exists() && !file.delete()) throw IOException("No se pudo preparar el archivo.")
    }
}

/** Independent file descriptors write disjoint intervals in one scratch file. Each cursor
 * is committed only after fsync. A sparse file's length is never a progress indicator. */
private class RangeJournal(
    private val dir: File, private val key: String, private val total: Long, private val etag: String
) {
    val data = File(dir, "$key.ranges.part")
    private val state = File(dir, "$key.ranges")
    private val stage = File(dir, "$key.ranges.tmp")
    private val committed = LongArray(lanes)

    fun start(lane: Int) = (total / lanes) * lane
    fun end(lane: Int) = if (lane + 1 == lanes) total else start(lane + 1)
    fun cursor(lane: Int) = committed[lane]

    fun reset() = discardRanges(dir, key)

    fun restore(): Long {
        val rows = state.takeIf { it.length() in 6L..512L }?.readLines().orEmpty()
        val length = data.length()
        if (data.isFile && length <= total && rows.size == lanes + 2 &&
            rows[0].toLongOrNull() == total && rows[1] == etag) {
            val counts = LongArray(lanes) { rows[it + 2].toLongOrNull() ?: -1L }
            if (counts.indices.all { i ->
                counts[i] in 0L..(end(i) - start(i)) && (counts[i] == 0L || start(i) + counts[i] <= length)
            }) {
                counts.copyInto(committed)
                return counts.sum()
            }
        }
        reset()
        return 0L
    }

    @Synchronized fun commit(lane: Int, count: Long) {
        check(count in committed[lane]..(end(lane) - start(lane)))
        committed[lane] = count
        stage.outputStream().use {
            it.write(("$total\n$etag\n" + committed.joinToString("\n")).toByteArray())
            it.fd.sync()
        }
        Files.move(stage.toPath(), state.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    fun publish(complete: File, kind: NativeKind) {
        check(committed.sum() == total && data.length() == total) { MediaDefect.INVALID.message }
        val header = ByteArray(4096)
        RandomAccessFile(data, "r").use { it.readFully(header) }
        val found = identifyMedia(header, kind.ext)
        if (found != kind && !(found?.ext == "mp4" && kind.ext == "mov")) {
            reset()
            error(MediaDefect.INVALID.message)
        }
        if (!data.renameTo(complete)) error("No se pudo finalizar el archivo.")
        state.delete()
    }
}

/** Strong validators come from the caller's binary 206 probe, never a page's metadata. */
internal class NativeRanges(
    private val open: suspend (String, Map<String, String>) -> HttpsURLConnection,
    private val initial: NativeRangeResponse? = null,
    private val firstRetries: TransferRetries? = null
) {
    suspend fun download(
        stream: NativeStream, dir: File, key: String, limitKiB: Int, parallel: Boolean,
        progress: (TransferProgress) -> Unit
    ): File? = withContext(Dispatchers.IO) {
        val tag = strongTag(stream.rangeTag) ?: return@withContext null
        val total = stream.size
        if (total < RANGE_THRESHOLD || !stream.direct) return@withContext null
        require(key.matches(Regex("[a-z0-9-]{1,40}")) && stream.ext.matches(Regex("[a-z0-9]{2,6}")))
        val complete = File(dir, "$key.${stream.ext}")
        if (complete.length() > 0) return@withContext complete
        if (File(dir, "$key.${stream.ext}.part").exists()) return@withContext null
        val journal = RangeJournal(dir, key, total, tag)
        val fast = parallel && limitKiB <= 0 && coroutineContext.transferUnlimited
        if (!fast && !journal.data.isFile) return@withContext null
        var done = journal.restore()
        if (!fast && done == 0L) return@withContext null
        val meter = NativeMeter(nativeBandwidth(limitKiB), progress).also { it.reused = done }
        val counts = Mutex()
        val source = stream.source
        val refusal = AtomicReference<NativeHttpError?>()

        suspend fun load(lane: Int) {
            val start = journal.start(lane)
            val end = journal.end(lane)
            var next = start + journal.cursor(lane)
            if (next == end) return
            var committed = next
            val retries = if (lane == 0 && firstRetries != null) firstRetries else TransferRetries()
            var requests = 0
            val bytes = ByteArray(NativeBandwidth.BUFFER)
            RandomAccessFile(journal.data, "rw").use { out ->
                out.seek(next)
                fun flush() {
                    if (committed == next) return
                    out.fd.sync()
                    journal.commit(lane, next - start)
                    committed = next
                }
                try {
                    while (next < end) {
                        currentCoroutineContext().ensureActive()
                        if (++requests > 8192) throw RangeChanged()
                        val headers = source.headers + mapOf("Range" to "bytes=$next-${end - 1}", "If-Range" to tag)
                        try {
                            val first = if (lane == 0 && next == 0L) initial?.take() else null
                            val connection = first ?: open(source.url, headers)
                            val socket = NativeConnection(connection, currentCoroutineContext())
                            try {
                                val code = connection.responseCode
                                if (code != 206 && code != 200) throw NativeHttpError(code)
                                connection.requireMediaBody()
                                val size = connection.contentLengthLong
                                val span = responseSpan(code, size, connection.getHeaderField("Content-Range"))
                                if (code != 206 || connection.url.toString() != source.url ||
                                    span == null || span.from != next ||
                                    span.total != total || span.length > end - next ||
                                    span.length < minOf(4096L, end - next) ||
                                    strongTag(connection.getHeaderField("ETag")) != tag ||
                                    !connection.contentEncoding.isNullOrEmpty() && !connection.contentEncoding.equals("identity", true))
                                    throw RangeChanged()
                                val until = next + span.length
                                val body = if (first != null) checkNotNull(initial?.body) else connection.inputStream
                                body.use { input ->
                                    while (next < until) {
                                        currentCoroutineContext().ensureActive()
                                        val n = input.read(bytes, 0, minOf(meter.readSize.toLong(), until - next).toInt())
                                        if (n <= 0) throw EOFException()
                                        // A timed-out end marker must not advance the
                                        // journal past the last unverified block.
                                        if (size < 0 && next + n == until) {
                                            if (input.read() != -1) throw RangeChanged()
                                            currentCoroutineContext().ensureActive()
                                        }
                                        out.write(bytes, 0, n)
                                        next += n
                                        counts.withLock {
                                            done += n
                                            meter.update(done, total, n)
                                        }
                                        if (next - committed >= checkpointBytes) flush()
                                    }
                                }
                            } finally { socket.close() }
                        } catch (error: IOException) {
                            // A denial observed by a sibling takes priority over
                            // falling back to a serial request after a range change.
                            if (error is NativeHttpError && error.status in 400..499 && error.status != 416)
                                refusal.compareAndSet(null, error)
                            currentCoroutineContext().ensureActive()
                            if (error is NativeHttpError && error.status == 416) throw RangeChanged()
                            retries.after(error)
                        }
                    }
                } finally { flush() }
            }
        }
        try {
            // A child that throws CancellationException (for example the
            // progress observer pausing a single lane) does not cancel its
            // parent. Await each result before publishing the whole file.
            if (fast) coroutineScope { List(lanes) { index -> async { load(index) } }.awaitAll() }
            else repeat(lanes) { load(it) }
        } catch (changed: RangeChanged) {
            ensureActive()
            // Do not discard a validated checkpoint just because a server
            // temporarily stops honoring ranges. The next GET could also fail.
            if (done == 0L) journal.reset()
            refusal.get()?.let { throw it }
            return@withContext null
        }
        ensureActive()
        journal.publish(complete, stream.playableKind)
        progress(TransferProgress(99, total, total, false, 0, true, reusedBytes = meter.reused))
        complete
    }
}
