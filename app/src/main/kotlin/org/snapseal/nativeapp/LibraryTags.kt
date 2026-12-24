package org.snapseal.nativeapp

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.text.InputFilter
import android.widget.ImageView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.net.toUri
import androidx.lifecycle.lifecycleScope
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val artworkFormats = setOf("mp3", "m4a", "flac")
private val tagFormats = artworkFormats + setOf("opus", "ogg", "wav", "webm", "aac")
internal val Transfer.canEditTags get() = format.audio && !privateDownload && extension.lowercase() in tagFormats

private fun sampledArt(decode: (BitmapFactory.Options) -> Bitmap?): Bitmap? {
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    decode(options)
    if (options.outWidth < 1 || options.outHeight < 1) return null
    options.inJustDecodeBounds = false
    options.inSampleSize = 1
    while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize > 1024) options.inSampleSize *= 2
    return decode(options)
}

internal fun Context.embeddedArt(item: Transfer): Bitmap? {
    if (!item.format.audio) return null
    val metadata = MediaMetadataRetriever()
    return try {
        metadata.setDataSource(this, item.uri.toUri())
        val data = metadata.embeddedPicture ?: return null
        sampledArt { BitmapFactory.decodeByteArray(data, 0, data.size, it) }
    } finally { metadata.release() }
}

private fun Context.artFrom(uri: Uri): Bitmap? = sampledArt { options ->
    contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
}

internal data class AudioTags(val title: String, val artist: String, val album: String) {
    private fun clean(value: String) = value.trim().filterNot { it.isISOControl() }.take(240)
    fun flags(): List<String> = listOf("-metadata", "title=${clean(title)}",
        "-metadata", "artist=${clean(artist)}", "-metadata", "album=${clean(album)}")
}

// Use an independent destination. A failed mux, revoked grant, or unsupported codec
// leaves both the original file and its playlist references untouched.
internal suspend fun Context.taggedCopy(
    source: Transfer, name: String, tags: AudioTags, image: Bitmap? = null, clear: Boolean = false
): Transfer = inScratch { dir ->
    require(source.canEditTags && source.uri.startsWith("content://"))
    val original = source.extension.lowercase()
    val ext = if (original == "aac") "m4a" else original
    val input = File(dir, "source.$original")
    val art = File(dir, "artwork.jpg")
    withContext(Dispatchers.IO) {
        contentResolver.openInputStream(source.uri.toUri())?.use { reader ->
            input.outputStream().use { writer -> reader.copyChecked(writer, source.size) }
        } ?: error("No se pudo leer la canción.")
        if (image != null) art.outputStream().use {
            check(image.compress(Bitmap.CompressFormat.JPEG, 92, it))
        }
    }
    val result = app.engine.tagAudio(dir, input, ext, tags, art.takeIf { image != null }, clear)
    importOutput(fileTitle(name), result, true)
}

internal suspend fun Engine.tagAudio(
    dir: File, input: File, ext: String, tags: AudioTags, art: File?, clear: Boolean
): File {
    require(ext in tagFormats && ext != "aac")
    require(art == null || ext in artworkFormats)
    val output = File(dir, "result.$ext")
    val args = mutableListOf("-i", input.path)
    if (art != null) args += listOf("-i", art.path)
    args += listOf("-map", "0:a:0", "-map_metadata", "0", "-c", "copy")
    if (ext in artworkFormats && !clear) {
        if (art != null) args += listOf("-map", "1:v:0", "-disposition:v:0", "attached_pic")
        else args += listOf("-map", "0:v:0?")
    }
    if (ext == "mp3") args += listOf("-id3v2_version", "3")
    args += tags.flags()
    return localFfmpeg(dir, args, output)
}

internal class LibraryTags(private val library: Library) {
    private val activity = library.activity
    private var imagePicked: ((Uri) -> Unit)? = null
    private val choose = activity.registerForActivityResult(ActivityResultContracts.GetContent()) {
        if (it != null) imagePicked?.invoke(it)
    }

    fun show(item: Transfer): Unit = with(activity) {
        if (!item.canEditTags || !app.engine.canConvert) {
            message("No se puede editar este formato en el dispositivo.")
            return@with
        }
        var selected: Bitmap? = null
        var clear = false
        val image = icon(R.drawable.ic_music, null).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = shape(surface, 10)
            clipToOutline = true
        }
        val hasArt = item.extension.lowercase() in artworkFormats
        val fileName = field("Nombre para la copia").apply {
            setText(fileTitle(item.title.take(58) + " " + uiText("(editado)")))
            filters = arrayOf(InputFilter.LengthFilter(70))
        }
        val titleInput = field("Título")
        val artist = field("Artista")
        val album = field("Álbum")
        val fields = listOf(titleInput, artist, album)
        fields.forEach { it.filters = arrayOf(InputFilter.LengthFilter(240)); it.isEnabled = false }
        val save = pill("Guardar copia") {
            if (fileName.text.isNullOrBlank()) {
                fileName.error = uiText("Elige un nombre para la copia.")
                return@pill
            }
            val name = fileTitle(fileName.text.toString())
            val tags = AudioTags(titleInput.text.toString(), artist.text.toString(), album.text.toString())
            pop()
            library.fileOperation(listOf(item), "Guardando copia…", "Copia guardada en Mis archivos") {
                taggedCopy(it, name, tags, selected, clear)
            }
        }.apply { isEnabled = false; alpha = .45f }
        var artwork: Job? = null
        val body = column().apply {
            put(libraryBar(uiText("Editar info")), full, 56)
            put(scroll(column().apply {
                pad(16, 8)
                if (hasArt) put(row().apply {
                    put(image, 92, 92)
                    put(column().apply {
                        put(option(R.drawable.ic_edit, "Cambiar portada") {
                            runCatching { choose.launch("image/*") }
                                .onFailure { message("No se pudo abrir el selector de imágenes.") }
                        })
                        put(option(R.drawable.ic_close, "Quitar portada") {
                            artwork?.cancel()
                            selected = null
                            clear = true
                            image.setImageResource(R.drawable.ic_music)
                        })
                    }, 0, wrap, 1f, left = 8)
                })
                for (field in fields + fileName) {
                    put(label(field.hint.toString(), 13, soft), top = 18)
                    field.background = shape(surface, 8)
                    field.pad(12)
                    put(field, full, 48, top = 6)
                }
                put(uiLabel("Se guardará una copia con los nuevos datos. Se conservará la canción original.",
                    13, soft, lines = 4), top = 18)
            }), full, 0, 1f)
            put(save, full, 46, left = 16, top = 12, right = 16, bottom = 16)
        }
        val info = lifecycleScope.launch {
            val current = localMetadata(item)
            titleInput.setText(current.title)
            artist.setText(current.artist)
            album.setText(current.album)
            fields.forEach { it.isEnabled = true }
            save.isEnabled = true
            save.alpha = 1f
        }
        if (hasArt) artwork = lifecycleScope.launch {
            val existing = withContext(Dispatchers.IO) { runCatching { embeddedArt(item) }.getOrNull() }
            if (existing != null) image.setImageBitmap(existing)
        }
        imagePicked = { uri ->
            artwork?.cancel()
            artwork = lifecycleScope.launch {
                val art = withContext(Dispatchers.IO) { runCatching { artFrom(uri) }.getOrNull() }
                if (art != null) {
                    selected = art
                    clear = false
                    image.setImageBitmap(art)
                } else message("No se pudo leer la imagen.")
            }
        }
        push(body, {
            imagePicked = null
            info.cancel()
            artwork?.cancel()
            image.setImageDrawable(null)
        })
    }
}
