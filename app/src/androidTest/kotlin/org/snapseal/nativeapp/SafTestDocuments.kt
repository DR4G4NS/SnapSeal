package org.snapseal.nativeapp

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsProvider
import android.text.TextUtils
import java.io.File
import java.io.FileNotFoundException
import java.io.RandomAccessFile
import java.util.UUID
import java.util.regex.Pattern

// The owner of a grant is a separate APK and process. It cannot rely on the app's
// Kotlin runtime or app classes. Keep the provider's boundary on platform types.
internal const val SAF_TEST_APP = BuildConfig.APPLICATION_ID
internal const val SAF_TEST_AUTHORITY = "$SAF_TEST_APP.test.synthetic.documents"
internal const val SAF_TEST_CREATE = "$SAF_TEST_APP.test.NEW_SYNTHETIC_TREE"
internal const val SAF_TEST_REMOVE = "$SAF_TEST_APP.test.REMOVE_SYNTHETIC_TREE"
internal const val SAF_TEST_RW = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
private const val TOKEN = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"
private const val CHILD = "($TOKEN)_($TOKEN)"

private fun fixtureDirectory(owner: Context?, token: String?): File {
    if (owner == null || token == null || !Pattern.matches(TOKEN, token)) throw FileNotFoundException()
    val base = File(owner.cacheDir.canonicalFile, "synthetic-saf")
    val directory = File(base, token)
    if (!directory.canonicalFile.equals(directory.absoluteFile)) throw FileNotFoundException()
    return directory
}

private fun childRoot(id: String?): String? {
    if (id == null) return null
    val parts = Pattern.compile(CHILD).matcher(id)
    return if (parts.matches()) parts.group(1) else null
}

private fun resolveDocument(owner: Context?, id: String?): File {
    if (id == null) throw FileNotFoundException()
    val token = childRoot(id)
    val directory = fixtureDirectory(owner, token ?: id)
    if (!directory.isDirectory) throw FileNotFoundException()
    if (token == null) return directory
    val file = File(directory, id)
    if (!file.isFile || !file.canonicalFile.equals(file.absoluteFile)) throw FileNotFoundException()
    return file
}

// A signature-protected result activity mimics the system picker's URI grant.
// The caller cannot supply a target package, a file path, or a URI.
class SafTestGrant : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            if (!TextUtils.equals(callingPackage, SAF_TEST_APP)) return
            val token = intent.getStringExtra("token") ?: return
            val directory = fixtureDirectory(this, token)
            val tree = DocumentsContract.buildTreeDocumentUri(SAF_TEST_AUTHORITY, token)
            if (TextUtils.equals(intent.action, SAF_TEST_CREATE)) {
                if (!directory.mkdirs()) return
                val result = Intent()
                result.data = tree
                result.addFlags(SAF_TEST_RW or
                    Intent.FLAG_GRANT_PREFIX_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
                setResult(RESULT_OK, result)
            } else if (TextUtils.equals(intent.action, SAF_TEST_REMOVE)) {
                revokeUriPermission(tree, SAF_TEST_RW)
                if (directory.exists()) {
                    val files = directory.listFiles() ?: return
                    for (file in files) {
                        if (!TextUtils.equals(childRoot(file.name), token) ||
                            !resolveDocument(this, file.name).delete()) return
                    }
                    if (!directory.delete()) return
                }
                setResult(RESULT_OK)
            }
        } catch (problem: Exception) {
            setResult(RESULT_CANCELED, Intent().putExtra("error", problem.javaClass.simpleName))
        } finally {
            finish()
        }
    }
}

class SafTestDocuments : DocumentsProvider() {
    override fun onCreate() = true

    // The picker must never advertise a test drive to the device owner.
    override fun queryRoots(projection: Array<out String>?): Cursor =
        MatrixCursor(projection ?: arrayOf(DocumentsContract.Root.COLUMN_ROOT_ID))

    private fun cursor(columns: Array<out String>?) = MatrixCursor(columns ?: arrayOf(
        Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
        Document.COLUMN_FLAGS, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED
    ))

    private fun append(result: MatrixCursor, file: File) {
        val root = file.isDirectory
        val row = result.newRow()
        row.add(Document.COLUMN_DOCUMENT_ID, file.name)
        row.add(Document.COLUMN_DISPLAY_NAME, if (root) "SnapSeal SAF Test" else "Sintetico.wav")
        row.add(Document.COLUMN_MIME_TYPE, if (root) Document.MIME_TYPE_DIR else "audio/wav")
        row.add(Document.COLUMN_SIZE, if (root) 0L else file.length())
        row.add(Document.COLUMN_LAST_MODIFIED, file.lastModified())
        row.add(Document.COLUMN_FLAGS, if (root) Document.FLAG_DIR_SUPPORTS_CREATE or Document.FLAG_SUPPORTS_WRITE
            else Document.FLAG_SUPPORTS_WRITE or Document.FLAG_SUPPORTS_DELETE or Document.FLAG_SUPPORTS_RENAME)
    }

    override fun queryDocument(documentId: String?, projection: Array<out String>?): Cursor {
        val result = cursor(projection)
        append(result, resolveDocument(context, documentId))
        return result
    }

    override fun queryChildDocuments(
        parentDocumentId: String?, projection: Array<out String>?, sortOrder: String?
    ): Cursor {
        val root = fixtureDirectory(context, parentDocumentId)
        val result = cursor(projection)
        val children = root.listFiles() ?: throw FileNotFoundException()
        for (file in children) if (TextUtils.equals(parentDocumentId, childRoot(file.name))) {
            append(result, resolveDocument(context, file.name))
        }
        return result
    }

    override fun isChildDocument(parentDocumentId: String?, documentId: String?): Boolean =
        parentDocumentId != null && TextUtils.equals(parentDocumentId, childRoot(documentId))

    override fun createDocument(parentDocumentId: String?, mimeType: String?, displayName: String?): String? {
        val directory = fixtureDirectory(context, parentDocumentId)
        if (!directory.isDirectory || TextUtils.equals(mimeType, Document.MIME_TYPE_DIR)) throw FileNotFoundException()
        // Duplicate display names intentionally receive distinct document IDs.
        val id = "${parentDocumentId}_${UUID.randomUUID()}"
        if (!File(directory, id).createNewFile()) throw FileNotFoundException()
        return id
    }

    // The first write in an empty fixture is direct. Subsequent writes see a
    // rename-capable child. The two sentinel names exercise corrupt providers
    // which either retain the URI or return a different document ID on rename.
    override fun renameDocument(documentId: String?, displayName: String?): String? {
        val parent = childRoot(documentId) ?: throw FileNotFoundException()
        val original = resolveDocument(context, documentId)
        val keepId = TextUtils.equals(displayName, "FaultSameId.wav")
        val changeBytes = keepId || TextUtils.equals(displayName, "FaultNewId.wav")
        if (changeBytes) {
            val data = RandomAccessFile(original, "rw")
            try {
                val first = data.read()
                if (first < 0) throw FileNotFoundException()
                data.seek(0)
                data.write(first xor 1)
            } finally { data.close() }
        }
        if (keepId) return null
        val id = "${parent}_${UUID.randomUUID()}"
        val renamed = File(fixtureDirectory(context, parent), id)
        if (renamed.exists() || !original.renameTo(renamed)) throw FileNotFoundException()
        return id
    }

    override fun openDocument(
        documentId: String?, mode: String?, signal: CancellationSignal?
    ): ParcelFileDescriptor? {
        signal?.throwIfCanceled()
        val file = resolveDocument(context, documentId)
        if (!file.isFile || !(TextUtils.equals(mode, "r") || TextUtils.equals(mode, "w") ||
                TextUtils.equals(mode, "wt"))) throw FileNotFoundException()
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.parseMode(mode))
    }

    override fun deleteDocument(documentId: String?) {
        val file = resolveDocument(context, documentId)
        if (!file.isFile || !file.delete()) throw FileNotFoundException()
    }
}
