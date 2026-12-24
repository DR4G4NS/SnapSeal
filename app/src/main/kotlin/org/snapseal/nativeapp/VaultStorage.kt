package org.snapseal.nativeapp

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import android.util.Base64
import org.json.JSONObject
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.NonCancellable
import com.google.crypto.tink.HybridDecrypt
import com.google.crypto.tink.HybridEncrypt
import com.google.crypto.tink.InsecureSecretKeyAccess
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.StreamingAead
import com.google.crypto.tink.TinkProtoKeysetFormat
import com.google.crypto.tink.hybrid.HybridConfig
import com.google.crypto.tink.hybrid.PredefinedHybridParameters
import com.google.crypto.tink.streamingaead.PredefinedStreamingAeadParameters
import com.google.crypto.tink.streamingaead.StreamingAeadConfig
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.SeekableByteChannel
import java.security.DigestInputStream
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val STORE = "AndroidKeyStore"
private const val MAX_VAULT_METADATA = 64 * 1024
private const val KDF_ROUNDS = 600_000
private val vaultVersion = "SnapSeal/Vault/1".toByteArray()
private val registry by lazy {
    HybridConfig.register()
    StreamingAeadConfig.register()
    RegistryConfiguration.get()
}

private fun ByteArray.wipe() = fill(0)
private fun pack(vararg fields: ByteArray): ByteArray {
    val bytes = ByteArrayOutputStream()
    DataOutputStream(bytes).use { output ->
        fields.forEach { output.writeInt(it.size); output.write(it) }
    }
    return bytes.toByteArray()
}

private fun ByteArray.unpack(count: Int, optionalLast: Boolean = false): List<ByteArray> =
    DataInputStream(ByteArrayInputStream(this)).use { source ->
        fun readField(): ByteArray {
            val length = source.readInt()
            require(length in 1..source.available())
            return ByteArray(length).also { source.readFully(it) }
        }
        val fields = MutableList(count) { readField() }
        if (optionalLast && source.available() > 0) fields.add(readField())
        fields.also { check(source.available() == 0) }
    }

private fun derive(pin: CharArray, salt: ByteArray): SecretKey {
    require(pin.size == 6 && pin.all { it in '0'..'9' })
    val spec = PBEKeySpec(pin, salt, KDF_ROUNDS, 256)
    try {
        val bytes = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        return try { SecretKeySpec(bytes, "AES") } finally { bytes.wipe() }
    } finally { spec.clearPassword() }
}

private fun SecretKey.seal(data: ByteArray, binding: ByteArray = vaultVersion): ByteArray {
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.ENCRYPT_MODE, this)
    cipher.updateAAD(binding)
    return pack(cipher.iv, cipher.doFinal(data))
}

private fun SecretKey.open(data: ByteArray, binding: ByteArray = vaultVersion): ByteArray {
    val (iv, payload) = data.unpack(2)
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.DECRYPT_MODE, this, GCMParameterSpec(128, iv))
    cipher.updateAAD(binding)
    return cipher.doFinal(payload)
}

private fun KeysetHandle.exportSecret(): ByteArray =
    TinkProtoKeysetFormat.serializeKeyset(this, InsecureSecretKeyAccess.get(), registry)

private fun ByteArray.parseSecret(): KeysetHandle = try {
    TinkProtoKeysetFormat.parseKeyset(this, InsecureSecretKeyAccess.get(), registry)
} finally { wipe() }

/** Separate from published vault files. Only this device's service can
 * resume a partial. A fresh streaming key is wrapped for each checkpoint. */
internal class CheckpointStreams(id: String, private val wrapper: () -> SecretKey) {
    init { require(UUID.fromString(id).toString() == id) }
    private val binding = "SnapSeal/Partial/1/$id".toByteArray()

    fun write(destination: OutputStream): OutputStream {
        val handle = KeysetHandle.generateNew(PredefinedStreamingAeadParameters.AES256_GCM_HKDF_1MB, registry)
        val secret = handle.exportSecret()
        val wrapped = try { wrapper().seal(secret, binding) } finally { secret.wipe() }
        check(wrapped.size in 1..MAX_VAULT_METADATA)
        // Publish the small key envelope in one write. It also identifies
        // an interrupted staging file as belonging to this transfer.
        destination.write(pack(wrapped))
        return handle.getPrimitive(registry, StreamingAead::class.java)
            .newEncryptingStream(destination, binding)
    }

    fun verifyHeader(source: InputStream) { readHeader(source) }

    private fun readHeader(source: InputStream): KeysetHandle {
        val header = DataInputStream(source)
        val size = header.readInt()
        require(size in 1..MAX_VAULT_METADATA)
        val wrapped = ByteArray(size).also(header::readFully)
        return wrapper().open(wrapped, binding).parseSecret()
    }

    fun read(source: InputStream): InputStream =
        readHeader(source).getPrimitive(registry, StreamingAead::class.java)
            .newDecryptingStream(source, binding)
}

internal data class VaultListing(val entries: List<VaultEntry>, val unreadable: Int)

internal class VaultEntry(
    val task: Transfer,
    private val dir: File,
    private val cipher: StreamingAead
) {
    private val aad get() = dir.name.toByteArray()
    private val data get() = File(dir, "data")
    fun open(): InputStream {
        val stream = data.inputStream()
        try {
            return cipher.newDecryptingStream(stream, aad)
        } catch (failure: Throwable) {
            stream.close()
            throw failure
        }
    }

    fun seekable(): SeekableByteChannel {
        val stream = data.inputStream()
        try {
            val channel = cipher.newSeekableDecryptingChannel(stream.channel, aad)
            // Tink chooses the matching key and authenticates the first segment on read.
            // Android's media stack may ask for size() before sending a single readAt().
            val first = ByteBuffer.allocate(1)
            check(channel.read(first) == 1 && channel.size() == task.size) { "Contenido privado incompleto." }
            channel.position(0L)
            return channel
        } catch (failure: Throwable) {
            stream.close()
            throw failure
        }
    }

    fun erase() {
        check(dir.isDirectory && dir.name == task.id && dir.deleteRecursively())
    }
}

internal class VaultSession internal constructor(internal val keys: KeysetHandle) {
    private val decoder = keys.getPrimitive(registry, HybridDecrypt::class.java)

    internal fun inspect(dir: File): VaultEntry {
        val file = File(dir, "info")
        require(file.length() in 1L..MAX_VAULT_METADATA.toLong())
        val payload = decoder.decrypt(file.readBytes(), dir.name.toByteArray())
        val fields = try { payload.unpack(5, optionalLast = true) } finally { payload.wipe() }
        val cipher = fields[0].parseSecret().getPrimitive(registry, StreamingAead::class.java)
        val ext = fields[2].decodeToString()
        val task = Transfer(
            dir.name, fields[1].decodeToString(), "", Format(ext.uppercase(), "private", fields[3][0] != 0.toByte()),
            stage = Stage.DONE, progress = 100, extension = ext,
            size = fields[4].decodeToString().toLong(), privateDownload = true,
            destination = fields.getOrNull(5)?.decodeToString().orEmpty()
        )
        // Even a one-byte payload has framing overhead. Reject obvious
        // truncation without opening every media stream while listing.
        val data = File(dir, "data")
        check(task.size > 0 && data.isFile && data.length() > task.size)
        return VaultEntry(task, dir, cipher)
    }
}

// No decrypted media on disk. The service may seal a new download without the PIN,
// but it cannot use the public key to decrypt any previously stored file.
internal class VaultStorage(private val dir: File, private val alias: String) {
    private val config = AtomicFile(File(dir, "config"))
    private val random = SecureRandom()
    val ready get() = config.baseFile.exists() || File(dir, "config.bak").exists()

    private fun key(create: Boolean): SecretKey {
        val store = KeyStore.getInstance(STORE).apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        check(create) { "No está disponible la clave de este dispositivo." }
        val params = KeyGenParameterSpec.Builder(alias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256).build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, STORE).run {
            init(params)
            generateKey()
        }
    }

    /** Pending downloads must be resumable by the service while the vault stays locked.
     * Their source metadata and the independent streaming key used during
     * a pause are separately wrapped and bound to this task ID.
     * Finished files still require the PIN-protected vault session. */
    suspend fun protectTransfers(tasks: List<Transfer>): List<Transfer> = withContext(Dispatchers.IO) {
        check(ready)
        val wrapper = synchronized(writeLock) { key(false) }
        tasks.map { task ->
            ensureActive()
            require(task.privateDownload && task.stage != Stage.DONE && task.sealedInput.isEmpty())
            require(task.uri.isEmpty() && task.destination.isEmpty() && linkIn(task.url) == task.url)
            val bytes = task.encode().toString().toByteArray()
            val encrypted = try {
                wrapper.seal(bytes, pendingBinding(task.id))
            } finally { bytes.wipe() }
            Transfer(task.id, "", "", Format("", "", false), stage = task.stage,
                privateDownload = true, waitingForNetwork = task.waitingForNetwork,
                sealedInput = Base64.encodeToString(encrypted, Base64.NO_WRAP))
        }
    }

    suspend fun pendingInput(record: Transfer): Transfer = withContext(Dispatchers.IO) {
        require(record.privateDownload && record.sealedInput.isNotBlank())
        val bytes = synchronized(writeLock) { key(false) }
            .open(Base64.decode(record.sealedInput, Base64.NO_WRAP), pendingBinding(record.id))
        val task = try { Transfer.decode(JSONObject(bytes.decodeToString())) } finally { bytes.wipe() }
        require(task.privateDownload && task.id == record.id && task.stage != Stage.DONE)
        require(task.uri.isEmpty() && task.destination.isEmpty() && linkIn(task.url) == task.url)
        task.copy(stage = record.stage)
    }

    private fun pendingBinding(id: String) = "SnapSeal/Pending/1/$id".toByteArray()

    internal fun checkpoint(record: Transfer, folder: File): PrivateCheckpoint {
        require(record.privateDownload && record.stage != Stage.DONE && record.id == folder.name)
        val streams = CheckpointStreams(record.id) { synchronized(writeLock) { key(false) } }
        return PrivateCheckpoint(folder, streams)
    }

    private fun readConfig() = synchronized(writeLock) {
        key(false).open(config.readFully()).unpack(3)
    }

    private fun writeConfig(session: VaultSession, pin: CharArray, initial: Boolean) {
        val salt = ByteArray(16).also { random.nextBytes(it) }
        val wrappingKey = derive(pin, salt)
        val secret = session.keys.exportSecret()
        val sealed = try { wrappingKey.seal(secret) } finally { secret.wipe() }
        val public = TinkProtoKeysetFormat.serializeKeysetWithoutSecret(session.keys.publicKeysetHandle, registry)
        synchronized(writeLock) {
            if (initial) check(!ready && dirs().isEmpty())
            else check(readConfig()[0].contentEquals(public))
            val data = key(initial).seal(pack(public, salt, sealed))
            val out = config.startWrite()
            try {
                out.write(data)
                config.finishWrite(out)
            } catch (failure: Throwable) {
                config.failWrite(out)
                throw failure
            }
            check(config.readFully().contentEquals(data))
        }
    }

    fun create(pin: CharArray): VaultSession {
        val keys = KeysetHandle.generateNew(PredefinedHybridParameters.HPKE_X25519_HKDF_SHA256_AES_128_GCM, registry)
        return VaultSession(keys).also { writeConfig(it, pin, true) }
    }

    fun unlock(pin: CharArray): VaultSession {
        val (public, salt, sealed) = readConfig()
        val keys = derive(pin, salt).open(sealed).parseSecret()
        check(TinkProtoKeysetFormat.serializeKeysetWithoutSecret(keys.publicKeysetHandle, registry).contentEquals(public))
        return VaultSession(keys)
    }

    fun changePin(session: VaultSession, pin: CharArray) = writeConfig(session, pin, false)

    private fun dirs() = dir.listFiles().orEmpty().filter {
        it.isDirectory && runCatching { UUID.fromString(it.name).toString() == it.name }.getOrDefault(false)
    }.map { it to it.lastModified() }.sortedByDescending { it.second }.map { it.first }

    fun list(session: VaultSession): VaultListing {
        val folders = dirs()
        val entries = folders.mapNotNull { runCatching { session.inspect(it) }.getOrNull() }
        return VaultListing(entries, folders.size - entries.size)
    }

    suspend fun save(
        task: Transfer, verifyAs: VaultSession? = null, onVerified: (CopyProof) -> Unit = {},
        input: () -> InputStream
    ): String {
        // A cancellation can arrive after rename, while the result is dispatched back to the UI.
        // Only retire the temporary download or local original once this function has returned.
        var created: File? = null
        return try {
            withContext(Dispatchers.IO) {
                writeEntry(task, verifyAs, input) { file, proof ->
                    created = file
                    onVerified(proof)
                }
            }
        } catch (failure: Throwable) {
            withContext(NonCancellable + Dispatchers.IO) { created?.deleteRecursively() }
            throw failure
        }
    }

    private suspend fun writeEntry(
        task: Transfer, verifyAs: VaultSession?, input: () -> InputStream,
        committed: (File, CopyProof) -> Unit
    ): String {
        require(task.extension.length <= MAX_VAULT_METADATA && task.destination.length <= MAX_VAULT_METADATA)
        val encoder = TinkProtoKeysetFormat.parseKeysetWithoutSecret(readConfig()[0], registry)
            .getPrimitive(registry, HybridEncrypt::class.java)
        val key = KeysetHandle.generateNew(PredefinedStreamingAeadParameters.AES256_GCM_HKDF_1MB, registry)
        val cipher = key.getPrimitive(registry, StreamingAead::class.java)
        val id = UUID.randomUUID().toString()
        val aad = id.toByteArray()
        val temp = File(dir, ".$id.tmp")
        val final = File(dir, id)
        check(temp.mkdirs())
        try {
            val data = File(temp, "data")
            val digest = MessageDigest.getInstance("SHA-256")
            val length = input().use { source ->
                data.outputStream().use { raw ->
                    cipher.newEncryptingStream(raw, aad).use { stream ->
                        DigestInputStream(source, digest).copyChecked(stream, task.size)
                    }
                }
            }
            RandomAccessFile(data, "rw").use { it.fd.sync() }
            val expected = digest.digest()
            val secret = key.exportSecret()
            val meta = try {
                val fields = mutableListOf(secret, task.title.ifBlank { "Archivo privado" }.take(4096).toByteArray(),
                    task.extension.ifBlank { "bin" }.toByteArray(),
                    byteArrayOf(if (task.format.audio) 1 else 0), length.toString().toByteArray())
                if (task.destination.isNotEmpty()) fields.add(task.destination.toByteArray())
                pack(*fields.toTypedArray())
            } finally { secret.wipe() }
            val record = try { encoder.encrypt(meta, aad) } finally { meta.wipe() }
            // A background download has no unlock session to call inspect(). Enforce
            // its byte bound here too, including non-ASCII fields and envelope overhead.
            check(record.size in 1..MAX_VAULT_METADATA)
            val info = File(temp, "info")
            info.outputStream().use { it.write(record); it.fd.sync() }
            check(info.readBytes().contentEquals(record))
            // Validate the encrypted stream before allowing the caller to remove the source.
            data.inputStream().use { raw ->
                cipher.newDecryptingStream(raw, aad).use { source ->
                    DigestInputStream(source, digest).copyChecked(discardBytes, length)
                }
            }
            check(MessageDigest.isEqual(expected, digest.digest()))
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            check(!final.exists() && temp.renameTo(final))
            if (verifyAs != null) {
                try {
                    check(verifyAs.inspect(final).task.size == length)
                } catch (failure: Throwable) {
                    final.deleteRecursively()
                    throw failure
                }
            }
            committed(final, CopyProof(length, expected))
            return id
        } finally {
            if (temp.exists()) temp.deleteRecursively()
        }
    }

    companion object {
        private val writeLock = Any()
        private val discardBytes = object : OutputStream() {
            override fun write(value: Int) = Unit
            override fun write(data: ByteArray, off: Int, len: Int) = Unit
        }
    }
}

internal val Context.vaultStore get() =
    VaultStorage(File(noBackupFilesDir, "vault"), "org.snapseal.nativeapp.media.v1")

fun Context.vaultReady() = vaultStore.ready

suspend fun Context.publishPrivate(task: Transfer, file: File) {
    vaultStore.save(task.copy(size = file.length(), extension = file.extension.lowercase())) {
        file.inputStream()
    }
}
