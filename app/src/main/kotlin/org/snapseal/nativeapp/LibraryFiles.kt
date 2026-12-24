package org.snapseal.nativeapp

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.util.LruCache
import android.util.Size
import android.webkit.MimeTypeMap
import android.widget.ImageView
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.lifecycle.lifecycleScope
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

data class LocalMetadata(
    val title: String = "", val artist: String = "", val album: String = "",
    val durationMs: Long = 0L, val dimensions: String = "", val bitrate: Long = 0L
)

private val metadata = LruCache<String, LocalMetadata>(192)
private val covers = object : LruCache<String, Bitmap>(12 * 1024 * 1024) {
    override fun sizeOf(key: String, value: Bitmap) = value.byteCount
}
private val libraryIO = Dispatchers.IO.limitedParallelism(3)

suspend fun Context.localMetadata(task: Transfer): LocalMetadata {
    metadata.get(task.uri)?.let { return it }
    val empty = LocalMetadata(title = task.title)
    if (task.image || task.uri.isBlank()) return empty
    return withContext(libraryIO) {
        runCatching {
            val reader = MediaMetadataRetriever()
            try {
                reader.setDataSource(this@localMetadata, task.uri.toUri())
                fun tag(key: Int) = reader.extractMetadata(key).orEmpty()
                val width = tag(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                val height = tag(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                val info = LocalMetadata(
                    tag(MediaMetadataRetriever.METADATA_KEY_TITLE).ifBlank { task.title },
                    tag(MediaMetadataRetriever.METADATA_KEY_ARTIST),
                    tag(MediaMetadataRetriever.METADATA_KEY_ALBUM),
                    tag(MediaMetadataRetriever.METADATA_KEY_DURATION).toLongOrNull() ?: 0,
                    if (width.isEmpty() || height.isEmpty()) "" else "$width × $height",
                    (tag(MediaMetadataRetriever.METADATA_KEY_BITRATE).toLongOrNull() ?: 0L) / 1000L
                )
                metadata.put(task.uri, info)
                info
            } finally {
                reader.release()
            }
        }.getOrDefault(empty)
    }
}

internal fun forgetMetadata(uri: String) {
    metadata.remove(uri)
    covers.remove(uri)
}

// Many SAF providers support reads but do not implement getDocumentThumbnail().
private fun Context.readCover(task: Transfer, pixels: Int): Bitmap? = when {
    task.format.audio -> embeddedArt(task)
    task.image -> {
        val source = ImageDecoder.createSource(contentResolver, task.uri.toUri())
        ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            val side = maxOf(info.size.width, info.size.height)
            if (side > pixels) decoder.setTargetSampleSize((side + pixels - 1) / pixels)
        }
    }
    else -> {
        val metadata = MediaMetadataRetriever()
        try {
            metadata.setDataSource(this, task.uri.toUri())
            metadata.getScaledFrameAtTime(-1L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, pixels, pixels)
        } finally { metadata.release() }
    }
}

internal fun MainActivity.loadArt(
    task: Transfer, into: ImageView, side: Int = 80, details: ((LocalMetadata) -> Unit)? = null
): Job {
    into.setImageBitmap(null)
    return lifecycleScope.launch {
        val bitmap = covers.get(task.uri) ?: withContext(libraryIO) {
            runCatching {
                val pixels = dp(side).coerceIn(120, 640)
                val thumbnail = runCatching {
                    contentResolver.loadThumbnail(task.uri.toUri(), Size(pixels, pixels), null)
                }.getOrNull() ?: readCover(task, pixels)
                thumbnail?.also { covers.put(task.uri, it) }
            }.getOrNull()
        }
        if (bitmap != null) into.setImageBitmap(bitmap)
        if (details != null) details(localMetadata(task))
    }
}

internal val Transfer.kindIcon get() = when {
    image -> R.drawable.lib_photo
    format.audio -> R.drawable.ic_music
    else -> R.drawable.ic_video
}

internal val Transfer.localName get() = if (extension.isBlank()) title else "$title.$extension"
internal fun mediaExtensionMime(extension: String): String? {
    val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension.lowercase())
    // Some Android versions omit the audiobook suffix or type it as generic binary.
    if (extension.equals("m4b", true) && mime?.startsWith("audio/") != true) return "audio/mp4"
    if (extension.equals("ogv", true) && mime?.startsWith("video/") != true) return "video/ogg"
    return mime
}

internal val Transfer.mime: String get() = mediaExtensionMime(extension) ?: when {
    image -> "image/jpeg"
    format.audio -> "audio/mpeg"
    else -> "video/mp4"
}

internal fun Transfer.matchesKind(filter: Int) = when (filter) {
    1 -> !image && !format.audio
    2 -> format.audio
    3 -> image
    else -> true
}

internal fun fileCount(total: Int) = if (total == 1) "1 archivo" else "$total archivos"

internal data class LocalFolder(val uri: String, val title: String)
internal data class FolderPage(val folders: List<LocalFolder>, val files: List<Transfer>)

private val suffix = Regex("[a-z0-9]{2,8}")
private val mediaTypes = listOf("image/", "video/", "audio/")

internal fun document(uri: Uri, name: String, contentType: String, bytes: Long): Transfer? {
    // A temporary share can be played or copied without becoming a persisted link.
    if (uri.scheme != "content" || uri.authority.isNullOrBlank()) return null
    val mime = contentType.substringBefore(';').trim().lowercase()
    val provided = name.substringAfterLast('.', "").lowercase().takeIf(suffix::matches).orEmpty()
    val map = MimeTypeMap.getSingleton()
    val guessed = mediaExtensionMime(provided).orEmpty()
    val kind = if (mime.isEmpty() || mime == "application/octet-stream") guessed else mime
    val type = mediaTypes.firstOrNull { kind.startsWith(it) } ?: return null
    // A provider may offer a photo as "123.bin", an audio file with an
    // unrelated suffix or no extension at all. Keep valid local aliases.
    val ext = if (guessed.startsWith(type)) provided else
        map.getExtensionFromMimeType(kind)?.takeIf(suffix::matches) ?: provided
    val title = if (provided.isNotEmpty() && (provided == ext || provided in listOf("bin", "dat") ||
        mediaTypes.any { guessed.startsWith(it) })) name.dropLast(provided.length + 1) else name
    return Transfer(UUID.nameUUIDFromBytes(uri.toString().toByteArray()).toString(),
        title.localDisplayName(), "", Format(ext.uppercase(), "local", kind.startsWith("audio/")),
        stage = Stage.DONE, progress = 100, uri = uri.toString(), size = bytes.coerceAtLeast(0), extension = ext)
}

internal class LibraryFiles(private val context: Context) {
    private val prefs = context.getSharedPreferences("library-links", Context.MODE_PRIVATE)
    private val resolver get() = context.contentResolver
    private val queue get() = context.app.queue
    // Rewrite legacy or malformed rows on first access, not on every startup.
    private fun <T> loadRows(
        name: String, decode: (JSONObject) -> T?, key: (T) -> String, encode: (T) -> JSONObject
    ): List<T> {
        val raw = try {
            prefs.getString(name, null) ?: return emptyList()
        } catch (_: ClassCastException) {
            prefs.edit { remove(name) }
            return emptyList()
        }
        val array = runCatching { JSONArray(raw) }.getOrNull()
        val keys = HashSet<String>()
        var rewrite = array == null
        val rows = ArrayList<T>(array?.length() ?: 0)
        for (i in 0 until (array?.length() ?: 0)) {
            val row = array?.optJSONObject(i)
            if (row == null) {
                rewrite = true
                continue
            }
            val item = runCatching { decode(row) }.getOrNull()
            if (item == null || !keys.add(key(item))) {
                rewrite = true
                continue
            }
            rows.add(item)
            if (!rewrite) {
                val clean = encode(item)
                if (row.length() != clean.length() ||
                    clean.keys().asSequence().any { !row.has(it) || row.optString(it) != clean.optString(it) }) rewrite = true
            }
        }
        if (rewrite) saveRows(name, rows, encode)
        return rows
    }

    private fun <T> saveRows(name: String, items: List<T>, encode: (T) -> JSONObject) {
        prefs.edit {
            if (items.isEmpty()) remove(name)
            else putString(name, JSONArray().apply { items.forEach { put(encode(it)) } }.toString())
        }
    }

    private fun folderRow(folder: LocalFolder) = JSONObject().put("uri", folder.uri).put("name", folder.title)
    private fun readFolder(row: JSONObject): LocalFolder? {
        val uri = row.getString("uri")
        if (!localDocumentUri(uri, tree = true)) return null
        return LocalFolder(uri, row.getString("name").localDisplayName())
    }

    fun scrubLocalLinks() {
        linked
        folders
    }

    // Opening the active queue or reviewing a saved status needs transfers
    // only. Avoid decoding links and folder metadata on those paths.
    private var loadedLinks: List<Transfer>? = null
    private var loadedFolders: List<LocalFolder>? = null
    var linked: List<Transfer>
        get() = loadedLinks ?: loadRows("linked", ::readLocalLink, Transfer::uri, Transfer::encodeLocalLink)
            .also { loadedLinks = it }
        private set(value) { loadedLinks = value }
    var folders: List<LocalFolder>
        get() = loadedFolders ?: loadRows("trees", ::readFolder, LocalFolder::uri, ::folderRow)
            .also { loadedFolders = it }
        private set(value) { loadedFolders = value }

    val transfers = LibraryTransfers()
    fun downloaded(): List<Transfer> = transfers.read(queue.items.value).downloaded

    private val sources = LibrarySources()
    fun all(): List<Transfer> = sources.read(downloaded(), linked)
    private var indexedQueue: List<Transfer>? = null
    private var ownedRows = emptyMap<String, Transfer>()
    private var indexedLinks: List<Transfer>? = null
    private var linkUris = emptySet<String>()

    private fun current(item: Transfer): Transfer? {
        if (item.stage != Stage.DONE || item.privateDownload || item.sealedInput.isNotEmpty()) return null
        val rows = downloaded()
        if (indexedQueue !== rows) {
            ownedRows = rows.associateBy { it.id }
            indexedQueue = rows
        }
        return ownedRows[item.id]?.takeIf {
            it.uri == item.uri && it.destination == item.destination && it.sealedInput.isEmpty()
        }
    }

    fun owned(item: Transfer) = current(item) != null

    fun origin(item: Transfer): String? {
        if (!context.prefs.getBoolean("sourceHistory", true)) return null
        val live = current(item) ?: return null
        if (!item.sameRemoval(live) || live.format.playlistIndex < 0) return null
        return live.url.takeIf { it.isNotBlank() && linkIn(it) == it && shareablePage(it) }
    }

    fun linked(item: Transfer): Boolean {
        if (indexedLinks !== linked) {
            linkUris = linked.mapTo(hashSetOf()) { it.uri }
            indexedLinks = linked
        }
        return item.uri in linkUris
    }

    private fun saveLinks(items: List<Transfer>) {
        linked = items
        saveRows("linked", items, Transfer::encodeLocalLink)
    }

    fun link(items: List<Transfer>) {
        val known = downloaded().mapTo(hashSetOf()) { it.uri }
        val local = items.asSequence().mapNotNull(Transfer::asLocalLink)
        saveLinks((local + linked.asSequence()).filter { known.add(it.uri) }.toList())
    }

    fun unlinkAll(uris: Set<String>) {
        if (uris.isEmpty()) return
        saveLinks(linked.filterNot { it.uri in uris })
        // Links that are children of an authorised folder share the tree's grant.
        val attached = queue.items.value.mapTo(hashSetOf()) { it.uri }
        for (uri in uris) {
            forgetMetadata(uri)
            if (uri !in attached && !DocumentsContract.isTreeUri(uri.toUri())) {
                runCatching { resolver.releasePersistableUriPermission(uri.toUri(), Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            }
        }
    }

    fun register(folder: LocalFolder) {
        require(localDocumentUri(folder.uri, tree = true))
        val local = folder.copy(title = folder.title.localDisplayName())
        folders = (listOf(local) + folders).distinctBy { it.uri }
        saveTrees()
    }

    private fun saveTrees() = saveRows("trees", folders, ::folderRow)

    fun remove(folder: LocalFolder) {
        folders = folders.filterNot { it.uri == folder.uri }
        saveTrees()
        val tree = folder.uri.toUri()
        val removed = linked.filter {
            val uri = it.uri.toUri()
            uri.authority == tree.authority && DocumentsContract.isTreeUri(uri)
                && DocumentsContract.getTreeDocumentId(uri) == DocumentsContract.getTreeDocumentId(tree)
        }.map { it.uri }.toSet()
        saveLinks(linked.filterNot { it.uri in removed })
        context.playlists.forget(removed)
        removed.forEach(::forgetMetadata)
        releaseIfUnused(folder.uri)
    }

    internal fun releaseIfUnused(uri: String) {
        // The same tree may still be in use by Downloads or WhatsApp status imports.
        if (listOf("saveTree", "statusTree", "businessTree").any { context.prefs.getString(it, "") == uri } ||
            folders.any { it.uri == uri } || queue.items.value.any { it.destination == uri } ||
            linked.any { it.uri == uri || it.uri.startsWith("$uri/") }) return
        // Keep a writable destination available to restore items still in Trash or Vault.
        if (resolver.persistedUriPermissions.any { it.uri.toString() == uri && it.isWritePermission }) return
        runCatching { resolver.releasePersistableUriPermission(uri.toUri(), Intent.FLAG_GRANT_READ_URI_PERMISSION) }
    }

    suspend fun bind(uri: Uri, persist: Boolean = true): Transfer? = withContext(Dispatchers.IO) {
        if (uri.scheme != "content" || uri.authority.isNullOrBlank() || uri.authority == "${context.packageName}.apk" ||
            persist && !localDocumentUri(uri.toString())) return@withContext null
        val item = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
            null, null, null)?.use { cursor ->
            if (!cursor.moveToFirst()) return@use null
            val name = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            val size = cursor.getColumnIndex(OpenableColumns.SIZE)
            document(uri, if (name < 0) "" else cursor.getString(name).orEmpty(),
                resolver.getType(uri).orEmpty(), if (size < 0 || cursor.isNull(size)) 0L else cursor.getLong(size))
        }
        if (persist && item != null) resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        item
    }

    suspend fun bindTree(uri: Uri): LocalFolder = withContext(Dispatchers.IO) {
        require(localDocumentUri(uri.toString(), tree = true) && DocumentsContract.isTreeUri(uri))
        val document = DocumentsContract.buildDocumentUriUsingTree(uri, DocumentsContract.getTreeDocumentId(uri))
        val name = resolver.query(document, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: error("Carpeta no accesible")
        resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        LocalFolder(uri.toString(), name.localDisplayName())
    }

    suspend fun list(folder: LocalFolder): FolderPage = withContext(Dispatchers.IO) {
        val tree = folder.uri.toUri()
        val id = if (DocumentsContract.isDocumentUri(context, tree)) DocumentsContract.getDocumentId(tree)
            else DocumentsContract.getTreeDocumentId(tree)
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, id)
        val projection = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE)
        val folders = mutableListOf<LocalFolder>()
        val media = mutableListOf<Transfer>()
        resolver.query(children, projection, null, null, null)?.use { rows ->
            while (rows.moveToNext()) {
                ensureActive()
                val child = DocumentsContract.buildDocumentUriUsingTree(tree, rows.getString(0))
                val name = rows.getString(1).orEmpty().localDisplayName()
                val mime = rows.getString(2).orEmpty()
                if (mime == DocumentsContract.Document.MIME_TYPE_DIR) folders += LocalFolder(child.toString(), name)
                else document(child, name, mime, rows.getLong(3))?.let { media += it }
            }
        } ?: error("No se pudo leer la carpeta")
        FolderPage(folders.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.title }),
            LibraryOrder.ALPHABETICAL.applyTo(media))
    }
}

internal suspend fun InputStream.copyChecked(
    destination: OutputStream, size: Long = 0L, progress: ((Long) -> Unit)? = null
): Long {
    val buffer = ByteArray(128 * 1024)
    var total = 0L
    while (true) {
        currentCoroutineContext().ensureActive()
        val count = read(buffer)
        if (count == -1) break
        check(count > 0 && (size <= 0 || size - total >= count)) { "No se pudo copiar el archivo completo." }
        destination.write(buffer, 0, count)
        total += count
        progress?.invoke(total)
    }
    currentCoroutineContext().ensureActive()
    check(total > 0 && (size <= 0 || total == size)) { "No se pudo copiar el archivo completo." }
    return total
}


