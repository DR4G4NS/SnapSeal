package org.snapseal.nativeapp

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.provider.DocumentsContract
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** This is an edition check, not a permission grant. SAF still validates the selected tree. */
internal fun statusTreeMatches(tree: Uri, business: Boolean): Boolean {
    if (tree.scheme != "content" || tree.authority.isNullOrBlank() || !DocumentsContract.isTreeUri(tree))
        return false
    val id = runCatching { DocumentsContract.getTreeDocumentId(tree) }.getOrNull() ?: return false
    val parts = id.split('/', ':').map { it.lowercase() }
    if (parts.any { it == ".." || it == "." }) return false
    val personalFolder = "com.whatsapp" in parts || "whatsapp" in parts
    val businessFolder = "com.whatsapp.w4b" in parts || "whatsapp business" in parts
    // Some document providers expose an opaque ID. Do not infer an account from it.
    return id.isNotBlank() && if (business) !personalFolder else !businessFolder
}

/** The user explicitly chooses a source. A test fixture supplies its own local source and sink. */
internal interface StatusAccess {
    fun linked(business: Boolean): Boolean
    fun saved(business: Boolean): Map<String, Transfer>
    suspend fun read(business: Boolean): List<Transfer>
    suspend fun save(business: Boolean, items: List<Transfer>, progress: (Int) -> Unit)
    fun unlink(business: Boolean)
    fun observe(change: (Boolean) -> Unit): () -> Unit
}

internal class DeviceStatusAccess(private val activity: MainActivity) : StatusAccess {
    private val marks = activity.getSharedPreferences("saved-statuses", Context.MODE_PRIVATE)
    private fun key(business: Boolean) = if (business) "businessTree" else "statusTree"
    override fun linked(business: Boolean) = activity.prefs.contains(key(business))
    override fun saved(business: Boolean) = StatusCopies(marks, business).index(activity.files.storage.downloaded())

    override suspend fun read(business: Boolean): List<Transfer> = withContext(Dispatchers.IO) {
        val uri = activity.prefs.getString(key(business), null)?.toUri()
            ?: return@withContext emptyList()
        require(statusTreeMatches(uri, business)) { "Carpeta no disponible." }
        val tree = DocumentFile.fromTreeUri(activity, uri) ?: error("Carpeta no disponible.")
        statusItems(tree, activity.contentResolver)
    }

    override suspend fun save(business: Boolean, items: List<Transfer>, progress: (Int) -> Unit) {
        val completed = mutableListOf<Pair<Transfer, Transfer>>()
        val selectedTree = activity.prefs.getString(key(business), null)?.toUri() ?: return
        if (!statusTreeMatches(selectedTree, business)) return
        val known = saved(business)
        val pending = items.distinctBy { it.id }.filterNot { it.id in known }
        try {
            activity.files.runBatch(pending, progress) { item ->
                // A gallery may still be visible after Android has revoked or changed the tree.
                val source = item.uri.toUri()
                require(item.stage == Stage.DONE && !item.privateDownload && !item.format.audio &&
                    statusExtension(item.localName, null, null) != null)
                require(activity.prefs.getString(key(business), null) == selectedTree.toString())
                require(source.scheme == "content" && source.authority == selectedTree.authority &&
                    DocumentsContract.isTreeUri(source) &&
                    DocumentsContract.getTreeDocumentId(source) == DocumentsContract.getTreeDocumentId(selectedTree))
                val result = activity.copySharedContent(item)
                queueAddition(result)
                completed += item to result
            }
        } finally {
            // runBatch registers verified copies before propagating cancellation.
            StatusCopies(marks, business).rememberAll(completed)
        }
    }

    override fun unlink(business: Boolean) {
        val preference = key(business)
        val old = activity.prefs.getString(preference, null)
        activity.prefs.edit { remove(preference) }
        old?.let(activity.files.storage::releaseIfUnused)
    }

    override fun observe(change: (Boolean) -> Unit): () -> Unit {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            when (key) {
                "businessTree" -> change(true)
                "statusTree" -> change(false)
            }
        }
        activity.prefs.registerOnSharedPreferenceChangeListener(listener)
        return { activity.prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
}
