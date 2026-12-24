package org.snapseal.nativeapp

import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.net.toUri
import androidx.lifecycle.lifecycleScope
import java.io.InputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class PlaylistMatch(val matches: List<Transfer>, val missing: Int)

// Relative UTF-8 filenames keep grants and source URLs out of exported playlists.
// Import never grants itself access, resolves a path on disk, or visits a website.
internal object PlaylistCodec {
    private const val MAX_SIZE = 2 * 1024 * 1024
    private const val MAX_ENTRIES = 10_000

    fun encode(names: List<String>): ByteArray {
        require(names.size in 1..MAX_ENTRIES)
        val lines = names.map {
            require(it.isNotBlank() && it.none { c -> c.isISOControl() || c == '/' || c == '\\' })
            "./$it"
        }
        val bytes = ("#EXTM3U\n" + lines.joinToString("\n") + "\n").toByteArray()
        require(bytes.size <= MAX_SIZE)
        return bytes
    }

    fun parse(input: InputStream): List<String> {
        val bytes = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val read = input.read(buffer)
            if (read == -1) break
            require(read > 0 && bytes.size() + read <= MAX_SIZE)
            bytes.write(buffer, 0, read)
        }
        return bytes.toByteArray().decodeToString().removePrefix("\uFEFF").lineSequence()
            .map { it.trim() }.filter { it.isNotBlank() && !it.startsWith("#") }
            .take(MAX_ENTRIES + 1).toList().also { require(it.size in 1..MAX_ENTRIES) }
    }

    fun match(lines: List<String>, files: List<Transfer>): PlaylistMatch {
        val candidates = files.filter {
            it.stage == Stage.DONE && !it.image && !it.privateDownload && it.uri.startsWith("content://")
        }.distinctBy { it.uri }
        val byUri = candidates.associateBy { it.uri }
        val byName = candidates.groupBy { it.localName.lowercase() }
        var missing = 0
        val found = lines.mapNotNull { line ->
            val candidate = when {
                line.startsWith("content://") -> byUri[line]
                "://" in line || line.any { it.isISOControl() } -> null
                else -> byName[line.substringAfterLast('/').substringAfterLast('\\').lowercase()]?.singleOrNull()
            }
            if (candidate == null) missing++
            candidate
        }
        return PlaylistMatch(found.distinctBy { it.uri }, missing)
    }
}

internal class PlaylistFiles(private val library: Library) {
    private val activity = library.activity
    private var exporting = emptyList<Transfer>()
    private val save = activity.registerForActivityResult(
        ActivityResultContracts.CreateDocument("audio/x-mpegurl")
    ) { uri ->
        val files = exporting
        exporting = emptyList()
        if (uri != null && files.isNotEmpty()) write(files, uri)
    }
    private val pick = activity.registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) read(uri) }

    fun export(shelf: Shelf, items: List<Transfer>) {
        if (items.isEmpty()) return activity.message("La lista no tiene archivos.")
        activity.libraryConfirm("Exportar lista M3U",
            "Se guardarán solo los nombres de los archivos. Si otra aplicación necesita rutas " +
                "relativas, guarda la lista junto a las canciones.", "Exportar") {
            exporting = items
            runCatching { save.launch("${fileTitle(shelf.displayName(activity))}.m3u") }.onFailure {
                exporting = emptyList()
                activity.message("No hay un selector de destino disponible.")
            }
        }
    }

    fun openImport() {
        runCatching {
            pick.launch(arrayOf("audio/x-mpegurl", "audio/mpegurl", "application/vnd.apple.mpegurl",
                "application/x-mpegurl", "application/octet-stream", "text/plain"))
        }.onFailure { activity.message("No hay un selector de listas disponible.") }
    }

    private fun write(files: List<Transfer>, uri: Uri) {
        val resolver = activity.contentResolver
        activity.lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val names = files.map { file ->
                        val name = resolver.query(file.uri.toUri(), arrayOf(OpenableColumns.DISPLAY_NAME),
                            null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
                        name ?: file.localName
                    }
                    val bytes = PlaylistCodec.encode(names)
                    resolver.openOutputStream(uri, "wt")?.use { it.write(bytes) } ?: error("Destino no disponible")
                }
                activity.message("Lista exportada")
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                activity.message("No se pudo guardar la lista M3U.")
            }
        }
    }

    private fun read(uri: Uri) {
        val files = library.storage.all()
        activity.lifecycleScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    val lines = activity.contentResolver.openInputStream(uri)?.use { PlaylistCodec.parse(it) }
                        ?: error("Lista no disponible")
                    PlaylistCodec.match(lines, files)
                }
                if (result.matches.isEmpty()) {
                    activity.message("Vincula primero las canciones o vídeos de esta lista.")
                    return@launch
                }
                activity.libraryConfirm("Importar lista M3U",
                    "Se encontraron ${result.matches.size} archivos en Mis archivos. " +
                        "Se omitirán ${result.missing} entradas externas, ambiguas o no disponibles.",
                    "Importar") {
                    activity.namePlaylist(activity.playlists, null) { id ->
                        activity.playlists.add(id, result.matches.map { it.uri })
                        library.refresh()
                        library.openPlaylist(id)
                    }
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                activity.message("Selecciona una lista M3U o M3U8 local de hasta 2 MB.")
            }
        }
    }
}
