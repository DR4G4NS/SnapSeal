package org.snapseal.nativeapp

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.MediaStore
import androidx.core.net.toUri
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal class CopyProof(val bytes: Long, val sha256: ByteArray) {
    init { require(bytes > 0 && sha256.size == 32) }

    fun matches(other: CopyProof) = bytes == other.bytes && MessageDigest.isEqual(sha256, other.sha256)
}

/** Stream to disk or inspect a stored copy. Never load the whole file or accept a short read. */
internal suspend fun InputStream.measureCopy(
    expected: Long, output: OutputStream? = null
): CopyProof {
    val context = currentCoroutineContext()
    val hash = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(128 * 1024)
    var count = 0L
    while (true) {
        context.ensureActive()
        val read = read(buffer)
        if (read == -1) break
        check(read > 0 && (expected <= 0L || expected - count >= read)) { "No se pudo copiar el archivo completo." }
        hash.update(buffer, 0, read)
        output?.write(buffer, 0, read)
        count += read
    }
    context.ensureActive()
    check(count > 0L && (expected <= 0L || expected == count)) { "No se pudo copiar el archivo completo." }
    return CopyProof(count, hash.digest())
}

internal suspend fun ContentResolver.verifyCopy(uri: Uri, expected: CopyProof) {
    val measured = openInputStream(uri)?.use { it.measureCopy(expected.bytes) }
    check(measured != null && expected.matches(measured)) { "No se pudo comprobar la copia restaurada." }
}

internal class PublishedCopy(val uri: Uri, val proof: CopyProof)

private val documentMutation = Mutex()

internal fun availableName(requested: String, existing: Set<String>): String {
    if (requested.lowercase() !in existing) return requested
    val base = requested.substringBeforeLast('.')
    val suffix = requested.removePrefix(base)
    var count = 1
    var candidate: String
    do {
        candidate = "$base ($count)$suffix"
        count++
    } while (candidate.lowercase() in existing)
    return candidate
}

/** A provider cannot direct a rollback at a sibling that predates this operation. */
private class TreeListing(
    val ids: Set<String>, val names: Set<String>, val canRename: Boolean
)

private suspend fun ContentResolver.inspectTree(tree: Uri, omitNameOf: String? = null): TreeListing {
    val parent = DocumentsContract.getTreeDocumentId(tree)
    val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parent)
    val ids = mutableSetOf(parent)
    val names = mutableSetOf<String>()
    var canRename = tree.authority == "com.android.externalstorage.documents"
    val projection = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_FLAGS)
    query(children, projection, null, null, null)?.use { cursor ->
        check(!cursor.extras.getBoolean(DocumentsContract.EXTRA_LOADING, false))
        val context = currentCoroutineContext()
        while (cursor.moveToNext()) {
            context.ensureActive()
            val id = checkNotNull(cursor.getString(0))
            ids += id
            if (id != omitNameOf) {
                val name = cursor.getString(1)
                // A manual rename needs a complete set of sibling names.
                if (omitNameOf != null) check(!name.isNullOrBlank())
                if (name != null) names += name.lowercase()
            }
            if (cursor.getInt(2) and Document.FLAG_SUPPORTS_RENAME != 0) canRename = true
        }
    } ?: error("No se pudo leer la carpeta.")
    return TreeListing(ids, names, canRename)
}

private fun newChild(tree: Uri, item: Uri, known: TreeListing) =
    item.scheme == ContentResolver.SCHEME_CONTENT && item.authority == tree.authority &&
        DocumentsContract.isTreeUri(item) &&
        DocumentsContract.getTreeDocumentId(item) == DocumentsContract.getTreeDocumentId(tree) &&
        DocumentsContract.getDocumentId(item) !in known.ids

internal class LibraryNameConflict : Exception()

/** Validate both ends of a user-initiated rename. Only the original child may
 * retain its ID. Do not point the library at a previously existing sibling.
 */
internal suspend fun Context.renameTreeDownload(source: Transfer, title: String): Uri = withContext(Dispatchers.IO) {
    require(source.stage == Stage.DONE && !source.privateDownload)
    require(title == fileTitle(title) && source.extension.matches(Regex("[A-Za-z0-9]{1,12}")))
    val tree = source.destination.toUri()
    val uri = source.uri.toUri()
    require(tree.scheme == ContentResolver.SCHEME_CONTENT && DocumentsContract.isTreeUri(tree))
    require(uri.scheme == ContentResolver.SCHEME_CONTENT && uri.authority == tree.authority &&
        DocumentsContract.isDocumentUri(this@renameTreeDownload, uri) && DocumentsContract.isTreeUri(uri))
    val directory = DocumentsContract.getTreeDocumentId(tree)
    val id = DocumentsContract.getDocumentId(uri)
    require(DocumentsContract.getTreeDocumentId(uri) == directory && id != directory)
    val target = "$title.${source.extension}"
    documentMutation.withLock {
        check(contentResolver.persistedUriPermissions.any {
            it.uri == tree && it.isReadPermission && it.isWritePermission
        })
        val before = contentResolver.inspectTree(tree, omitNameOf = id)
        check(id in before.ids)
        if (target.lowercase() in before.names) throw LibraryNameConflict()
        currentCoroutineContext().ensureActive()
        val renamed = checkNotNull(DocumentsContract.renameDocument(contentResolver, uri, target))
        check(renamed == uri || newChild(tree, renamed, before))
        renamed
    }
}

private class Publication(
    private val resolver: ContentResolver, private val tree: Uri?, private val name: String, private val mime: String
) {
    private var created: Uri? = null
    var temporary = false
        private set

    suspend fun start(): Uri {
        val directory = tree
        if (directory == null) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/SnapSeal")
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            return checkNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)) {
                "No se pudo crear el archivo de destino."
            }.also { created = it }
        }
        require(directory.scheme == "content" && DocumentsContract.isTreeUri(directory))
        check(resolver.persistedUriPermissions.any {
            it.uri == directory && it.isReadPermission && it.isWritePermission
        }) { "Selecciona de nuevo la carpeta de destino en Ajustes." }
        return documentMutation.withLock {
            val listing = resolver.inspectTree(directory)
            val root = DocumentsContract.buildDocumentUriUsingTree(
                directory, DocumentsContract.getTreeDocumentId(directory))
            temporary = listing.canRename
            val proposed = if (temporary) "SnapSeal-${UUID.randomUUID()}.${name.substringAfterLast('.')}"
                else availableName(name, listing.names)
            currentCoroutineContext().ensureActive()
            val uri = DocumentsContract.createDocument(resolver, root, mime, proposed)
                ?: error("No se pudo crear el archivo de destino.")
            // Until validation succeeds, neither write to this URI nor remove it.
            check(newChild(directory, uri, listing))
            created = uri
            uri
        }
    }

    suspend fun commit(): Uri {
        val uri = checkNotNull(created)
        currentCoroutineContext().ensureActive()
        val directory = tree
        if (directory == null) {
            val values = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            check(resolver.update(uri, values, null, null) == 1) { "No se pudo guardar el archivo." }
            return uri
        }
        if (!temporary) return uri
        return documentMutation.withLock {
            val latest = resolver.inspectTree(directory)
            val finalName = availableName(name, latest.names)
            currentCoroutineContext().ensureActive()
            val result = DocumentsContract.renameDocument(resolver, uri, finalName)
                ?: error("No se pudo guardar el archivo.")
            if (result != uri) {
                // A failed identity check must not remove an unrelated document.
                created = null
                check(newChild(directory, result, latest))
                created = result
            }
            result
        }
    }

    fun rollback() {
        val uri = created ?: return
        if (tree == null) resolver.delete(uri, null, null)
        else DocumentsContract.deleteDocument(resolver, uri)
    }
}

/** Write once and verify the newly opened destination before publishing it.
 * SAF providers without rename support may display the file while it is copied.
 */
internal suspend fun Context.publishCheckedMedia(
    name: String, mime: String, destination: String, bytes: Long,
    digest: ByteArray? = null, stream: () -> InputStream
): PublishedCopy = writeCheckedMedia(name, mime, destination, bytes, digest, false, stream)

// SAF may implement rename by copying to a new document, or rewriting the old
// one. Before retiring a source, also verify the final document through its
// published URI. Ordinary downloads have no source to retire and pay no extra read.
internal suspend fun Context.publishRecoverableCopy(
    name: String, mime: String, destination: String, bytes: Long,
    digest: ByteArray? = null, stream: () -> InputStream
): PublishedCopy = writeCheckedMedia(name, mime, destination, bytes, digest, true, stream)

private suspend fun Context.writeCheckedMedia(
    name: String, mime: String, destination: String, bytes: Long,
    digest: ByteArray?, recheckRename: Boolean, stream: () -> InputStream
): PublishedCopy {
    val publication = Publication(contentResolver, destination.takeIf { it.isNotEmpty() }?.toUri(), name, mime)
    try {
        return withContext(Dispatchers.IO) {
            val pending = publication.start()
            val proof = stream().use { input ->
                contentResolver.openOutputStream(pending, "w")?.use { output ->
                    input.measureCopy(bytes, output)
                } ?: error("No se pudo escribir el archivo.")
            }
            check(digest == null || MessageDigest.isEqual(proof.sha256, digest)) {
                "No se pudo comprobar la copia restaurada."
            }
            contentResolver.verifyCopy(pending, proof)
            val published = publication.commit()
            if (recheckRename && publication.temporary) contentResolver.verifyCopy(published, proof)
            PublishedCopy(published, proof)
        }
    } catch (failure: Throwable) {
        withContext(NonCancellable + Dispatchers.IO) { runCatching { publication.rollback() } }
        throw failure
    }
}

internal suspend fun Context.publishVerifiedOutput(
    title: String, file: File, destination: String = ""
): String {
    val mime = mediaExtensionMime(file.extension) ?: "application/octet-stream"
    val name = "${fileTitle(title)}.${file.extension}"
    return publishCheckedMedia(name, mime, destination, file.length(), stream = file::inputStream).uri.toString()
}

internal suspend fun Context.publishLocal(
    source: Transfer, original: Boolean = false, digest: ByteArray? = null, stream: () -> InputStream
): Transfer {
    val ext = source.extension.lowercase().takeIf { it.matches(Regex("[a-z0-9]{2,8}")) } ?: "bin"
    val name = "${fileTitle(source.title.localDisplayName())}.$ext"
    val destination = if (original) source.destination else ""
    require(destination.isEmpty() || localDocumentUri(destination, tree = true))
    val result = publishRecoverableCopy(name, source.mime, destination, source.size, digest, stream)
    return source.localRecord(UUID.randomUUID().toString(), result.proof.bytes, result.uri.toString(), ext, destination)
}
