package org.snapseal.nativeapp

import org.json.JSONArray
import org.json.JSONObject
import java.net.URI

internal data class WebMedia(
    val item: Clip, val audio: Boolean, val playing: Boolean = false,
    val height: Int = 0, val embedded: Boolean = false, val xVideo: XVisibleVideo? = null,
    val fromPost: Boolean = false
)

internal data class BrowserSources(
    val media: List<WebMedia> = emptyList(), val pictures: List<Clip> = emptyList(),
    val blocked: Boolean = false, val renderedPage: String? = null,
    val publication: String? = null, val html: VisibleHtml? = null
)

private val vidioEmbed = Regex("""^/(?:embed|watch)/\d+(?:[-/].*)?$""")

private fun publicPlayer(url: String): Boolean {
    if (siteForUrl(url) != null) return true
    val uri = URI(url)
    val host = uri.host.lowercase()
    return (host == "vidio.com" || host.endsWith(".vidio.com")) && vidioEmbed.matches(uri.path)
}

internal fun pageMedia(json: String?, page: String): List<WebMedia> {
    if (json == null || json.length > 200_000) return emptyList()
    val rows = runCatching { JSONArray(json) }.getOrNull() ?: return emptyList()
    return pageMediaRows(rows.items(), page)
}

internal fun pageMediaRows(rows: List<JSONObject>, page: String): List<WebMedia> {
    if (!screenPageAllowed(page)) return emptyList()
    return rows.take(32).mapNotNull { row ->
        val url = screenAsset(row.text("url"))?.takeIf { it != page.substringBefore('#') }
            ?: return@mapNotNull null
        val kind = row.text("kind")
        when (kind) {
            "link" -> if (mediaUrl(url) == null) return@mapNotNull null
            "embedded" -> if (!publicPlayer(url)) return@mapNotNull null
            "video", "audio" -> Unit
            else -> return@mapNotNull null
        }
        val audio = kind == "audio" || audioUrl(url)
        val title = row.text("title").trim().ifBlank { URI(url).path.orEmpty().substringAfterLast('/') }
        val seconds = row.optInt("seconds").takeIf { it in 1..864000 } ?: 0
        val height = row.optInt("height").takeIf { !audio && it in 1..16384 } ?: 0
        val clip = Clip(url, browserTitle(title, url), browserHost(url), seconds = seconds)
        WebMedia(clip, audio, row.optBoolean("playing") && (kind == "audio" || kind == "video"),
            height, kind == "embedded")
    }.sortedByDescending { it.playing }.distinctBy { it.item.url }
}

internal fun MainActivity.mediaSheet(
    page: String, clips: List<WebMedia>, pictures: List<Clip>, privateTab: Boolean,
    proceed: (() -> Unit) -> Unit,
    retry: () -> Unit,
    showTip: () -> Unit
) {
    // On a music card, OG audio and the active player can both refer to a short preview.
    val card = NativeOpenMusic.link(page)
    val items = if (card == null) clips else emptyList()
    val visible = items.singleOrNull()?.xVideo
    val activePost = items.singleOrNull()?.takeIf { it.fromPost }
    val album = xPermalink(page)?.takeIf { items.size > 1 }?.let {
        XVisiblePost.from(it, BrowserSources(items, pictures))
    }?.takeIf { it.videos.size == items.size }
    val head = uiLabel(if (card != null) "Ficha musical" else "Multimedia de la página", 19, ink, true)
    val body = column()
    body.put(head, full, 44, left = 16, right = 16)
    if (privateTab) body.put(uiLabel("Al salir del navegador, las descargas y los archivos se conservan.", 13,
        soft, lines = 3), left = 16, right = 16, bottom = 10)
    if (card != null) body.put(uiLabel(
        if (card.service == OpenMusicService.TIDAL || !card.single)
            "Solo información. Consulta el sitio oficial para ver las opciones disponibles."
        else "Consulta la ficha y escucha el avance si está disponible.",
        14, soft, lines = 4), left = 16, right = 16, bottom = 8)
    else if (items.none { it.playing }) body.put(uiLabel(
        if (items.isEmpty()) "Todavía no se ve ningún vídeo ni audio público en esta página."
        else "Reproduce el vídeo para identificarlo entre los resultados.",
        14, soft, lines = 4), left = 16, right = 16, bottom = 8)
    val icon = if (card == null) R.drawable.ic_download else R.drawable.ic_play
    val title = if (card == null) "Formatos de descarga" else "Ver ficha"
    body.put(dataOption(icon, uiText(title), card?.service?.displayName ?: browserHost(page)) {
        pop()
        proceed {
            when {
                album != null -> chooseVisiblePost(album)
                visible != null -> chooseVisibleVideo(visible)
                activePost != null -> choose(activePost.item.url, activePost.audio)
                else -> choose(cleanXShare(page))
            }
        }
    })
    if (pictures.isNotEmpty()) body.put(option(R.drawable.lib_photo, "Fotos de la página",
        if (pictures.size == 1) "1 imagen" else "${pictures.size} imágenes") {
        pop()
        proceed { webPhotoGallery(pictures, privateTab) }
    })
    if (items.size > 1) body.put(option(R.drawable.site_select, "Seleccionar varios", "${items.size} enlaces") {
        pop()
        proceed { batchLinks(items.map { it.item }, privateSession = privateTab) }
    })
    items.forEach { media ->
        val item = media.item
        val format = URI(item.url).path.orEmpty().substringAfterLast('.', "")
            .takeIf { it.matches(Regex("[a-zA-Z0-9]{2,5}")) }?.uppercase()
        val source = when {
            media.embedded -> uiText("Vídeo insertado")
            media.audio -> listOfNotNull(uiText("Audio"), format).joinToString(" · ")
            else -> format
        }
        val detail = listOfNotNull(source, media.height.takeIf { it > 0 }?.let { "${it}p" },
            durationText(item.seconds).takeIf { it.isNotBlank() }, item.author).joinToString(" · ")
        body.put(row().apply {
            val itemView = column().apply {
                if (media.playing) put(uiLabel("Reproduciéndose", 11, blackInk, true).apply {
                    background = shape(yellow, 10)
                    pad(7, 2)
                }, wrap, wrap, bottom = 4)
                put(label(item.title, 15, lines = 2))
                put(label(detail, 12, soft, lines = 2), top = 3)
            }
            pad(8, 8)
            minimumHeight = dp(68)
            put(buttonIcon(R.drawable.ic_play, uiFormat("Reproducir {0}", item.title)) {
                pop()
                proceed { playback.open(item, media.audio, privateSession = privateTab) }
            }, 44, 44)
            put(itemView, 0, wrap, 1f, left = 4)
            put(buttonIcon(R.drawable.ic_copy, "Copiar enlace multimedia") {
                pop()
                proceed { copyBrowserUrl(item.url) }
            }, 44, 44)
            put(buttonIcon(R.drawable.ic_download, uiFormat("Descargar {0}", item.title)) {
                pop()
                proceed { if (media.xVideo == null) choose(item.url, media.audio) else chooseVisibleVideo(media.xVideo) }
            }, 46, 46)
            action {
                pop()
                proceed { if (media.xVideo == null) choose(item.url, media.audio) else chooseVisibleVideo(media.xVideo) }
            }
        })
    }
    sheet(body, row().apply {
        fun button(name: String, primary: Boolean, action: () -> Unit) = pill(name, primary) {
            pop()
            action()
        }.apply { pad(5, 4); textSize = 14f; maxLines = 2; minimumHeight = dp(48) }
        put(button("Volver a la página", false, showTip), 0, wrap, 1f, right = 6)
        put(button("Buscar de nuevo", true, retry), 0, wrap, 1f, left = 6)
    })
}
