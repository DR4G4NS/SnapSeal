package org.snapseal.nativeapp

import java.io.File
import java.io.InputStream
import java.util.Base64
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal data class Trashed(val dir: File, val task: Transfer, val savedHash: ByteArray? = null) {
    fun proof() = CopyProof(task.size, checkNotNull(savedHash))
    val data get() = File(dir, "media")
    fun erase() {
        check(dir.name == task.id && dir.isDirectory && dir.deleteRecursively())
    }
}

internal data class TrashListing(val entries: List<Trashed>, val unreadable: Int)

// A separate, app-owned recycle bin also works on Android 10 and custom SAF destinations.
internal class RecycleBin(private val root: File) {
    private companion object { const val MAX_RECORD_BYTES = 256 * 1024 }

    /** Use the same reader for a staged entry and an entry reopened after restart.
     * A transfer may be retired only if its replacement can be listed and restored.
     */
    private fun read(dir: File, expectedId: String): Trashed {
        val record = File(dir, "record")
        check(record.length() in 1L..MAX_RECORD_BYTES.toLong())
        val json = JSONObject(record.readText())
        val task = Transfer.decode(json)
        check(task.id == expectedId && task.stage == Stage.DONE && !task.privateDownload)
        // Entries written before the checksum field remain restorable.
        val digest = if (json.has("sha256")) Base64.getDecoder().decode(json.getString("sha256"))
            .also { check(it.size == 32) } else null
        val entry = Trashed(dir, task.localRecord(expectedId, task.size), digest)
        check(entry.data.isFile && task.size > 0 && entry.data.length() == task.size)
        return entry
    }

    fun listing(): TrashListing {
        var unreadable = 0
        val rows = root.listFiles().orEmpty().mapNotNull { dir ->
            if (!dir.isDirectory || !runCatching { UUID.fromString(dir.name).toString() == dir.name }
                    .getOrDefault(false)) return@mapNotNull null
            try {
                read(dir, dir.name) to dir.lastModified()
            } catch (_: Exception) {
                // A truncated record cannot participate in Restore all or Empty trash.
                unreadable++
                null
            }
        }
        return TrashListing(rows.sortedByDescending { it.second }.map { it.first }, unreadable)
    }

    fun list(): List<Trashed> = listing().entries

    suspend fun save(item: Transfer, open: () -> InputStream): Trashed = withContext(Dispatchers.IO) {
        check(!item.privateDownload && item.stage == Stage.DONE)
        // Discard impossible requests before reading a possibly very large source.
        require(item.title.length <= MAX_RECORD_BYTES && item.destination.length <= MAX_RECORD_BYTES &&
            item.extension.length <= MAX_RECORD_BYTES)
        val id = UUID.randomUUID().toString()
        val temp = File(root, ".$id.tmp")
        val dir = File(root, id)
        check(temp.mkdirs())
        try {
            val file = File(temp, "media")
            val proof = open().use { source ->
                file.outputStream().use { output ->
                    source.measureCopy(item.size, output).also { output.fd.sync() }
                }
            }
            file.inputStream().use { check(proof.matches(it.measureCopy(proof.bytes))) }
            val copy = item.localRecord(id, proof.bytes)
            val info = File(temp, "record")
            info.outputStream().use {
                val record = copy.encode().put("sha256", Base64.getEncoder().encodeToString(proof.sha256))
                val bytes = record.toString().toByteArray()
                check(bytes.size in 1..MAX_RECORD_BYTES)
                it.write(bytes)
                it.fd.sync()
            }
            val saved = read(temp, id)
            check(saved.task.title == copy.title && saved.task.extension == copy.extension &&
                saved.task.destination == copy.destination && proof.matches(saved.proof()))
            ensureActive()
            check(!dir.exists() && temp.renameTo(dir))
            saved.copy(dir = dir)
        } finally {
            if (temp.exists()) temp.deleteRecursively()
        }
    }
}
