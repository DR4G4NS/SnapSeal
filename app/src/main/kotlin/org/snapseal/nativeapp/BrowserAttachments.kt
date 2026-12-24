package org.snapseal.nativeapp

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Process
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.text.format.Formatter
import android.view.View
import android.view.ViewGroup
import android.webkit.WebChromeClient.FileChooserParams
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickMultipleVisualMedia
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import androidx.lifecycle.lifecycleScope
import java.net.URI
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val MAX_ATTACHMENTS = 10

private val webVisualTypes = mapOf(
    "image/jpeg" to setOf("jpg", "jpeg", "jfif", "jpe"), "image/png" to setOf("png"),
    "image/webp" to setOf("webp"), "image/gif" to setOf("gif"),
    "image/heic" to setOf("heic"), "image/heif" to setOf("heif"),
    "image/avif" to setOf("avif"), "image/bmp" to setOf("bmp"),
    "video/mp4" to setOf("mp4", "m4v"), "video/webm" to setOf("webm"),
    "video/3gpp" to setOf("3gp"), "video/quicktime" to setOf("mov"),
    "video/x-matroska" to setOf("mkv"), "video/mpeg" to setOf("mpeg", "mpg")
)

internal data class BrowserAttachmentSpec(val types: Set<String>, val multiple: Boolean) {
    val limit get() = if (multiple) MAX_ATTACHMENTS else 1
    fun pickerType() = when {
        types.size == 1 -> PickVisualMedia.SingleMimeType(types.single())
        types.all { it.startsWith("image/") } -> PickVisualMedia.ImageOnly
        types.all { it.startsWith("video/") } -> PickVisualMedia.VideoOnly
        else -> PickVisualMedia.ImageAndVideo
    }
}

/** A wildcard may ask for anything. Even then the picker can supply visual media only. */
internal fun browserAttachmentSpec(
    raw: List<String>, mode: Int, capture: Boolean
): BrowserAttachmentSpec? {
    if (capture || mode !in setOf(FileChooserParams.MODE_OPEN, FileChooserParams.MODE_OPEN_MULTIPLE))
        return null
    val accepted = raw.flatMap { it.split(',') }.map { it.trim().lowercase() }.filter { it.isNotBlank() }
    val allowed = webVisualTypes.filter { (mime, extensions) ->
        accepted.isEmpty() || accepted.any { token ->
            token == "*/*" || token == mime || token == mime.substringBefore('/') + "/*" ||
                token.startsWith('.') && token.drop(1) in extensions
        }
    }.keys
    if (allowed.isEmpty()) return null
    return BrowserAttachmentSpec(allowed, mode == FileChooserParams.MODE_OPEN_MULTIPLE)
}

internal data class BrowserAttachment(val uri: Uri, val name: String, val mime: String, val size: Long?)

/** Do not offer an installer or a document disguised by a provider as visual media. */
internal fun browserAttachmentName(name: String, mime: String): Boolean {
    val extensions = webVisualTypes[mime] ?: return false
    if (name.isBlank() || name.length > 255 || name.any { it == '/' || it == '\\' ||
            it.isISOControl() || it.category == CharCategory.FORMAT }) return false
    return '.' !in name || name.substringAfterLast('.').lowercase() in extensions
}

internal fun pickerUriAllowed(uri: Uri, packageName: String): Boolean {
    val authority = uri.authority?.lowercase() ?: return false
    return uri.scheme == "content" && authority.isNotBlank() && '@' !in authority &&
        authority != packageName && !authority.startsWith("$packageName.") &&
        !uri.path.isNullOrBlank() && !DocumentsContract.isTreeUri(uri)
}

/** Only look up metadata of an item explicitly granted to this process by the picker. */
private fun Context.describeAttachment(uri: Uri): BrowserAttachment? {
    if (checkUriPermission(uri, Process.myPid(), Process.myUid(), Intent.FLAG_GRANT_READ_URI_PERMISSION) !=
        PackageManager.PERMISSION_GRANTED) return null
    val type = contentResolver.getType(uri)?.lowercase() ?: return null
    if (type !in webVisualTypes) return null
    val columns = arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
    return contentResolver.query(uri, columns, null, null, null)?.use { result ->
        if (!result.moveToFirst()) return@use null
        val name = result.getString(0)?.trim() ?: return@use null
        if (!browserAttachmentName(name, type)) return@use null
        val size = if (result.isNull(1)) null else result.getLong(1)
        if (size == 0L) return@use null
        BrowserAttachment(uri, name, type, size?.takeIf { it > 0 })
    }
}

internal fun interface BrowserMediaPicker {
    fun open(spec: BrowserAttachmentSpec, result: (List<Uri>) -> Unit): () -> Unit
}

/** The platform photo picker or its document fallback. Never request camera, gallery or tree access. */
private class AndroidBrowserMediaPicker(private val activity: MainActivity) : BrowserMediaPicker {
    override fun open(spec: BrowserAttachmentSpec, result: (List<Uri>) -> Unit): () -> Unit {
        val request = PickVisualMediaRequest(spec.pickerType())
        val many = if (spec.multiple) PickMultipleVisualMedia(spec.limit) else null
        val single = PickVisualMedia()
        val intent = (many?.createIntent(activity, request) ?: single.createIntent(activity, request))
            .putExtra(Intent.EXTRA_LOCAL_ONLY, true)
        val launcher = activity.activityResultRegistry.register("browser-media-" + UUID.randomUUID(),
            StartActivityForResult()) { response ->
            val selected = runCatching {
                many?.parseResult(response.resultCode, response.data)
                    ?: listOfNotNull(single.parseResult(response.resultCode, response.data))
            }.getOrDefault(emptyList())
            result(selected)
        }
        try {
            launcher.launch(intent)
        } catch (error: Exception) {
            launcher.unregister()
            throw error
        }
        return { launcher.unregister() }
    }
}

/** Each file input has one reply and is valid only for the same active document. */
internal class BrowserAttachments(
    private val activity: MainActivity,
    private val picker: BrowserMediaPicker = AndroidBrowserMediaPicker(activity),
    private val describe: (Uri) -> BrowserAttachment? = { activity.describeAttachment(it) }
) {
    private class Request(
        val origin: String, val spec: BrowserAttachmentSpec, val current: () -> Boolean,
        val respond: (Array<Uri>?) -> Unit
    ) {
        var stopPicker: (() -> Unit)? = null
        var reading: Job? = null
        var waiting = false
        var prompt: View? = null
    }

    private var pending: Request? = null

    fun choose(
        page: String, spec: BrowserAttachmentSpec, current: () -> Boolean, respond: (Array<Uri>?) -> Unit
    ) {
        if (pending != null || !current() || !screenPageAllowed(page)) return respond(null)
        val request = Request("https://" + URI(page).rawAuthority, spec, current, respond)
        pending = request
        confirm(request, emptyList()) { openPicker(request) }
    }

    fun cancel() {
        val request = pending ?: return
        val card = request.prompt
        finish(request)
        if (card != null && generateSequence(card) { it.parent as? ViewGroup }.any(activity::isTop))
            activity.pop()
    }

    private fun finish(request: Request, files: List<BrowserAttachment>? = null) {
        if (pending !== request) return
        pending = null
        request.waiting = false
        request.stopPicker?.invoke()
        request.reading?.cancel()
        request.prompt = null
        val urls = files?.takeIf { request.current() }?.map { it.uri }?.toTypedArray()
        runCatching { request.respond(urls) }
    }

    private fun confirm(
        request: Request, files: List<BrowserAttachment>, next: () -> Unit
    ): Unit = with(activity) {
        val review = files.isNotEmpty()
        val content = column().apply {
            put(heading(if (review) "Revisar archivos" else "Elegir fotos o vídeos"), full, 50)
            put(label(request.origin, 16, ink, true, 14).apply {
                textDirection = View.TEXT_DIRECTION_LTR
            }, left = 16, right = 16, top = 4, bottom = 12)
            put(uiLabel(if (review)
                "Al pulsar Adjuntar, la página y su contenido integrado podrán leer y guardar estos archivos y sus metadatos."
                else "Elige solo los archivos que quieras compartir con esta página. Podrás revisarlos antes de adjuntarlos.",
                14, soft, lines = 8), left = 16, right = 16, bottom = 8)
            if (!review && request.spec.multiple) {
                put(label(uiFormat("Hasta {0} archivos", request.spec.limit.toString()), 14, ink),
                    left = 16, right = 16, bottom = 8)
            }
            for (file in files) put(row().apply {
                put(icon(if (file.mime.startsWith("image/")) R.drawable.lib_photo else R.drawable.ic_play),
                    24, 24, left = 16, right = 12)
                put(column().apply {
                    put(label(file.name, 15, ink, true, 4))
                    val size = file.size?.let { " · " + Formatter.formatShortFileSize(activity, it) }.orEmpty()
                    put(label(file.mime + size, 13, soft), top = 3)
                }, 0, wrap, 1f, top = 7, bottom = 7, right = 16)
            })
        }
        request.prompt = content
        var accepted = false
        sheet(content, row().apply {
            put(pill("Cancelar", false) { pop() }, 0, full, 1f, right = 6)
            put(pill(if (review) "Adjuntar" else "Elegir") {
                accepted = true
                pop()
                if (pending === request && request.current()) next() else finish(request)
            }, 0, full, 1f, left = 6)
        }) {
            request.prompt = null
            if (!accepted) finish(request)
        }
    }

    private fun openPicker(request: Request) {
        request.waiting = true
        try {
            val stop = picker.open(request.spec) { selected ->
                if (pending === request && request.waiting) {
                    request.waiting = false
                    request.stopPicker?.invoke()
                    request.stopPicker = null
                    review(request, selected.distinct())
                }
            }
            if (request.waiting) request.stopPicker = stop else stop()
        } catch (_: Exception) {
            finish(request)
            activity.message("No se pudo abrir el selector de archivos.")
        }
    }

    private fun review(request: Request, selected: List<Uri>) {
        if (selected.isEmpty() || !request.current()) return finish(request)
        if (selected.size > request.spec.limit || selected.any { !pickerUriAllowed(it, activity.packageName) }) {
            finish(request)
            activity.message("Elige fotos o vídeos compatibles con el formulario.")
            return
        }
        request.reading = activity.lifecycleScope.launch {
            val files = try {
                withContext(Dispatchers.IO) {
                    selected.mapNotNull { uri ->
                        describe(uri)?.takeIf { it.uri == uri && it.mime in request.spec.types }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) { emptyList() }
            if (pending !== request || !request.current()) return@launch finish(request)
            request.reading = null
            if (files.size != selected.size) {
                finish(request)
                activity.message("Elige fotos o vídeos compatibles con el formulario.")
                return@launch
            }
            confirm(request, files) { finish(request, files) }
        }
    }
}
