package org.snapseal.nativeapp

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.text.InputType
import android.view.*
import android.widget.*
import androidx.core.content.FileProvider
import androidx.core.content.edit
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.*
import org.json.JSONArray
import java.io.File

fun Context.history(): List<String> {
    if (!prefs.getBoolean("history", true)) return emptyList()
    val data = JSONArray(prefs.getString("searches", "[]"))
    return (0 until data.length()).map { data.getString(it) }
}

fun Context.remember(term: String) {
    val terms = (listOf(term.take(240)) + history()).distinct().take(20)
    prefs.edit { putString("searches", JSONArray(terms).toString()) }
}

private class Tool(val icon: Int, val label: String, val run: () -> Unit)

fun MainActivity.toolsPage() = scroll(column().apply {
    put(uiLabel("Herramientas", 20, ink, true), full, 32, left = 16, top = 20)
    val cards = listOf(
        Tool(R.drawable.tool_vault, "Bóveda") { openVault() },
        Tool(R.drawable.tool_status, "Descargador de estados") { statusGallery() },
        Tool(R.drawable.lib_restore, "Recuperar archivos eliminados") { files.openTrash() },
        Tool(R.drawable.tool_youtube, "Cuenta de YouTube") { youtubeAccount() },
        Tool(R.drawable.tool_language, "Idioma") { languagePage() },
        Tool(R.drawable.tool_settings, "Ajustes") { settingsPage() },
        Tool(R.drawable.ic_share, "Compartir SnapSeal") { shareApplication() },
        Tool(R.drawable.tool_feedback, "Comentarios") { feedback() }
    )
    cards.chunked(2).forEachIndexed { lineIndex, section ->
        put(row().apply {
            section.forEachIndexed { index, tool ->
                put(column().apply {
                    background = shape(page, 12, line)
                    put(icon(tool.icon), 32, 32, left = 16, top = 36)
                    put(uiLabel(tool.label, 14, lines = 2), left = 16, top = 8, right = 12)
                    action(tool.run)
                }, 0, 132, 1f, left = if (index == 1) 6 else 0, right = if (index == 0) 6 else 0)
            }
        }, left = 16, top = if (lineIndex == 0) 12 else 16, right = 16)
    }
    gap(24)
})

val Context.releaseName: String get() = packageManager.getPackageInfo(packageName, 0).versionName.orEmpty()

private fun MainActivity.shareApplication() {
    val title = "SnapSeal-$releaseName.apk"
    sheet(column().apply {
        put(heading("Compartir SnapSeal"), full, 52)
        put(uiLabel("Comparte el instalador de esta versión para ${android.os.Build.SUPPORTED_ABIS.first()}.",
            14, soft, lines = 3), left = 16, top = 8, right = 16, bottom = 8)
    }, pill("Compartir APK") {
        pop()
        lifecycleScope.launch {
            try {
                val apk = withContext(Dispatchers.IO) {
                    val dir = File(cacheDir, "sharing").apply { mkdirs() }
                    val source = File(applicationInfo.sourceDir)
                    val target = File(dir, title)
                    source.copyTo(target, overwrite = true)
                    target
                }
                val uri = FileProvider.getUriForFile(this@shareApplication, "$packageName.apk", apk)
                val send = Intent(Intent.ACTION_SEND).setType("application/vnd.android.package-archive")
                    .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                startActivity(Intent.createChooser(send, "Compartir SnapSeal"))
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                message("No se pudo compartir el instalador.")
            }
        }
    })
}

internal fun MainActivity.feedback() {
    val entry = field("Describe lo que pasó y los pasos para reproducirlo").apply {
        setSingleLine(false)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
            InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        background = shape(surface, 10)
        pad(14, 12)
        gravity = Gravity.TOP
        setText(prefs.getString("feedbackDraft", ""))
    }
    val version = "SnapSeal $releaseName · Android ${android.os.Build.VERSION.RELEASE}"
    fun report() = "$version\n\n${entry.text.toString().trim()}"
    val screen = column()
    screen.put(topBar("Comentarios"), full, 56)
    screen.put(label(version, 14, soft), left = 16, top = 14, right = 16)
    screen.put(entry, full, 0, 1f, left = 16, top = 18, right = 16, bottom = 12)
    screen.put(uiLabel("Este borrador se guarda en tu dispositivo. Tú eliges con quién compartirlo.",
        13, soft, lines = 3), left = 16, right = 16, bottom = 16)
    screen.put(row().apply {
        put(pill("Copiar", false) {
            getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("SnapSeal", report()))
        }, 0, full, 1f, right = 10)
        put(pill("Compartir") {
            val intent = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, report())
            startActivity(Intent.createChooser(intent, "Compartir comentarios"))
        }, 0, full, 1f)
    }, full, 44, left = 16, right = 16, bottom = 16)
    push(screen, dispose = { prefs.edit { putString("feedbackDraft", entry.text.toString().take(8192)) } })
}

internal fun MainActivity.about() {
    sheet(column().apply {
        put(heading("SnapSeal"), full, 48)
        put(label(uiFormat("Versión {0} · GPL-3.0\n\nSnapSeal procesa los enlaces en este dispositivo. Puede consultar YouTube, SoundCloud y los sitios que abres. Las páginas pueden guardar datos del navegador. Descarga únicamente contenido para el que tengas permiso.", releaseName),
            15, lines = 16), left = 16, top = 8, right = 16, bottom = 18)
        put(option(R.drawable.ic_info, "Licencias de código abierto") { licenses() })
        if (app.engine.hasCompatibility) put(option(R.drawable.ic_world, "yt-dlp · 2026.12.12") { browser("https://github.com/yt-dlp/yt-dlp") })
        if (BuildConfig.LOCAL_CODECS) {
            put(option(R.drawable.ic_world, "FFmpeg · 9.1") { browser("https://ffmpeg.org/download.html") })
            put(option(R.drawable.ic_world, "LAME · 3.100") { browser("https://lame.sourceforge.io/") })
            put(option(R.drawable.ic_world, "Opus · 1.6.1") { browser("https://opus-codec.org/") })
            if (BuildConfig.BUNDLED_ADAPTER) put(option(R.drawable.ic_world, "Python · QuickJS") {
                browser("https://github.com/JunkFood02/youtubedl-android")
            })
        } else put(option(R.drawable.ic_world, if (BuildConfig.BUNDLED_ADAPTER) "Python, QuickJS y FFmpeg" else "FFmpeg") {
            browser("https://github.com/JunkFood02/youtubedl-android")
        })
        put(option(R.drawable.ic_world, "Media3 · AndroidX") { browser("https://github.com/androidx/media") })
        put(option(R.drawable.ic_world, "Tink · Bóveda") { browser("https://github.com/tink-crypto/tink-java") })
    })
}

private fun MainActivity.licenses() {
    val files = buildMap {
        put("SnapSeal · GPL 3.0", "GPL-3.0")
        put("AndroidX, Media3, Kotlin y Tink · Apache 2.0", "Apache-2.0")
        put("jsoup · MIT", "jsoup")
        if (BuildConfig.LOCAL_CODECS) {
            put("FFmpeg · LGPL 2.1", "ffmpeg-lgpl")
            put("LAME · LGPL 2.0", "lame-lgpl")
            put("Opus · BSD", "opus")
        }
        if (BuildConfig.BUNDLED_ADAPTER) {
            put("Python", "python")
            put("QuickJS", "quickjs")
            put("yt-dlp", "yt-dlp")
            put("Avisos de terceros de yt-dlp", "yt-dlp-third-party")
        }
    }
    sheet(column().apply {
        put(heading("Licencias"), full, 48)
        for ((name, key) in files) put(option(R.drawable.ic_info, name) {
            val text = assets.open("licenses/$key.txt").bufferedReader().use { it.readText() }
            val screen = column()
            screen.put(row().apply {
                put(buttonIcon(R.drawable.ic_back, "Volver") { pop() }, 48, 48)
                put(label(name, 16, ink, true), 0, full, 1f, right = 12)
            }, full, 56)
            screen.put(scroll(label(text, 13, lines = Int.MAX_VALUE).apply {
                ellipsize = null
                pad(16, 12)
                setTextIsSelectable(true)
            }), full, 0, 1f)
            push(screen)
        })
        gap(8)
    })
}
