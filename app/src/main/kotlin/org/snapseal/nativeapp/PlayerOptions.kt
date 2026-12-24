package org.snapseal.nativeapp

import android.content.res.ColorStateList
import android.view.View
import android.widget.ImageView
import android.widget.Switch
import androidx.core.net.toUri
import androidx.core.content.edit
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player

private fun MainActivity.playSwitch(
    name: String, summary: String, key: String?, default: Boolean, symbol: Int = 0,
    onChange: ((Boolean) -> Unit)? = null
): View {
    val control = Switch(this).apply {
        isEnabled = (key != PLAY_REMEMBER && key != PLAY_RESUME_VIDEO) || prefs.getBoolean("watchHistory", true)
        isChecked = isEnabled && (if (key != null) prefs.getBoolean(key, default) else default)
        contentDescription = uiText(name)
        val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
        thumbTintList = ColorStateList(states, intArrayOf(yellow, soft))
        trackTintList = ColorStateList(states, intArrayOf(0x77ffcd22, line))
        setOnCheckedChangeListener { _, checked ->
            if (key != null) prefs.edit { putBoolean(key, checked) }
            onChange?.invoke(checked)
            if (key == PLAY_AUTO && !checked) PlaybackService.instance?.cancelCountdown()
            if (key == PLAY_RESUME_VIDEO && !checked) clearPlaybackPositions()
            if (key == PLAY_REMEMBER) {
                if (!checked) clearPlaybackQueue()
                else PlaybackService.instance?.let {
                    it.musicMemory.begin()
                    it.musicMemory.playing(it.player.isPlaying)
                }
            }
        }
    }
    return row().apply {
        pad(18, if (summary.isBlank()) 4 else 12)
        minimumHeight = dp(if (summary.isBlank()) 52 else 60)
        if (symbol != 0) put(icon(symbol), 24, 24, right = 16)
        put(column().apply {
            put(uiLabel(name, if (summary.isBlank()) 14 else 15, ink, lines = 3))
            if (summary.isNotBlank()) put(uiLabel(summary, 12, soft, lines = 4), top = 4)
        }, 0, wrap, 1f, right = 16)
        put(control, wrap, 40)
        if (control.isEnabled) action { control.toggle() } else alpha = .55f
    }
}

private fun MainActivity.defaultQuality() = row().apply {
    pad(18, 12)
    minimumHeight = dp(60)
    val detail = label(qualityCaption(playbackHeight), 12, soft)
    put(column().apply {
        put(uiLabel("Calidad de reproducción", 15, ink, lines = 2))
        put(detail, top = 4)
    }, 0, wrap, 1f, right = 16)
    put(icon(R.drawable.ic_forward, soft), 18, 18)
    action {
        val heights = listOf(2160, 1440, 1080, 720, 480, 360, 240, 144, playbackHeight)
            .filter { it > 0 }.distinct().sortedDescending()
        val options = listOf(0) + heights
        choices("Calidad de reproducción", options.map { qualityCaption(it) }, options.indexOf(playbackHeight)) {
            rememberHeight(options[it])
            detail.text = qualityCaption(playbackHeight)
        }
    }
}

fun MainActivity.playbackSettings() {
    val options = column().apply {
        put(playSwitch("Modo imagen en imagen", "Mostrar el vídeo en una ventana flotante al salir de SnapSeal.",
            PLAY_PIP, false))
        put(playSwitch("Reproducir música en la pantalla de bloqueo",
            "Continuar la reproducción al apagar la pantalla y usar los controles de Android.", PLAY_LOCK, true))
        put(playSwitch("Reanudar vídeos",
            "Continuar los vídeos desde la última posición guardada. Requiere activar Vídeos vistos.",
            PLAY_RESUME_VIDEO, true))
        put(playSwitch("Recordar la cola de música",
            "Conservar la cola de música en línea para continuar al volver a abrir SnapSeal.", PLAY_REMEMBER, true))
        put(defaultQuality())
        put(playSwitch("Reproducción automática", "Reproducir el siguiente vídeo en línea al terminar el actual.",
            PLAY_AUTO, true))
        put(playSwitch("Reproducción automática solo con Wi-Fi",
            "Evitar el uso de datos móviles para iniciar automáticamente otro vídeo.", PLAY_WIFI, false))
    }
    push(column().apply {
        put(topBar("Reproducción"), full, 56)
        put(scroll(options), full, 0, 1f)
    })
}

private val repeatNames = listOf("Sin repetición", "Repetir una", "Repetir todo")

internal fun MainActivity.changeRepeat(svc: PlaybackService) {
    val mode = (svc.repeating + 1) % repeatNames.size
    svc.repeat(mode)
    message(repeatNames[mode])
}

internal fun ImageView.displayRepeat(svc: PlaybackService) {
    val enabled = svc.repeating != Player.REPEAT_MODE_OFF
    setImageResource(if (svc.repeating == Player.REPEAT_MODE_ONE)
        R.drawable.player_repeat_one else R.drawable.player_repeat)
    setColorFilter(if (enabled) yellow else context.ink)
    contentDescription = context.uiText(repeatNames[svc.repeating])
}

private fun Float.speedLabel() = if (this == 1f) "Normal" else "${toString().removeSuffix(".0").replace('.', ',')}×"

internal fun PlayerScreen.speedOptions() {
    val speeds = listOf(.5f, .75f, 1f, 1.25f, 1.5f, 2f)
    activity.choices("Velocidad de reproducción", speeds.map { it.speedLabel() },
        speeds.indexOf(player.playbackParameters.speed)) { player.setPlaybackSpeed(speeds[it]) }
}

internal fun PlayerScreen.qualityOptions() = svc.resolutions.show(activity)

internal fun PlayerScreen.chapters() {
    val entry = selected
    val chapters = svc.chapters
    if (chapters.isEmpty() || live) return
    val labels = chapters.mapIndexed { index, chapter -> "${chapter.startMs.playerTime()}   ${chapterName(index)}" }
    activity.choices("Capítulos", labels, chapters.playingChapter(player.currentPosition)) {
        if (svc.current === entry && !svc.live && player.isCurrentMediaItemSeekable) player.seekTo(chapters[it].startMs)
    }
}

internal class BuiltInTrack(val track: PlayerTrack, val label: String) {
    val group get() = track.group
    val index get() = track.index
    val selected get() = track.selected
}

internal fun PlayerScreen.embedded(type: Int): List<BuiltInTrack> {
    val rows = player.currentTracks.playerTracks(type)
    val names = rows.map { track ->
        val lang = track.key.language?.let { Metadata.languageName(it, activity.uiLanguage) }
        listOfNotNull(track.key.label, lang).filter { it.isNotBlank() }.distinct().joinToString(" · ")
    }
    val counts = names.groupingBy { it }.eachCount()
    return rows.mapIndexed { index, track ->
        val name = names[index]
        val title = if (name.isNotBlank() && counts[name] == 1) name else {
            val number = activity.uiFormat("Pista {0}", (index + 1).toString())
            if (name.isBlank()) number else "$name · $number"
        }
        BuiltInTrack(track, title)
    }
}

private fun PlayerScreen.audioOptions() {
    val entry = selected
    val tracks = svc.offeredAudio()
    if (tracks.isNotEmpty()) {
        val labels = listOf("Original") + tracks.map { activity.trackTitle(it.language, it.label) }
        activity.choices("Pista de audio", labels, tracks.indexOf(svc.audio) + 1) {
            val selected = tracks.getOrNull(it - 1)
            if (svc.current === entry && svc.audio != selected) svc.changeSource(audio = selected)
        }
    } else {
        val choices = embedded(C.TRACK_TYPE_AUDIO)
        if (choices.isEmpty()) return activity.message("No hay una pista de audio disponible.")
        activity.choices("Pista de audio", choices.map { it.label }, choices.indexOfFirst { it.selected }) {
            if (svc.current === entry) svc.selectEmbedded(C.TRACK_TYPE_AUDIO, choices[it].group, choices[it].index)
        }
    }
}

internal fun PlayerScreen.captionOptions() {
    val owner = selected
    val imported = owner.subtitleFile?.track
    val labels = mutableListOf<String>()
    val choose = mutableListOf<() -> Unit>()
    var checked = 0
    fun add(label: String, active: Boolean = false, action: () -> Unit) {
        if (active) checked = labels.size
        labels.add(label)
        choose.add(action)
    }
    add("Desactivados") {
        if (svc.caption != null) svc.switchCaption(null)
        else svc.selectEmbedded(C.TRACK_TYPE_TEXT, null)
    }
    if (imported != null) {
        add(activity.uiFormat("Archivo · {0}", imported.name), svc.caption == imported) {
            if (svc.caption != imported) svc.switchCaption(imported)
        }
    }
    add("Abrir archivo de subtítulos") {
        activity.playback.pickDocument { uri ->
            if (svc.current === owner) openCaptions(uri)
        }
    }
    for (track in embedded(C.TRACK_TYPE_TEXT)) {
        add(track.label, svc.caption == null && track.selected) {
            svc.selectEmbedded(C.TRACK_TYPE_TEXT, track.group, track.index)
        }
    }
    for (track in svc.media?.playableText(svc.quality).orEmpty()) {
        val label = activity.trackTitle(track.language, track.label) +
            if (track.auto) activity.uiText(" · Automáticos") else ""
        add(label, svc.caption?.uri?.toString() == track.url) {
            if (svc.caption?.uri?.toString() != track.url)
                svc.switchCaption(PlayerCaption(track.url.toUri(), track.label, track.language, MimeTypes.TEXT_VTT))
        }
    }
    if (imported != null) add("Desvincular subtítulos") { svc.detachSubtitle(owner) }
    activity.choices("Subtítulos", labels, checked) { index ->
        if (svc.current === owner && !svc.audioOnly && !svc.loading) choose[index]()
    }
}

internal fun PlayerScreen.options() = with(activity) {
    val item = selected
    val file = local
    val media = svc.media
    val data = clip
    val options = column()
    options.put(label(data?.title ?: item.title, 16, ink, true, 2).apply { pad(18, 10) })
    fun add(icon: Int, name: String, detail: String = "", run: () -> Unit) {
        val choose: () -> Unit = {
            pop()
            if (svc.current === item) run()
        }
        if (detail.isEmpty()) options.put(dataOption(icon, uiText(name), "", choose))
        else options.put(row().apply {
            minimumHeight = dp(52)
            pad(18, 6)
            put(this@with.icon(icon), 24, 24, right = 16)
            put(uiLabel(name, 14, ink, lines = 2).apply {
                maxWidth = dp((resources.configuration.screenWidthDp - 170).coerceIn(96, 260))
            }, wrap, wrap)
            put(label("·", 15, soft), wrap, wrap, left = 7, right = 7)
            put(label(detail, 14, soft, lines = 2), 0, wrap, 1f)
            action(choose)
        })
    }
    val blocked = protectedContent
    val tracks = svc.offeredAudio()
    val offeredText = media?.playableText(svc.quality).orEmpty()
    if (!svc.audioOnly && !blocked) {
        if (svc.resolutions.available)
            add(R.drawable.player_quality, "Calidad", svc.resolutions.display(this, short = false)) { qualityOptions() }
        if (media != null && (tracks.isNotEmpty() || offeredText.isNotEmpty())) {
            add(R.drawable.ic_caption, "Idioma del video") {
                if (fullscreen) setFullscreen(false)
                val initial = offeredText.firstOrNull { it.url == svc.caption?.uri?.toString() }
                videoLanguages(media.copy(tracks = tracks, subtitles = offeredText), svc.audio, initial) { audio, caption ->
                    if (svc.current !== item || svc.media !== media) return@videoLanguages
                    val selectedText = when {
                        caption != null -> PlayerCaption(caption.url.toUri(), caption.label, caption.language, MimeTypes.TEXT_VTT)
                        initial == null -> svc.caption
                        else -> null
                    }
                    if (svc.audio != audio) svc.changeSource(audio = audio, caption = selectedText)
                    else if (svc.caption != selectedText) svc.switchCaption(selectedText)
                }
            }
        }
        val caption = svc.caption?.let { row ->
            row.code?.let { trackTitle(it, row.name) } ?: row.name
        } ?: embedded(C.TRACK_TYPE_TEXT).firstOrNull { it.selected }?.label
        add(R.drawable.player_captions, "Subtítulos", caption ?: uiText("Desactivados")) { captionOptions() }
    }
    val embedded = embedded(C.TRACK_TYPE_AUDIO)
    if (!blocked && (tracks.isNotEmpty() || embedded.size > 1))
        add(R.drawable.ic_music, "Pista de audio", svc.audio?.let { trackTitle(it.language, it.label) } ?:
            embedded.firstOrNull { it.selected }?.label ?: uiText("Original")) { audioOptions() }
    if (!live) add(R.drawable.player_speed, "Velocidad de reproducción", uiText(player.playbackParameters.speed.speedLabel())) {
        speedOptions()
    }
    if (data != null && item.recordHistory && !item.short && !live)
        options.put(playSwitch("Reproducción automática", "", PLAY_AUTO, true, R.drawable.player_next))
    if (!item.short && !live && !blocked) {
        if (data != null && !svc.audioOnly) {
            val previous = svc.repeating.takeUnless { it == Player.REPEAT_MODE_ONE } ?: Player.REPEAT_MODE_OFF
            options.put(playSwitch("Repetir vídeo", "", null, svc.repeating == Player.REPEAT_MODE_ONE,
                R.drawable.player_repeat_one) { enabled ->
                if (svc.current === item && !svc.live) svc.repeat(if (enabled) Player.REPEAT_MODE_ONE else previous)
            })
        } else add(R.drawable.player_repeat, "Repetición", uiText(repeatNames[svc.repeating])) {
            choices("Repetición", repeatNames, svc.repeating) { if (svc.current === item) svc.repeat(it) }
        }
    }
    if (!pip && !svc.audioOnly && !blocked)
        add(R.drawable.player_pip, "Ventana flotante") { pictureInPicture() }
    if (!live && svc.chapters.isNotEmpty()) add(R.drawable.player_queue, "Capítulos") { chapters() }
    if (!blocked && (media != null && media.formats.any { !it.audio } || file?.format?.audio == false)) {
        if (svc.audioOnly) add(R.drawable.ic_video, "Ver vídeo") { svc.changeSource(audioOnly = false) }
        else add(R.drawable.ic_music, "Escuchar como audio") { svc.changeSource(audioOnly = true) }
    }
    if (errorText() == null && !svc.loading && !pip)
        add(R.drawable.ic_music, "Reproducir en segundo plano") { listenInBackground() }
    add(R.drawable.player_queue, "Cola de reproducción", "${svc.index + 1} / ${svc.queue.size}") {
        playback.openQueue()
    }
    if (file != null) {
        val saved = isFavorite(file)
        add(if (saved) R.drawable.player_heart_on else R.drawable.player_heart,
            if (saved) "Quitar de Favoritos" else "Añadir a Favoritos") {
            val added = toggleFavorite(file)
            message(if (added) "Se añadió a Favoritos." else "Se quitó de Favoritos.")
            updateFavorite(added)
        }
        add(R.drawable.player_add, "Añadir a una lista") { addToPlaylist(listOf(file)) }
    }
    if (data != null) {
        item.listItem(data)?.let { post ->
            for (list in PlayerList.entries) {
                val active = list.contains(activity, post)
                val icon = if (list == PlayerList.LIKES && active) R.drawable.player_heart_on else list.icon
                add(icon, if (active) list.remove else list.add) { list.toggle(activity, post) }
            }
            add(R.drawable.player_add, "Guardar en una lista") { saveOnline(post) }
        }
        if (data.channel() != null) add(R.drawable.ic_video, "Ver canal", data.author) { showChannel(data) }
        add(R.drawable.ic_info, "Descripción") { description() }
        if (item.commentsAvailable(data))
            add(R.drawable.player_comments, "Comentarios") { comments(data) }
        if (!live && !blocked) add(R.drawable.ic_download, "Descargar") { download() }
        if (item.publicPage() != null) add(R.drawable.ic_world, "Abrir en el navegador") { openPage() }
        if (item.recordHistory && prefs.getBoolean("watchHistory", true)) {
            add(R.drawable.ic_history, "Vídeos vistos") {
                if (fullscreen) setFullscreen(false)
                showOnlineList("watched")
            }
        }
    }
    if (file != null || item.recordHistory && screenAsset(item.clip?.url) != null)
        add(R.drawable.ic_share, "Compartir") { share() }
    add(R.drawable.player_sliders, "Ajustes de reproducción") { playbackSettings() }
    add(R.drawable.ic_close, "Detener") { playback.stop() }
    sheet(options)
}
