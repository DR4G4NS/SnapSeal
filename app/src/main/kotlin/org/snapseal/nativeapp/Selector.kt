package org.snapseal.nativeapp

import androidx.core.content.edit
import androidx.core.net.toUri

import android.content.ClipboardManager
import android.text.InputType
import android.view.*
import android.widget.*
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.*

fun MainActivity.paste(site: Site? = null, initial: String = "") {
    val input = field(site?.let { "Pega el enlace de ${it.name}" }
        ?: "Pega el enlace de Instagram / Facebook / TikTok / YouTube").apply {
        setSingleLine(false)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI or
            InputType.TYPE_TEXT_FLAG_MULTI_LINE
        gravity = Gravity.TOP
        pad(16, 16)
        background = shape(surface, 8)
        setText(initial)
    }
    val error = uiLabel("Introduce un enlace HTTPS válido.", 13, 0xffda4646.toInt()).apply {
        visibility = View.GONE
    }
    val submit = pill("Pegar y descargar") {
        if (input.text.isBlank()) {
            val clip = getSystemService(ClipboardManager::class.java).primaryClip
            val copied = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text
            if (!copied.isNullOrBlank()) input.setText(copied.take(65536))
        }
        val link = linkIn(input.text.toString())
        if (link == null) {
            error.visibility = View.VISIBLE
            input.showKeyboard()
        } else {
            pop()
            acceptLinks(input.text.toString())
        }
    }
    val heading = uiLabel("Pega el enlace para descargar", 18, ink, true, 2)
    val help = uiLabel("Cómo descargar", 14, soft, true).apply { gravity = Gravity.CENTER }
    fun update() {
        error.visibility = View.GONE
        val links = linksIn(input.text.toString())
        val single = links.singleOrNull()
        val music = single?.let { NativeOpenMusic.link(it) } != null ||
            links.isEmpty() && site?.extractor == "OpenMusic"
        heading.text = uiText(if (music) "Pega un enlace musical" else "Pega el enlace para descargar")
        help.text = uiText(if (music) "Fichas musicales" else "Cómo descargar")
        help.action {
            if (music) openMusicGuide(if (single == null) site else siteForUrl(single))
            else guide(site?.takeUnless { it.extractor == "OpenMusic" })
        }
        submit.text = uiText(when {
            music -> "Ver ficha"
            input.text.isBlank() -> "Pegar y descargar"
            links.size > 1 -> "Descargar ${links.size} enlaces"
            else -> "Descargar"
        })
    }
    update()
    input.doAfterTextChanged { update() }
    sheet(column().apply {
        pad(16)
        put(heading, full, 52)
        put(input, full, 144, top = 8)
        put(error, full, 24, top = 6)
        put(submit, full, 44, top = 24)
        put(help, full, 52, top = 4, bottom = 6)
    })
}

internal fun MainActivity.editDownloadTitle(original: String, applyName: (String) -> Unit) {
    val edit = field("Nombre del archivo").apply { setText(original); selectAll() }
    sheet(column().apply {
        pad(16)
        put(uiLabel("Nombre del archivo", 18, ink, true), full, 48)
        put(edit, full, 52)
    }, pill("Guardar") {
        applyName(fileTitle(edit.text.toString()))
        pop()
    })
    edit.showKeyboard()
}

fun MainActivity.choose(url: String, audio: Boolean = false, ready: Media? = null, itemIndex: Int = 0) =
    choose(cleanXShare(url), audio, ready, itemIndex, inspect = app.engine::inspectWithPreview)

internal fun MainActivity.choose(
    url: String, audio: Boolean, ready: Media?, itemIndex: Int, shareFile: Boolean = false,
    inspect: suspend (String, Int, ((YouTubePreview) -> Unit)?) -> Media
) = chooseWithDetails(url, audio, ready, itemIndex, shareFile, inspect, app.engine::inspectMore)

internal fun MainActivity.chooseWithDetails(
    url: String, audio: Boolean, ready: Media?, itemIndex: Int, shareFile: Boolean,
    inspect: suspend (String, Int, ((YouTubePreview) -> Unit)?) -> Media,
    more: suspend (String, Int) -> Media
) {
    if (ready == null && openMusicCard(url)) return
    if (ready == null && openWebPhoto(url)) return
    if (ready == null && isCollectionUrl(url)) {
        val collection = Clip(url, suggestedName(url), playlist = true)
        return if (isChannelUrl(url)) showChannel(collection) else showCollection(collection)
    }
    val content = column()
    val isYouTube = youtubeRequest(url)
    var preference: QualityPreference? = null
    var pending: Format? = null
    var job: Job? = null
    var fullRequest: Job? = null
    var selected: Format? = null
    var allPage: FormatPage? = null
    var needsChoice = false
    var media = ready
    var title = ""
    var language: AudioTrack? = null
    var captions: Subtitle? = null
    var locked = false
    lateinit var download: TextView
    fun confirm(trigger: TextView) {
        val data = media
        if (data == null) {
            val choice = pending ?: return
            val clip = Clip(url, suggestedName(url), automaticName = true)
            return requestTransfer(listOf(clip), choice, false, trigger, shareFile)
        }
        if (needsChoice) return
        val format = selected ?: return
        if (prefs.getBoolean("rememberQuality", false))
            prefs.edit { putString("preferredFormat", format.label) }
        if (locked && !vaultReady()) return openVault()
        val chosen = format.withOptions(language, captions)
        if (chosen == null) return message("Esta pista necesita un vídeo sin audio o una conversión de audio.")
        requestTransfer(listOf(data.clip.copy(title = title)), chosen, locked, trigger, shareFile)
    }
    fun openPage(simple: Boolean): FormatPage {
        val page = FormatPage(this, simple, title, ::confirm)
        allPage = page
        page.present { if (allPage === page) allPage = null }
        return page
    }
    fun enabled(value: Boolean) {
        for (button in listOfNotNull(download, allPage?.submit)) {
            button.isEnabled = value
            button.alpha = if (value) 1f else .48f
        }
    }
    download = pill("Descargar") { confirm(download) }
    var parts = emptyList<Media>()
    var photos = emptyList<Clip>()
    fun show(data: Media, retained: SelectedDownload? = null, chooseAgain: Boolean = false) {
        pending = null
        if (data.photos.isNotEmpty()) photos = data.photos
        fun pictures() {
            content.put(dataOption(R.drawable.lib_photo, uiText("Fotos de la publicación"), photos.size.toString()) {
                webPhotoGallery(photos, privateSession = true)
            })
        }
        if (photos.isNotEmpty() && data.formats.isEmpty()) {
            // A late network result must never dismiss a newer screen.
            if (generateSequence<View>(content) { it.parent as? View }.any(::isTop)) {
                pop()
                webPhotoGallery(photos, privateSession = true)
            } else {
                content.removeAllViews()
                pictures()
                download.visibility = View.GONE
            }
            return
        }
        if (data.clip.live || data.parts.size > 1) allPage?.closeIfVisible()
        if (data.clip.live) {
            content.removeAllViews()
            content.put(heading("En directo"), full, 48)
            content.put(row().apply {
                put(onlineCover(data.clip, 6), 112, 68, right = 12)
                put(label(data.clip.title, 15, ink, true, 3), 0, wrap, 1f)
            }, left = 16, top = 10, right = 16)
            content.put(uiLabel("Las emisiones en directo no se pueden descargar.", 14, soft, lines = 4),
                left = 16, top = 12, right = 16, bottom = 8)
            content.put(option(R.drawable.ic_world, "Abrir en el navegador") { pop(); browser(url) })
            download.text = uiText("Ver en directo")
            download.alpha = 1f
            download.isEnabled = true
            download.action { pop(); playback.open(data.clip, audio) }
            return
        }
        if (data.parts.isNotEmpty()) parts = data.parts
        media = data
        language = null
        captions = null
        title = retained?.title ?: if (chooseAgain) title else data.clip.title
        content.removeAllViews()
        val simple = isYouTube && parts.size <= 1
        val languageAction = buttonIcon(if (simple) R.drawable.ic_format_cc else R.drawable.tool_language,
            "Audio y subtítulos", if (simple) soft else ink) {}.apply { pad(8, 8) }
        if (simple) content.formatHeader(languageAction) else content.put(row().apply {
            put(heading("Descargar"), 0, 48, 1f)
            put(languageAction, 40, 40, right = 8)
        }, full, 52)
        if (parts.size > 1) {
            val gallery = row()
            gallery.gap(16)
            parts.forEach { part ->
                val active = part.clip.identity == data.clip.identity
                gallery.put(FrameLayout(this@chooseWithDetails).apply {
                    val ring = if (active) yellow else line
                    background = shape(ring, 8)
                    place(art(part.clip, 6), full, full, x = 2, y = 2)
                    place(label("${part.clip.itemIndex}", 11, if (active) blackInk else android.graphics.Color.WHITE, true).apply {
                        background = shape(if (active) yellow else 0xaa000000.toInt(), 12)
                        gravity = Gravity.CENTER
                    }, 22, 22, Gravity.BOTTOM or Gravity.END, 4, 4)
                    isSelected = active
                    contentDescription = uiText("Vídeo ${part.clip.itemIndex}")
                    action { if (!active) show(part) }
                }, 72, 72, right = 8)
            }
            content.put(HorizontalScrollView(this).apply {
                isHorizontalScrollBarEnabled = false
                addView(gallery)
                post {
                    val at = parts.indexOfFirst { it.clip.identity == data.clip.identity }
                    scrollTo(dp(at.coerceAtLeast(0) * 80 + 52) - width / 2, 0)
                }
            }, full, 76)
            if (!shareFile) content.put(option(R.drawable.lib_select, "Descargar varios", "${parts.size} vídeos en la publicación") {
                batchLinks(parts.map { it.clip })
            })
        }
        val name = label(title, 14, lines = 2)
        fun LinearLayout.putName() = put(row().apply {
            (name.parent as? ViewGroup)?.removeView(name)
            if (data.clip.cover.isNotEmpty()) put(art(data.clip), 120, 72, right = 16)
            else put(icon(R.drawable.ic_download, soft), 32, 32, right = 12)
            put(column().apply {
                put(name)
                put(label(url.toUri().host.orEmpty(), 12, soft), top = 4)
            }, 0, wrap, 1f)
            put(buttonIcon(R.drawable.ic_edit, "Cambiar nombre", soft) {
                editDownloadTitle(title) { title = it; name.text = it }
            }, 44, 44)
        }, full, wrap, left = 16, right = 6, bottom = 12)
        if (!simple) content.putName()
        if (photos.isNotEmpty()) pictures()
        val preferred = prefs.getString("preferredFormat", null).takeIf { prefs.getBoolean("rememberQuality", false) }
        val formats = (data.formats + data.additional).distinctBy { it.label }
        val choices = if (simple) YouTubeChoices(formats) else null
        val requested = preference?.let { choices?.match(it) }
        needsChoice = chooseAgain || retained == null && preference != null && requested == null
        if (chooseAgain) message("Elige un formato de la lista completa.")
        else if (needsChoice) message("Esa calidad no está disponible. Elige otra opción.")
        selected = retained?.format ?: requested ?: formats.firstOrNull { it.label == preferred && (!audio || it.audio) }
            ?: choices?.match(if (audio) QualityPreference.ORIGINAL_AUDIO else QualityPreference.VIDEO_720)
            ?: data.formats.firstOrNull { it.audio == audio && (audio || "720p" in it.label) }
            ?: data.formats.firstOrNull { it.audio == audio } ?: data.formats.first()
        val preferredAudio = prefs.getString("audioLanguage", "").orEmpty()
        val preferredText = prefs.getString("subtitleLanguage", "").orEmpty()
        language = data.tracks.filter { selected?.withOptions(it, null) != null }
            .forPlaybackLanguage(preferredAudio) { it.language }
        if (selected?.audio == false && app.engine.canConvert)
            captions = selected?.let { data.captionsFor(it).preferredCaption(preferredText) }
        if (retained != null) {
            language = retained.language
            captions = retained.caption
        }
        val sampleList = column()
        content.put(sampleList)
        var list = allPage?.list ?: sampleList
        var expanded = allPage != null
        var remember = prefs.getBoolean("rememberQuality", false)
        val rows = linkedMapOf<Format, FormatRow>()
        var requesting = false
        var retryable = false
        var nextTable: Media? = null
        var accessError: String? = null
        lateinit var requestAll: () -> Unit
        fun cancelRequest() {
            requesting = false
            fullRequest?.cancel()
            fullRequest = null
        }
        fun updateSize(current: Format) {
            if (shareFile) {
                download.text = uiText("Descargar y compartir")
                allPage?.submit?.text = download.text
                return
            }
            if (simple) {
                download.textSize = 14f
                download.text = uiText("Descargar")
                allPage?.submit?.text = download.text
                return
            }
            val size = (data.details[current.label] ?: FormatDetails()).sizeText(
                current.withOptions(language, captions)?.bytes ?: 0L)
            download.text = if (size.isNotEmpty())
                uiFormat("Descargar  ·  {0}", size) else uiText("Descargar")
            allPage?.submit?.text = download.text
        }
        fun render() {
            rows.clear()
            list.removeAllViews()
            accessError?.let { error ->
                languageAction.visibility = View.GONE
                list.put(uiLabel(error, 15, soft, lines = 5), left = 16, top = 16, right = 16, bottom = 16)
                enabled(false)
                return
            }
            val sections = choices?.sections(expanded, selected) ?: standardSections(formats, expanded, selected)
            val locale = uiLanguage
            for ((section, visible) in sections) {
                if (simple) list.formatSection(section)
                else list.put(uiLabel(section, 13, soft, true).apply {
                    pad(16)
                    setBackgroundColor(surface)
                }, full, 34)
                for (format in visible) {
                    val details = data.details[format.label] ?: FormatDetails()
                    val row = format.withOptions(language, null) ?: format
                    val display = choices?.presentation(format, details, locale)
                    val size = if (simple) formatSize(row.bytes, details) else details.sizeText(row.bytes)
                    val control = FormatRow(this@chooseWithDetails, display?.first ?: uiText(format.label),
                        row.audio, size, display?.second ?: details, !needsChoice && selected == format, expanded, simple) select@{
                        val old = selected ?: return@select
                        if (old == format && !needsChoice) return@select
                        if (needsChoice) {
                            needsChoice = false
                            enabled(true)
                        }
                        val oldTrack = language
                        selected = format
                        if (format.withOptions(language, null) == null) {
                            language = oldTrack?.let { prior ->
                                data.tracks.firstOrNull { track ->
                                    track.language == prior.language && format.withOptions(track, null) != null
                                }
                            }
                        }
                        val beforeText = data.captionsFor(old)
                        val afterText = data.captionsFor(format)
                        if (beforeText != afterText || format.audio) captions = captions?.let { prior ->
                            val match = afterText.matchingCaption(prior)
                            if (match == null && !format.audio)
                                message("Los subtítulos elegidos no están disponibles en esta calidad.")
                            match
                        }
                        val changedOptions = nextTable != null || oldTrack != language || beforeText != afterText ||
                            data.tracks.size > 1 && data.tracks.any {
                                (old.withOptions(it, null) != null) != (format.withOptions(it, null) != null)
                            }
                        if (changedOptions || old !in rows || format !in rows) render()
                        else {
                            rows.getValue(old).highlight(false)
                            rows.getValue(format).highlight(true)
                            updateSize(format)
                        }
                    }
                    rows[format] = control
                    list.put(control)
                }
            }
            if (!expanded && (simple || formats.count { it.audio } > 2 || formats.count { !it.audio } > 3)) {
                list.put(View(this@chooseWithDetails).apply { setBackgroundColor(line) }, full, 1, left = 16, right = 16,
                    top = if (simple) 15 else 0)
                list.put(row().apply {
                    put(uiLabel("Más formatos"), 0, wrap, 1f, left = 16)
                    put(uiLabel(if (simple) "Todo" else "Todos", 12, soft), wrap, wrap, right = 14)
                    put(icon(R.drawable.ic_forward, soft), 18, 18, right = 20)
                    action {
                        val page = openPage(simple)
                        expanded = true
                        list = page.list
                        page.onDismiss = {
                            cancelRequest()
                            expanded = false
                            list = sampleList
                            render()
                        }
                        enabled(!needsChoice)
                        render()
                        requestAll()
                    }
                }, full, 48, bottom = if (simple) 8 else 0)
            }
            if (expanded && data.canExpandFormats) {
                if (requesting) list.put(row().apply {
                    put(spinner(), 18, 18, left = 18, right = 12)
                    put(uiLabel("Buscando más formatos…", 13, soft), 0, wrap, 1f)
                }, full, 44)
                else if (retryable) list.put(option(R.drawable.ic_download, "Volver a buscar formatos") {
                    requestAll()
                })
                else nextTable?.let { next ->
                    val prior = SelectedDownload(checkNotNull(selected), language, captions, title)
                    val compatible = next.matchSelection(prior)
                    val prompt = if (compatible == null) "Ver lista completa y volver a elegir" else "Ver lista completa"
                    list.put(option(R.drawable.ic_download, prompt) {
                        val latest = SelectedDownload(checkNotNull(selected), language, captions, title)
                        val kept = next.matchSelection(latest)
                        show(next, kept, chooseAgain = kept == null)
                    })
                }
            }
            if (expanded) {
                list.put(uiLabel("Ajustes", 14, soft, true), full, 48, left = 16)
                if (simple) list.putName()
                list.put(Switch(this@chooseWithDetails).apply {
                    typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                    setText(R.string.remember)
                    setTextColor(ink)
                    textSize = 14f
                    pad(16)
                    isChecked = remember
                    setOnCheckedChangeListener { _, value ->
                        remember = value
                        prefs.edit { putBoolean("rememberQuality", value) }
                    }
                }, full, 48)
            }
            val current = selected ?: return
            val tracks = data.tracks.filter { current.withOptions(it, null) != null }
            val offeredText = data.captionsFor(current)
            val captionsAvailable = offeredText.isNotEmpty() && app.engine.canConvert
            fun pickLanguages() {
                videoLanguages(data.copy(
                    tracks = if (data.tracks.size > 1) tracks else emptyList(),
                    subtitles = if (captionsAvailable) offeredText else emptyList()
                ), language, captions) { track, text ->
                    language = track
                    captions = text
                    render()
                }
            }
            languageAction.visibility = if (captionsAvailable || (tracks.isNotEmpty() && data.tracks.size > 1))
                View.VISIBLE else View.GONE
            languageAction.action(::pickLanguages)
            if (simple && !expanded) {
                updateSize(current)
                return
            }
            if (tracks.isNotEmpty() && data.tracks.size > 1) {
                val name = language?.let { trackTitle(it.language, it.label) } ?: uiText("Predeterminada")
                list.put(dataOption(R.drawable.ic_music, uiText("Pista de audio"), name, ::pickLanguages))
            }
            if (captionsAvailable) {
                val name = captions?.let { trackTitle(it.language, it.label) } ?: uiText("Ninguno")
                list.put(dataOption(R.drawable.ic_caption, uiText("Subtítulos"), name, ::pickLanguages))
            }
            if (!shareFile) list.put(privateToggle(locked) { locked = it }, full, 48)
            if (!shareFile && data.clip.cover.isNotBlank()) list.put(option(R.drawable.lib_photo, "Guardar portada") {
                saveCover(data.clip)
            })
            url.listLink()?.takeIf { !shareFile && it != url }?.let { target ->
                list.put(option(R.drawable.lib_playlist, "Descargar lista completa") {
                    showCollection(Clip(target, "Lista de reproducción", playlist = true))
                })
            }
            updateSize(current)
        }
        requestAll = request@{
            val page = allPage ?: return@request
            if (!data.canExpandFormats || requesting || !simple || media !== data || nextTable != null) return@request
            requesting = true
            retryable = false
            render()
            fullRequest = lifecycleScope.launch {
                try {
                    val response = more(url, itemIndex)
                    ensureActive()
                    if (allPage !== page || media !== data) return@launch
                    check(!response.canExpandFormats && !response.clip.live && response.parts.isEmpty() &&
                        response.clip.url == url && response.clip.itemIndex == itemIndex)
                    val previous = SelectedDownload(checkNotNull(selected), language, captions, title)
                    val match = if (needsChoice) null else response.matchSelection(previous)
                    if (page.isCurrent() && (needsChoice || match != null)) {
                        show(response, match)
                    } else {
                        // Keep the active editor and any unmatched choice intact. The
                        // user can open this table explicitly without a new request.
                        nextTable = response
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    if (allPage !== page || media !== data) return@launch
                    retryable = !failure.stopFormatLookup
                    if (!retryable) {
                        accessError = failure.userMessage()
                        sampleList.removeAllViews()
                        selected = null
                        pending = null
                        media = null
                        requesting = false
                        render()
                    }
                    if (retryable && page.isCurrent()) message(failure.userMessage())
                } finally {
                    if (allPage === page && media === data && isActive) {
                        requesting = false
                        render()
                    }
                }
            }
        }
        allPage?.onDismiss = {
            cancelRequest()
            expanded = false
            list = sampleList
            render()
        }
        render()
        enabled(!needsChoice)
        if (expanded) requestAll()
    }
    sheet(content, download) { job?.cancel(); fullRequest?.cancel() }
    if (ready != null) return show(ready)
    download.isEnabled = false
    download.alpha = .48f
    val showEstimates = if (isYouTube) {
        download.text = uiText("Buscando formatos…")
        download.textSize = 14f
        // A quick public request does not silently discard saved audio, subtitle or quality settings.
        val quick = !shareFile && itemIndex == 0 && NativeYouTube.supports(url) && shareablePage(url) &&
            url.toUri().path?.startsWith("/live/") != true &&
            app.engine.compatibility && prefs.getString("audioLanguage", "").isNullOrBlank() &&
            prefs.getString("subtitleLanguage", "").isNullOrBlank() && !prefs.getBoolean("rememberQuality", false)
        val queue: ((Format?) -> Unit)? = if (!quick) null else { candidate ->
            pending = candidate
            download.text = uiText(if (candidate == null) "Buscando formatos…" else "Añadir a la cola")
            download.isEnabled = candidate != null
            download.alpha = if (candidate != null) 1f else .48f
        }
        val morePreferences: MorePreferences = { sizes, initial, pick ->
            val page = openPage(true)
            page.waiting(pending != null)
            page.estimates(sizes, initial, app.engine.canConvert) { next ->
                pick(next)
                page.waiting(pending != null)
            }
        }
        content.pendingChoices(audio, app.engine.canConvert, queue, morePreferences) { preference = it }
    } else {
        content.put(heading("Descargar"), full, 48)
        content.put(label(url, 14, soft, lines = 2), left = 16, right = 16)
        content.put(FrameLayout(this).apply { place(spinner(), 34, 34) }, full, 92)
        content.put(uiLabel("Buscando formatos…", 14, soft).apply { gravity = Gravity.CENTER }, full, 32)
        null
    }
    job = lifecycleScope.launch {
        try {
            val initial = inspect(url, itemIndex, showEstimates)
            val choice = preference
            if (initial.canExpandFormats && choice != null &&
                YouTubeChoices(initial.formats + initial.additional).match(choice) == null)
                show(more(url, itemIndex))
            else show(initial)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            allPage?.closeIfVisible()
            if (e is XPostChanged && canFinishAction(content)) {
                message(e.userMessage())
                pop()
                return@launch
            }
            pending = null
            content.removeAllViews()
            content.put(heading("Descargar"), full, 48)
            content.put(uiLabel(e.userMessage(), 15, soft, lines = 5), left = 16, top = 12, right = 16, bottom = 16)
            if (e is PublicPlayers) e.links.forEachIndexed { number, player ->
                val title = if (e.links.size == 1) uiText("Abrir reproductor oficial")
                    else uiFormat("Abrir reproductor {0}", (number + 1).toString())
                content.put(dataOption(R.drawable.ic_play, title, browserHost(player)) { pop(); browser(player) })
            }
            content.put(option(R.drawable.ic_world, "Abrir en el navegador") { pop(); browserMediaHelp(url) })
            content.put(option(R.drawable.ic_edit, "Editar enlace") { pop(); paste(initial = url) })
            download.isEnabled = true
            download.alpha = 1f
            if (e.stopFormatLookup) {
                download.text = uiText("Cerrar")
                download.action { pop() }
            } else {
                download.setText(R.string.retry)
                download.action { pop(); chooseWithDetails(url, audio, null, itemIndex, shareFile, inspect, more) }
            }
        }
    }
}
