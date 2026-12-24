package org.snapseal.nativeapp

import android.system.Os
import android.system.OsConstants
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal const val PAUSE_UNPROTECTED = "Pausa sin cifrar"
internal const val PAUSE_UNREADABLE = "No se pudo restaurar la pausa"

internal val String.privatePauseNotice: Boolean
    get() = this == PAUSE_UNPROTECTED || this == PAUSE_UNREADABLE

/** A cancelled job must finish protecting its work before releasing the
 * folder to another service. An explicit removal stops the extra copy. */
internal suspend fun PrivateCheckpoint.protectStopped(
    retain: () -> Boolean, warning: (String) -> Unit
): Boolean {
    if (!retain()) return false
    return withContext(NonCancellable) {
        try {
            withContext(Dispatchers.IO) { seal { check(retain()) } }
            true
        } catch (_: Exception) {
            if (retain()) warning(PAUSE_UNPROTECTED)
            false
        }
    }
}

internal suspend fun VaultStorage.runPrivate(
    record: Transfer, folder: File, retain: () -> Boolean,
    warning: (String) -> Unit, transfer: suspend (Transfer) -> Unit
) {
    val checkpoint = checkpoint(record, folder)
    try {
        val input = try {
            val task = if (record.sealedInput.isNotBlank()) pendingInput(record) else record
            withContext(Dispatchers.IO) {
                val context = currentCoroutineContext()
                checkpoint.restore { context.ensureActive() }
            }
            task
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            if (retain()) warning(PAUSE_UNREADABLE)
            return
        }
        currentCoroutineContext().ensureActive()
        if (retain()) transfer(input)
    } finally {
        checkpoint.protectStopped(retain, warning)
    }
}

internal fun validPrivateId(id: String) = runCatching { UUID.fromString(id).toString() == id }.getOrDefault(false)

/** Called only for IDs that the queue explicitly retired. Links themselves
 * can be removed, but never walk outside the private transfer folder. */
internal fun discardPrivateFolder(folder: File): Boolean {
    if (!validPrivateId(folder.name) || folder.parentFile?.name != "transfers") return false
    return runCatching {
        check(!Files.isSymbolicLink(folder.parentFile!!.toPath()))
        val root = folder.toPath()
        if (!Files.notExists(root, LinkOption.NOFOLLOW_LINKS)) Files.walk(root).use { files ->
            files.sorted(Comparator.reverseOrder()).forEach { Files.delete(it) }
        }
        true
    }.getOrDefault(false)
}

private const val PART_BUFFER = 128 * 1024
private const val MAX_PARTS = 2048
private const val SPACE_RESERVE = 4L * 1024 * 1024

// An automatic pause must fit in space already available to the app.
// Do not budget for cache eviction or ask Android to clear other apps' data.
@android.annotation.SuppressLint("UsableSpace")
private fun File.checkpointSpace() = usableSpace

private fun syncCheckpointFolder(folder: File) {
    val fd = Os.open(folder.absolutePath, OsConstants.O_RDONLY, 0)
    try { Os.fsync(fd) } finally { Os.close(fd) }
}

/** One independent snapshot per stopped private transfer. The serving code
 * must own the job's folder exclusively, after all transfer writers stop.
 * Only ordinary, top-level work files enter the stream, including journals,
 * validators and unfinished muxes. Neither paths nor media are in the header. */
internal class PrivateCheckpoint(
    private val folder: File,
    private val streams: CheckpointStreams,
    private val freeBytes: () -> Long = folder::checkpointSpace,
    private val sync: (File) -> Unit = ::syncCheckpointFolder
) {
    private val pending = File(folder, ".snapseal-pause-v1")
    private val writing = File(folder, ".snapseal-pause-v1.tmp")
    private val opening = File(folder, ".snapseal-pause-v1.open")
    private val reserved = setOf(pending.name, writing.name, opening.name)

    private fun checkName(name: String) {
        require(name.isNotEmpty() && name != "." && name != ".." && name !in reserved &&
            name.toByteArray().size <= 255 && name.none { it == '/' || it == '\\' || it.isISOControl() })
    }

    private fun contents(root: File): List<File> {
        require(!Files.isSymbolicLink(root.parentFile!!.toPath()))
        require(Files.isDirectory(root.toPath(), LinkOption.NOFOLLOW_LINKS))
        val files = checkNotNull(root.listFiles())
        require(files.size <= MAX_PARTS + reserved.size)
        return files.filter { file ->
            if (file == opening) {
                require(Files.isDirectory(file.toPath(), LinkOption.NOFOLLOW_LINKS))
                false
            } else {
                require(Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS))
                (file != pending && file != writing).also { if (it) checkName(file.name) }
            }
        }.also { require(it.size <= MAX_PARTS) }
    }

    private fun discardWriting() {
        if (!writing.exists()) return
        // Never delete an unrelated old file with our reserved name.
        if (writing.length() != 0L) writing.inputStream().use(streams::verifyHeader)
        Files.delete(writing.toPath())
    }

    private fun discardOpening() {
        if (!opening.exists()) return
        contents(opening).forEach { Files.delete(it.toPath()) }
        Files.delete(opening.toPath())
    }

    private fun move(source: File, target: File) {
        check(!Files.exists(target.toPath(), LinkOption.NOFOLLOW_LINKS))
        Files.move(source.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
    }

    private fun space(required: Long = 0L) {
        check(freeBytes() - SPACE_RESERVE >= required)
    }

    // Length can include holes between parallel range lanes. Encode a
    // wholly empty range block with one flag, recreate the hole by seeking.
    private fun File.sparse() = name.endsWith(".ranges.part")

    private fun writeArchive(files: List<File>, keepGoing: () -> Unit) {
        var budget = freeBytes() - SPACE_RESERVE
        for (file in files) if (!file.sparse()) {
            budget -= file.length()
            check(budget >= 0)
        }
        check(budget >= 0 && writing.createNewFile())
        val bytes = ByteArray(PART_BUFFER)
        val empty = ByteArray(PART_BUFFER)
        try {
            writing.outputStream().use { raw ->
                DataOutputStream(streams.write(raw)).use { out ->
                    out.writeInt(files.size)
                    for (file in files) {
                        out.writeUTF(file.name)
                        val sparse = file.sparse()
                        val length = file.length()
                        out.writeLong(length)
                        DataInputStream(file.inputStream()).use { input ->
                            var offset = 0L
                            while (offset < length) {
                                keepGoing()
                                if (offset % SPACE_RESERVE == 0L) space()
                                val count = minOf(length - offset, PART_BUFFER.toLong()).toInt()
                                input.readFully(bytes, 0, count)
                                if (count < PART_BUFFER) bytes.fill(0, count)
                                val hole = sparse && empty.contentEquals(bytes)
                                if (sparse) out.writeBoolean(hole)
                                if (!hole) out.write(bytes, 0, count)
                                offset += count
                            }
                            check(input.read() == -1)
                        }
                    }
                }
            }
            RandomAccessFile(writing, "rw").use { it.fd.sync() }
        } finally { bytes.fill(0) }
    }

    private inner class ArchiveReader(
        private val data: DataInputStream, private val keepGoing: () -> Unit
    ) {
        private val bytes = ByteArray(PART_BUFFER)
        private val other = ByteArray(PART_BUFFER)

        private fun copy(
            original: File?, target: File, length: Long, create: Boolean
        ) {
            val sparse = target.sparse()
            if (create) {
                space(if (sparse) 0 else length)
                check(target.createNewFile())
            }
            val compare = original?.length() ?: 0L
            original?.let { DataInputStream(it.inputStream()) }.use { prior ->
                (if (create) RandomAccessFile(target, "rw") else null).use { sink ->
                    var offset = 0L
                    while (offset < length) {
                        keepGoing()
                        if (sink != null && offset % SPACE_RESERVE == 0L) space()
                        val count = minOf(length - offset, PART_BUFFER.toLong()).toInt()
                        val hole = sparse && data.readBoolean()
                        if (hole) bytes.fill(0) else data.readFully(bytes, 0, count)
                        if (prior != null && offset < compare) {
                            val n = minOf(compare - offset, count.toLong()).toInt()
                            prior.readFully(other, 0, n)
                            if (n < PART_BUFFER) {
                                bytes.fill(0, n)
                                other.fill(0, n)
                            }
                            check(bytes.contentEquals(other))
                        }
                        if (sink != null) {
                            if (hole) sink.seek(offset + count) else sink.write(bytes, 0, count)
                        }
                        offset += count
                    }
                    if (prior != null) check(prior.read() == -1)
                    if (sink != null) {
                        sink.setLength(length)
                        sink.fd.sync()
                    }
                }
            }
        }

        /** Each existing file must match byte for byte. After a hard
         * kill only the separate staging directory may contain prefixes. */
        fun checkEntries(archive: File, existing: List<File>, restore: Boolean, prefixes: Boolean) {
            val remaining = existing.associateBy { it.name }.toMutableMap()
            val names = hashSetOf<String>()
            try {
                val count = data.readInt()
                check(count in 1..MAX_PARTS && (archive != writing || count == existing.size))
                repeat(count) {
                    keepGoing()
                    val name = data.readUTF()
                    checkName(name)
                    require(names.add(name))
                    val file = remaining.remove(name)
                    val length = data.readLong()
                    check(length >= 0)
                    if (file != null) check(if (prefixes) file.length() <= length else file.length() == length)
                    copy(file, File(opening, name), length, restore && file == null)
                }
                // Require authenticated EOF even for a zero-byte final entry.
                check(remaining.isEmpty() && data.read() == -1)
            } finally {
                bytes.fill(0)
                other.fill(0)
            }
        }
    }

    private fun readArchive(
        archive: File, existing: List<File>, restore: Boolean,
        keepGoing: () -> Unit, prefixes: Boolean = false
    ) {
        archive.inputStream().use { source ->
            DataInputStream(streams.read(source)).use { input ->
                ArchiveReader(input, keepGoing).checkEntries(archive, existing, restore, prefixes)
            }
        }
    }

    private fun recoverOpening(keepGoing: () -> Unit) {
        if (!opening.exists()) return
        val partials = contents(opening)
        if (partials.isNotEmpty()) readArchive(pending, partials, false, keepGoing, prefixes = true)
        discardOpening()
    }

    /** Called on controlled pause, network loss, error and recovery of
     * interrupted queue rows. Never sacrifice the source to free space. */
    fun seal(keepGoing: () -> Unit = {}) {
        if (!folder.exists()) return
        val files = contents(folder)
        // A native converter may still be exiting. Reject new paths and
        // late changes even after the byte-for-byte readback has finished.
        val originals = files.associateWith { it.length() to it.lastModified() }
        fun checkOriginals() {
            val current = contents(folder)
            check(current.size == originals.size && current.all {
                originals[it] == (it.length() to it.lastModified())
            })
        }
        if (!pending.exists()) {
            check(!opening.exists())
            if (files.isEmpty()) {
                check(!writing.exists())
                return
            }
            discardWriting()
            try {
                writeArchive(files, keepGoing)
                readArchive(writing, files, false, keepGoing)
                keepGoing()
                checkOriginals()
                move(writing, pending)
            } finally { Files.deleteIfExists(writing.toPath()) }
        } else {
            if (files.isEmpty() && !opening.exists() && !writing.exists()) return
            readArchive(pending, files, false, keepGoing)
            recoverOpening(keepGoing)
            discardWriting()
        }
        sync(folder)
        checkOriginals()
        for (file in files) Files.delete(file.toPath())
        sync(folder)
        check(contents(folder).isEmpty() && pending.isFile && !opening.exists() && !writing.exists())
    }

    fun restore(keepGoing: () -> Unit = {}) {
        if (!folder.exists()) return
        val files = contents(folder)
        if (!pending.exists()) {
            check(!opening.exists() && (!writing.exists() || files.isNotEmpty()))
            discardWriting()
            return
        }
        recoverOpening(keepGoing)
        discardWriting()
        check(opening.mkdir())
        try {
            readArchive(pending, files, true, keepGoing)
            keepGoing()
            for (file in contents(opening)) move(file, File(folder, file.name))
            sync(folder)
        } finally { discardOpening() }
        sync(folder)
        Files.delete(pending.toPath())
        sync(folder)
    }
}
