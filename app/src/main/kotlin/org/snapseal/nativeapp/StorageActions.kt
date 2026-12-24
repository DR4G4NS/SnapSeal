package org.snapseal.nativeapp

import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.DocumentsContract
import android.view.*
import android.widget.*
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.*
import java.io.File
import java.util.UUID


class StorageActions(private val owner: MainActivity) {
    private lateinit var video: ActivityResultLauncher<Array<String>>
    private lateinit var folder: ActivityResultLauncher<Uri?>
    private lateinit var whatsApp: ActivityResultLauncher<Uri?>
    private lateinit var business: ActivityResultLauncher<Uri?>
    private lateinit var youtubeCsv: ActivityResultLauncher<Array<String>>

    fun register(): Unit = with(owner) {
        video = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri == null || uri.scheme != "content") return@registerForActivityResult
            lifecycleScope.launch {
                val entry = withContext(Dispatchers.IO) {
                    runCatching {
                        val file = DocumentFile.fromSingleUri(owner, uri) ?: return@runCatching null
                        val name = file.name.orEmpty()
                        val ext = name.substringAfterLast('.', "").lowercase()
                        val type = file.type.orEmpty()
                        Transfer(UUID.randomUUID().toString(), fileTitle(name.substringBeforeLast('.')), "",
                            Format(ext.uppercase(), "", type.startsWith("audio/")), stage = Stage.DONE,
                            uri = uri.toString(), size = file.length(), extension = ext)
                    }.getOrNull()
                }
                if (entry != null) mediaTools(entry) else message("No se pudo abrir el archivo.")
            }
        }
        folder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            if (uri != null) lifecycleScope.launch {
                val name = withContext(Dispatchers.IO) {
                    runCatching {
                        val root = DocumentFile.fromTreeUri(owner, uri)
                        check(root != null && root.canWrite())
                        contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or
                            Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                        root.name ?: uiText("Carpeta seleccionada")
                    }.getOrNull()
                }
                if (name == null) return@launch message("No hay permiso de escritura en esa carpeta.")
                prefs.edit { putString("saveTree", uri.toString()); putString("saveName", name) }
                message(uiFormat("Las nuevas descargas se guardarán en {0}", name))
            }
        }
        fun status(key: String) = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            if (uri != null) lifecycleScope.launch {
                val tree = withContext(Dispatchers.IO) {
                    runCatching {
                        if (!statusTreeMatches(uri, key == "businessTree")) return@runCatching null
                        val root = DocumentFile.fromTreeUri(owner, uri) ?: return@runCatching null
                        val valid = root.statusFolder() ?: return@runCatching null
                        if (!valid.isDirectory || !valid.canRead()) return@runCatching null
                        contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        uri.toString()
                    }.getOrNull()
                }
                if (tree == null) message("Selecciona la carpeta Media de WhatsApp o .Statuses.")
                else {
                    val previous = prefs.getString(key, "").orEmpty()
                    prefs.edit { putString(key, tree) }
                    if (previous.isNotEmpty() && previous != tree) files.storage.releaseIfUnused(previous)
                    message("Carpeta de estados vinculada")
                }
            }
        }
        whatsApp = status("statusTree")
        business = status("businessTree")
        youtubeCsv = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null && uri.scheme == "content" && uri.authority != "$packageName.apk") {
                reviewYoutubeExport(uri)
            }
        }
    }

    internal fun pickYoutubeExport() {
        runCatching { youtubeCsv.launch(arrayOf("text/csv", "text/comma-separated-values",
            "application/csv", "application/vnd.ms-excel", "text/plain")) }
            .onFailure { owner.message("No hay un selector de archivos disponible.") }
    }

    fun audioSource() {
        runCatching { video.launch(arrayOf("video/*", "audio/*")) }
            .onFailure { owner.message("No hay un selector de archivos disponible.") }
    }
    fun destination() {
        val last = owner.prefs.getString("saveTree", null)?.toUri()
        runCatching { folder.launch(last) }.onFailure { owner.message("No se pudo abrir el selector de carpetas.") }
    }
    fun statuses(work: Boolean) {
        val pkg = if (work) "com.whatsapp.w4b" else "com.whatsapp"
        val label = if (work) "WhatsApp Business" else "WhatsApp"
        val uri = DocumentsContract.buildDocumentUri("com.android.externalstorage.documents",
            "primary:Android/media/$pkg/$label/Media")
        val launcher = if (work) business else whatsApp
        runCatching { launcher.launch(uri) }.onFailure { owner.message("No se pudo abrir el selector de carpetas.") }
    }
}

internal fun DocumentFile.statusFolder(): DocumentFile? = when (name) {
    ".Statuses" -> this
    "Media" -> findFile(".Statuses")
    "WhatsApp", "WhatsApp Business" -> findFile("Media")?.findFile(".Statuses")
    else -> null
}

internal suspend fun <T> Context.inScratch(work: suspend (File) -> T): T {
    val folder = File(cacheDir, "conversion/${UUID.randomUUID()}")
    try {
        withContext(Dispatchers.IO) { check(folder.mkdirs()) }
        return work(folder)
    } finally {
        withContext(Dispatchers.IO + NonCancellable) { folder.deleteRecursively() }
    }
}

internal suspend fun Context.importOutput(name: String, file: File, audio: Boolean): Transfer {
    val path = prefs.getString("saveTree", "").orEmpty()
    val uri = publishOutput(name, file, path)
    val entry = Transfer(UUID.randomUUID().toString(), fileTitle(name), "",
        Format(file.extension.uppercase(), "", audio), Stage.DONE, 100, uri = uri, size = file.length(),
        extension = file.extension, destination = path)
    withContext(NonCancellable + Dispatchers.Main.immediate) { app.queue.registerLocal(entry) }
    return entry
}

internal suspend fun Context.downloadCover(clip: Clip): Transfer = inScratch { dir ->
    val image = withContext(Dispatchers.IO) {
        require(linkIn(clip.cover) == clip.cover)
        val bandwidth = app.engine.bandwidth
        val connection = imageConnection(clip.cover)
        val raw = File(dir, "source")
        try {
            val max = 16 * 1024 * 1024
            check(connection.contentLengthLong <= max) { "Portada demasiado grande." }
            connection.inputStream.use { input ->
                raw.outputStream().use { output ->
                    val buffer = ByteArray(32768)
                    var total = 0
                    while (true) {
                        ensureActive()
                        val n = input.read(buffer, 0, minOf(buffer.size, bandwidth.readSize))
                        if (n < 0) break
                        bandwidth.consume(n)
                        total += n
                        check(total <= max) { "Portada demasiado grande." }
                        output.write(buffer, 0, n)
                    }
                }
            }
        } finally { connection.disconnect() }
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(raw.path, opts)
        check(opts.outWidth > 0 && opts.outHeight > 0)
        val ext = when (opts.outMimeType) {
            "image/jpeg" -> "jpg"
            "image/png" -> "png"
            "image/webp" -> "webp"
            "image/avif" -> "avif"
            "image/gif" -> "gif"
            else -> error("Tipo de imagen no compatible.")
        }
        File(dir, "cover.$ext").also { check(raw.renameTo(it)) }
    }
    importOutput(clip.title, image, false)
}

fun MainActivity.saveCover(clip: Clip) {
    val body = column().apply {
        put(heading("Guardando portada"), full, 48)
        put(loading(100))
    }
    var job: Job? = null
    sheet(body, pill("Cancelar", false) { pop() }) { job?.cancel() }
    job = lifecycleScope.launch {
        try {
            downloadCover(clip)
            pop()
            message("Portada guardada en Mis archivos")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            pop()
            message(e.userMessage())
        }
    }
}
