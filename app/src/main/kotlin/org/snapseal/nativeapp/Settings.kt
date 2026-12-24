package org.snapseal.nativeapp

import android.content.*
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.os.Build
import android.view.*
import android.widget.*
import androidx.core.content.edit

private fun MainActivity.preferencesPage(name: String, build: LinearLayout.() -> Unit) {
    val items = column()
    val screen = column().apply {
        put(topBar(name), full, 56)
        put(scroll(items), full, 0, 1f)
    }
    fun update() {
        items.removeAllViews()
        items.build()
        items.gap(20)
    }
    val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        screen.post { if (screen.isAttachedToWindow) update() }
    }
    prefs.registerOnSharedPreferenceChangeListener(listener)
    push(screen, dispose = { prefs.unregisterOnSharedPreferenceChangeListener(listener) })
    update()
}

internal fun MainActivity.switchOption(name: String, key: String, default: Boolean,
                                       detail: String = "", change: (Boolean) -> Unit = {}) = row().apply {
    val toggle = Switch(this@switchOption).apply {
        isChecked = prefs.getBoolean(key, default)
        contentDescription = uiText(name)
        val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
        thumbTintList = ColorStateList(states, intArrayOf(yellow, soft))
        trackTintList = ColorStateList(states, intArrayOf(0x77ffcd22, line))
        setOnCheckedChangeListener { _, checked ->
            prefs.edit { putBoolean(key, checked) }
            change(checked)
        }
    }
    minimumHeight = dp(58)
    pad(18, 10)
    put(column().apply {
        put(uiLabel(name, 15, lines = 2))
        if (detail.isNotBlank()) put(uiLabel(detail, 12, soft, lines = 4), top = 4)
    }, 0, wrap, 1f, right = 16)
    put(toggle, wrap, 40)
    action { toggle.toggle() }
}

private fun MainActivity.sectionHeading(title: String) = uiLabel(title, 13, soft, true).apply {
    setBackgroundColor(surface)
    pad(16)
}

fun MainActivity.settingsPage() = preferencesPage("Ajustes") {
    put(dataOption(R.drawable.ic_download, uiText("Descargas"), prefs.getString("saveName", "Descargas/SnapSeal").orEmpty()) {
        downloadSettings()
    })
    put(option(R.drawable.ic_play, "Reproducción") { playbackSettings() })
    put(option(R.drawable.tool_notifications, "Notificaciones") { notificationSettings() })
    put(option(R.drawable.ic_moon, "Apariencia", themes[prefs.getInt("theme", 0)].orEmpty()) { appearance() })
    put(option(R.drawable.tool_language, "Idioma") { languagePage() })
    put(option(R.drawable.ic_world, "Navegador") { webSettings() })
    put(option(R.drawable.tool_vault, "Privacidad e historial") { privacySettings() })
    put(sectionHeading("Herramientas"), full, 34, top = 8)
    put(option(R.drawable.ic_music, "Convertir y cortar audio") { mediaTools() })
    put(option(R.drawable.ic_download, "Cómo descargar") { guide() })
    put(option(R.drawable.ic_info, "Acerca de SnapSeal", "$releaseName · Código abierto") { about() })
}

fun MainActivity.downloadSettings(): Unit = preferencesPage("Descargas") {
    val max = prefs.getInt("parallel", 2)
    val speed = prefs.getInt("limitKiB", 0)
    put(dataOption(R.drawable.ic_folder, uiText("Ubicación de descarga"), prefs.getString("saveName", "Descargas/SnapSeal").orEmpty()) {
        sheet(column().apply {
            put(heading("Ubicación de descarga"), full, 50)
            put(option(R.drawable.ic_folder, "Descargas/SnapSeal", "Carpeta predeterminada") {
                prefs.edit { remove("saveTree"); remove("saveName") }
                pop()
            })
            put(option(R.drawable.lib_plus, "Elegir otra carpeta") { pop(); documents.destination() })
        })
    })
    put(option(R.drawable.lib_playlist, "Máx. de tareas de descarga", max.toString()) {
        choices("Tareas simultáneas", (1..5).map { it.toString() }, max - 1) {
            prefs.edit { putInt("parallel", it + 1) }
            app.queue.policyChanged()
        }
    })
    put(option(R.drawable.lib_filter, "Límite de velocidad", transferRateLabel(speed)) { speedLimit(speed) })
    put(switchOption("Descargar con datos móviles", "mobileData", true,
        "Al desactivarlo se pausan las descargas en redes de uso medido.") { app.queue.policyChanged() })
    put(switchOption("Avisar al copiar un enlace", "clipboardPrompt", false,
        "Al volver a Descargar, leer el portapapeles y ofrecer abrir los enlaces copiados."))
    if (app.engine.hasCompatibility) put(switchOption("Compatibilidad con otros sitios", "compatibility", true,
        "Usar yt-dlp cuando el motor de SnapSeal no encuentre una fuente o un formato compatible."))
    put(switchOption("Recordar mi elección", "rememberQuality", false, "Conservar el último formato disponible."))
    if (app.engine.canConvert) put(switchOption("Incluir metadatos", "attachMetadata", false,
        "Guardar título, artista y capítulos cuando el sitio y el formato lo permitan."))
    put(option(R.drawable.lib_select, "Ver cola de descargas") { files.openQueue() })
}

private fun MainActivity.webSettings() = preferencesPage("Navegador") {
    put(option(R.drawable.ic_world, "Abrir navegador") { browserHub() })
    put(option(R.drawable.site_cards, "Sitios web") { browseSites() })
    put(option(R.drawable.site_bookmark, "Marcadores") { browserBookmarks() })
    put(option(R.drawable.ic_history, "Historial de navegación") { browserHistory() })
    put(option(R.drawable.ic_forward, "Abrir enlaces compatibles", "Elegir en los ajustes de Android") {
        val details = android.net.Uri.fromParts("package", packageName, null)
        val apps = android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS
        val target = if (Build.VERSION.SDK_INT >= 31)
            android.provider.Settings.ACTION_APP_OPEN_BY_DEFAULT_SETTINGS else apps
        runCatching { startActivity(android.content.Intent(target, details)) }.recoverCatching {
            startActivity(android.content.Intent(apps, details))
        }.onFailure { message("No hay una aplicación disponible.") }
    })
}

private val themes = linkedMapOf(0 to "Sistema", Configuration.UI_MODE_NIGHT_NO to "Claro",
    Configuration.UI_MODE_NIGHT_YES to "Oscuro")

private fun MainActivity.appearance() = preferencesPage("Apariencia") {
    put(sectionHeading("Tema"), full, 34)
    for ((mode, title) in themes) {
        put(row().apply {
            put(uiLabel(title, 15), 0, full, 1f, left = 18)
            put(checkmark(prefs.getInt("theme", 0) == mode), 22, 22, right = 18)
            action {
                if (mode != prefs.getInt("theme", 0)) {
                    prefs.edit { putInt("theme", mode) }
                    recreate()
                }
            }
        }, full, 56)
    }
    put(sectionHeading("Página de inicio"), full, 34, top = 8)
    val colors = linkedMapOf(0 to "Predeterminada", 0xffffe080.toInt() to "Amarillo",
        0xff96ccff.toInt() to "Azul", 0xffb4ead0.toInt() to "Menta", 0xffffb7bf.toInt() to "Rosa",
        0xffcebaf2.toInt() to "Lavanda")
    val current = prefs.getInt("wallpaper", 0)
    put(option(R.drawable.lib_photo, "Decoración de inicio", colors[current].orEmpty()) {
        choices("Decoración de inicio", colors.values.toList(), colors.keys.indexOf(current)) {
            prefs.edit { putInt("wallpaper", colors.keys.elementAt(it)) }
            recreate()
        }
    })
    put(switchOption("Mostrar Suscripciones", "subscriptionTab", false,
        "Añadir la pestaña a la pantalla de descarga.") { recreate() })
}

fun MainActivity.languagePage() = preferencesPage("Idioma") {
    put(dataOption(R.drawable.tool_language, uiText("Idioma de la aplicación"), uiLanguages.getValue(uiLanguage)) {
        choices("Idioma de la aplicación", uiLanguages.values.toList(), uiLanguages.keys.indexOf(uiLanguage)) {
            val language = uiLanguages.keys.elementAt(it)
            if (language != uiLanguage) {
                prefs.edit { putString("uiLanguage", language) }
                recreate()
            }
        }
    })
    put(sectionHeading("Contenido"), full, 34)
    fun language(key: String, name: String, icon: Int) {
        val value = prefs.getString(key, "").orEmpty()
        val defaultName = if (key == "subtitleLanguage") "Sin subtítulos" else "Predeterminado"
        val title = if (value.isBlank()) uiText(defaultName) else Metadata.languageName(value, uiLanguage)
        put(dataOption(icon, uiText(name), title) {
            contentLanguagePicker(name, defaultName, key == "videoLanguage", value) {
                prefs.edit { putString(key, it) }
            }
        })
    }
    language("videoLanguage", "Idioma de los vídeos", R.drawable.tool_language)
    language("audioLanguage", "Pista de audio", R.drawable.ic_music)
    language("subtitleLanguage", "Subtítulos", R.drawable.lib_playlist)
    put(uiLabel("Se usará tu idioma preferido cuando esté disponible para el vídeo o la canción.",
        14, soft, lines = 4), left = 18, top = 12, right = 18)
}

private fun MainActivity.manageAlerts(channel: String? = null) {
    prepareDownloadChannels()
    runCatching { startActivity(notificationPreferences(channel)) }.recoverCatching {
        if (channel == null) throw it
        startActivity(notificationPreferences())
    }.onFailure { message("Abre Notificaciones en los ajustes de Android.") }
}

private fun MainActivity.notificationSettings() = preferencesPage("Notificaciones") {
    put(option(R.drawable.tool_notifications, "Notificaciones de descarga", "Mostrar el progreso en Android") {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(
                android.Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED && !prefs.getBoolean("askedForNotifications", false)) {
            prefs.edit { putBoolean("askedForNotifications", true) }
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 70)
        } else manageAlerts()
    })
    put(switchOption("Descargas completadas", "notifyComplete", true,
        "Avisar cuando se guarde un archivo."))
    put(sectionHeading("Canales de Android"), full, 34, top = 8)
    put(option(R.drawable.ic_download, "Progreso de descarga") { manageAlerts(DOWNLOAD_PROGRESS) })
    put(option(R.drawable.ic_folder, "Archivos guardados") { manageAlerts(DOWNLOAD_COMPLETE) })
}

internal fun MainActivity.confirmHistoryRemoval(section: String, confirmed: () -> Unit) {
    centeredCard(column().apply {
        put(uiLabel("Borrar historial", 18, ink, true), left = 20, top = 20, right = 20)
        val question = when (section) {
            "Búsquedas" -> "¿Borrar las búsquedas recientes de este dispositivo?"
            "Vídeos vistos" -> "¿Borrar los vídeos vistos y la cola de música guardada?"
            "Enlaces de descarga" -> "¿Borrar los enlaces de las descargas terminadas y de la papelera? Tus archivos no se eliminarán."
            else -> "¿Borrar las páginas visitadas en SnapSeal?"
        }
        put(uiLabel(question, 14, soft, lines = 5), left = 20, top = 12, right = 20)
        put(row().apply {
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            put(uiLabel("Cancelar", 14, ink, true).apply { pad(12); action { pop() } }, wrap, 44)
            put(pill("Borrar") { pop(); confirmed(); message("Historial borrado") }, wrap, 40, left = 10)
        }, top = 18, right = 16, bottom = 14)
    })
}

private fun MainActivity.clearDownloadSources() {
    app.queue.clearSources()
    clearDeletedSources()
    LibraryFiles(this).scrubLocalLinks()
}

private fun MainActivity.privacySettings() = preferencesPage("Privacidad e historial") {
    put(switchOption("Historial de búsqueda", "history", true, "Guardar las últimas 20 búsquedas.") {
        if (!it) prefs.edit { remove("searches") }
    })
    put(switchOption("Sugerencias de YouTube", "onlineSuggestions", false,
        "Al escribir, envía el texto a Google para sugerir búsquedas. Se desactiva en modo restringido."))
    put(switchOption("Vídeos vistos", "watchHistory", true, "Guardar las reproducciones en línea en este dispositivo.") {
        if (!it) clearWatched()
    })
    put(switchOption("Conservar enlace de origen", "sourceHistory", true,
        "Al desactivar, se borran los enlaces de las descargas terminadas y de la papelera.") {
        if (!it) clearDownloadSources()
    })
    put(option(R.drawable.ic_trash, "Borrar historial") {
        sheet(column().apply {
            put(heading("Borrar historial"), full, 52)
            put(option(R.drawable.ic_search, "Búsquedas") {
                pop()
                confirmHistoryRemoval("Búsquedas") { prefs.edit { remove("searches") } }
            })
            put(option(R.drawable.ic_play, "Vídeos vistos") {
                pop()
                confirmHistoryRemoval("Vídeos vistos") { clearWatched() }
            })
            put(option(R.drawable.ic_download, "Enlaces de descarga") {
                pop()
                confirmHistoryRemoval("Enlaces de descarga") { clearDownloadSources() }
            })
            put(option(R.drawable.ic_world, "Páginas visitadas") {
                pop()
                confirmHistoryRemoval("Páginas visitadas") { browserStore.clearHistory() }
            })
        })
    })
    put(option(R.drawable.tool_vault, "Bóveda") { openVault() })
}
