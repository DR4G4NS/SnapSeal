package org.snapseal.nativeapp

import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.OverlappingFileLockException
import java.nio.file.Files
import java.security.MessageDigest
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

private const val HLS_STATE_VERSION = 0x484c5302
private const val HEADER_BYTES = 36L
private const val RECORD_BYTES = 72L

/** A raw audio demuxer may discard the frame preceding an in-band ID3 tag.
 * Use the committed fragment offsets to strip only their leading metadata
 * from a short-lived mux input. Never search for markers in encoded samples
 * or rewrite the original bytes covered by the resume journal. */
internal suspend fun File.packedMuxInput(): File? {
    if (extension !in setOf("aac", "mp3", "ac3", "eac3")) return null
    val context = currentCoroutineContext()
    val state = File(parentFile, "$nameWithoutExtension.state")
    val ranges = ArrayList<LongRange>()
    val total = length()
    RandomAccessFile(this, "r").use { data ->
        RandomAccessFile(state, "r").use { index ->
            val entries = index.length() - HEADER_BYTES
            hlsRequire(entries in RECORD_BYTES..(20_000 * RECORD_BYTES) && entries % RECORD_BYTES == 0L &&
                index.readInt() == HLS_STATE_VERSION)
            val prefix = ByteArray(10)
            var offset = 0L
            var start = 0L
            repeat((entries / RECORD_BYTES).toInt()) { part ->
                context.ensureActive()
                index.seek(HEADER_BYTES + part * RECORD_BYTES)
                val size = index.readLong()
                hlsRequire(size in 1L..(total - offset))
                val end = offset + size
                var audio = offset
                while (end - audio >= prefix.size) {
                    context.ensureActive()
                    data.seek(audio)
                    data.readFully(prefix)
                    val length = packedTagLength(prefix)
                    if (length == 0) break
                    audio += length
                    hlsRequire(audio < end)
                }
                if (audio != offset) {
                    if (start < offset) ranges += start until offset
                    start = audio
                }
                offset = end
            }
            hlsRequire(offset == total)
            if (start == 0L) return null
            ranges += start until total
        }
        val clean = File.createTempFile("packed-", ".$extension", parentFile)
        try {
            val block = ByteArray(NativeBandwidth.BUFFER)
            clean.outputStream().use { out ->
                for (range in ranges) {
                    data.seek(range.first)
                    var left = range.last - range.first + 1
                    while (left > 0) {
                        context.ensureActive()
                        val size = minOf(left, block.size.toLong()).toInt()
                        data.readFully(block, 0, size)
                        out.write(block, 0, size)
                        left -= size
                    }
                }
            }
            return clean
        } catch (failure: Throwable) {
            clean.delete()
            throw failure
        }
    }
}


/** A private work directory belongs to a single queue item. The sidecar holds
 * a plan fingerprint followed by lengths and hashes of data and range validators.
 * Completed media are handed to the caller for local remuxing and validation.
 */
internal class NativeHlsWriter(
    private val plan: NativeHlsPlan,
    private val dir: File,
    private val key: String,
    private val limitKiB: Int,
    private val progress: (TransferProgress) -> Unit
) {
    private val block = ByteArray(64 * 1024)
    private val record = ByteBuffer.allocate(RECORD_BYTES.toInt())
    private val revisions = mutableMapOf<String, ByteArray>()
    private var completed = 0
    private var committed = 0L
    private var restored = 0L
    private var container: NativeHlsContainer? = null

    private fun path(extension: String): File {
        val child = File(dir, "$key.hls.$extension")
        hlsRequire(!Files.isSymbolicLink(child.toPath()) && child.canonicalFile.parentFile == dir.canonicalFile)
        return child
    }

    private suspend fun signature(): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        fun add(value: String) {
            digest.update(value.toByteArray())
            digest.update(0.toByte())
        }
        add(plan.url)
        add(plan.sequence.toString())
        plan.webm?.let { add("webm-$it") }
        for (part in plan.parts) {
            currentCoroutineContext().ensureActive()
            add(part.url)
            add(part.range?.header.orEmpty())
            add(part.duration.toString())
            add(if (part.init) "init" else "media")
        }
        return digest.digest()
    }

    private suspend fun restore(state: RandomAccessFile, output: RandomAccessFile) {
        val fingerprint = signature()
        val saved = ByteArray(32)
        if (state.length() < HEADER_BYTES || state.readInt() != HLS_STATE_VERSION ||
            !saved.also { state.readFully(it) }.contentEquals(fingerprint)) {
            output.setLength(0L)
            state.setLength(0L)
            state.writeInt(HLS_STATE_VERSION)
            state.write(fingerprint)
        }
        val limit = output.length()
        val entries = state.length()
        val context = currentCoroutineContext()
        val digest = MessageDigest.getInstance("SHA-256")
        while (completed < plan.parts.size && state.filePointer <= entries - RECORD_BYTES) {
            context.ensureActive()
            state.readFully(record.array())
            record.rewind()
            val length = record.long
            record.get(saved)
            val revision = ByteArray(32).also { record.get(it) }
            if (length !in 1..NATIVE_HLS_FRAGMENT_LIMIT || length > limit - committed ||
                length > NATIVE_HLS_OUTPUT_LIMIT - committed) break
            val part = plan.parts[completed]
            if (part.range != null && part.range.length != length) break
            digest.reset()
            val probe = NativeHlsProbe(part.init, container, plan)
            var count = length
            while (count > 0) {
                context.ensureActive()
                val n = output.read(block, 0, minOf(block.size.toLong(), count).toInt())
                if (n <= 0) break
                digest.update(block, 0, n)
                // A broken cached packet invalidates this record and its tail.
                try { probe.feed(block, n) } catch (_: IOException) { break }
                catch (_: ProtectedMedia) { break }
                count -= n
            }
            if (count > 0 || !digest.digest().contentEquals(saved)) break
            if (part.range != null && revisions[part.url]?.contentEquals(revision) == false) break
            container = try { probe.finish(output, committed, committed + length) }
                catch (_: IOException) { break }
            if (part.range != null) revisions[part.url] = revision
            completed++
            committed += length
        }
        context.ensureActive()
        state.setLength(HEADER_BYTES + completed * RECORD_BYTES)
        state.seek(state.length())
        output.setLength(committed)
        output.seek(committed)
    }

    suspend fun download(fetch: suspend (Int, HlsReceive) -> Unit): File {
        val journal = path("state")
        val stage = path("part")
        RandomAccessFile(journal, "rw").use { state ->
            val lock = try { state.channel.tryLock() } catch (_: OverlappingFileLockException) { null }
            if (lock == null) throw IOException("Descarga en curso.")
            lock.use {
                val results = NativeHlsContainer.entries.map { path(it.suffix) }.filter { it.exists() }
                if (results.isNotEmpty()) {
                    // If the old journal itself was truncated, restore() will
                    // discard the unverified result and rebuild from offset zero.
                    hlsRequire(results.size == 1 && !stage.exists())
                    Files.move(results.single().toPath(), stage.toPath())
                }
                RandomAccessFile(stage, "rw").use { output ->
                    restore(state, output)
                    restored = committed
                    append(state, output, fetch)
                    currentCoroutineContext().ensureActive()
                    output.fd.sync()
                    state.fd.sync()
                }
                currentCoroutineContext().ensureActive()
                val file = path((container ?: invalidHls()).suffix)
                Files.move(stage.toPath(), file.toPath())
                progress(TransferProgress(99, committed, committed, false, 0, true, reusedBytes = restored))
                return file
            }
        }
    }

    private suspend fun append(
        state: RandomAccessFile, output: RandomAccessFile, fetch: suspend (Int, HlsReceive) -> Unit
    ) {
        val stats = Speed(plan.parts.size, plan.knownSize, nativeBandwidth(limitKiB), restored, progress)
        var attempts = 0
        var retries = 0
        val digest = MessageDigest.getInstance("SHA-256")
        if (completed > 0 && completed < plan.parts.size) stats.report(completed, committed, force = true)
        while (completed < plan.parts.size) {
            currentCoroutineContext().ensureActive()
            val part = plan.parts[completed]
            val probe = NativeHlsProbe(part.init, container, plan)
            digest.reset()
            var received = 0L
            var fetched = false
            lateinit var version: ByteArray
            try {
                fetch(completed) { input, declared, revision ->
                    version = revision
                    if (part.range != null && revisions[part.url]?.contentEquals(version) == false) {
                        // Do not leave a usable checkpoint assembled from different revisions.
                        state.setLength(HEADER_BYTES)
                        committed = 0
                        throw IOException("Respuesta de descarga incompleta.")
                    }
                    if (declared > NATIVE_HLS_OUTPUT_LIMIT - committed) throw NativeLimit()
                    val context = currentCoroutineContext()
                    while (true) {
                        context.ensureActive()
                        val n = input.read(block, 0, stats.readSize)
                        if (n < 0) break
                        if (n == 0) invalidHls()
                        received += n
                        if (received > NATIVE_HLS_FRAGMENT_LIMIT || committed + received > NATIVE_HLS_OUTPUT_LIMIT)
                            throw NativeLimit()
                        if (declared >= 0 && received > declared) invalidHls()
                        probe.feed(block, n)
                        output.write(block, 0, n)
                        digest.update(block, 0, n)
                        stats.throttle(n)
                        stats.report(completed, committed, received, declared)
                    }
                    if (declared >= 0L && received < declared) throw EOFException("Respuesta de descarga incompleta.")
                    hlsRequire(received > 0)
                }
                fetched = true
                currentCoroutineContext().ensureActive()
                container = probe.finish(output, committed, committed + received)
                hlsRequire(version.size == 32)
                record.rewind()
                record.putLong(received).put(digest.digest()).put(version)
                state.write(record.array())
                if (part.range != null) revisions[part.url] = version
                committed += received
                completed++
                attempts = 0
            } catch (failure: IOException) {
                currentCoroutineContext().ensureActive()
                if (fetched || !failure.transientTransferFailure() || attempts >= 2 || retries >= 6) throw failure
                attempts++
                retries++
            } finally {
                // A failed request or pause leaves exactly the committed prefix.
                if (output.length() != committed) output.setLength(committed)
            }
            if (attempts > 0) delay(400L shl (attempts - 1))
            else if (completed < plan.parts.size) stats.report(completed, committed, force = completed == 1)
        }
    }

    private class Speed(
        private val count: Int, private val exact: Long, private val bandwidth: NativeBandwidth,
        private val restored: Long, private val send: (TransferProgress) -> Unit
    ) {
        private val started = System.nanoTime()
        private var last = started
        private var transferred = 0L
        val readSize get() = bandwidth.readSize

        suspend fun throttle(n: Int) {
            transferred += n
            bandwidth.consume(n)
        }

        fun report(done: Int, committed: Long, bytes: Long = 0, length: Long = 0, force: Boolean = false) {
            val now = System.nanoTime()
            if (!force && now - last < 250_000_000L) return
            last = now
            val total = committed + bytes
            val elapsed = (now - started) / 1_000_000_000.0
            val rate = if (elapsed < .1) 0L else (transferred / elapsed).toLong()
            val fraction = if (exact > 0) total.toDouble() / exact else
                (done + if (length > 0) bytes.toDouble() / length else 0.0) / count
            val percent = (fraction * 100).toInt().coerceIn(0, 99)
            val size = when {
                exact > 0 -> exact
                done > 0 -> maxOf(total, committed * count / done)
                else -> 0L
            }
            val saved = if (exact > 0) (100.0 * committed / exact).toInt() else 100 * done / count
            send(TransferProgress(percent, total, size, exact == 0L && size > 0, rate, false,
                committed, saved.coerceIn(0, percent), restored))
        }
    }
}
