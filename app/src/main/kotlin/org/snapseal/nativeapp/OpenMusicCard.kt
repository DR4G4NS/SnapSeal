package org.snapseal.nativeapp

import android.view.Gravity
import android.view.View
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal fun MainActivity.openMusicGuide(site: Site?) {
    sheet(column().apply {
        pad(18, 8)
        put(uiLabel("Fichas musicales", 19, ink, true), full, 42)
        if (site == null) {
            put(uiLabel("Solo información. Consulta el sitio oficial para ver las opciones disponibles.", 15, lines = 4), top = 8)
        } else {
            put(uiLabel("Pega el enlace público de una canción, un artista o una lista. Si el sitio ofrece un avance, pulsa Escuchar avance.", 15, lines = 6),
                top = 8)
            put(uiLabel("La ficha no permite descargar la canción.", 14, soft, lines = 3), top = 10)
        }
    }, if (site == null) pill("Cerrar") { pop() } else pill("Abrir sitio") { pop(); browser(site.url) })
}

/** Pasted official links open a card. Fetching the HTML never plays the preview by itself. */
internal fun MainActivity.openMusicCard(
    raw: String,
    navigate: (String) -> Unit = { browser(it) },
    load: suspend (OpenMusicLink) -> OpenMusicPage? = { NativeOpenMusic.load(it) }
): Boolean {
    val link = NativeOpenMusic.link(raw) ?: return false
    val service = link.service.displayName
    val brand = siteForUrl(link.url)
    val panel = column().apply { pad(18, 6) }
    var official = link.url
    var task: Job? = null
    var player: OpenMusicPlayer? = null
    fun visit(page: String) {
        pop()
        navigate(page)
    }
    val heading = row().apply {
        put(icon(brand?.icon ?: R.drawable.ic_world, null), 42, 42)
        put(column().apply {
            put(label(service, 18, ink, true))
            put(uiLabel("Ficha musical", 13, soft), top = 2)
        }, 0, wrap, 1f, left = 12)
        put(buttonIcon(R.drawable.ic_close, "Cerrar panel") { pop() }, 44, 44)
    }
    val body = column().apply {
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        put(row().apply {
            gravity = Gravity.CENTER
            put(spinner(), 26, 26)
        }, full, 64)
    }
    panel.put(heading, full, 54)
    panel.put(body, top = 10)
    fun display(data: OpenMusicPage?, direct: Media?) {
        body.removeAllViews()
        if (data == null) {
            body.put(uiLabel("No se pudo verificar esta ficha. Puedes abrirla en el sitio oficial.",
                15, soft, lines = 4), top = 4, bottom = 8)
            return
        }
        official = data.origin.url
        body.put(label(data.title, 21, ink, true, lines = 3), top = 4)
        if (data.artist.isNotBlank()) body.put(label(data.artist, 16, soft, lines = 2), top = 5)
        if (data.seconds > 0) {
            val time = durationText(data.seconds)
            val detail = if (data.origin.single) uiFormat("Duración de la canción · {0}", time)
                else uiText("Duración") + " · " + time
            body.put(label(detail, 13, soft, lines = 2), top = 6)
        }
        val hint = when {
            direct != null || data.tracks.isNotEmpty() -> null
            data.preview != null -> "Solo se reproduce un fragmento de hasta 30 segundos. No se guarda la canción."
            data.player != null -> "El sitio ofrece un reproductor oficial. No hay descarga desde la ficha."
            !data.origin.single || data.origin.service == OpenMusicService.TIDAL ->
                "Solo información. Consulta el sitio oficial para ver las opciones disponibles."
            else -> "La ficha no permite descargar la canción."
        }
        if (hint != null) body.put(uiLabel(hint, 14, soft, lines = 4), top = 14, bottom = 4)
        if (direct != null) {
            if (data.origin.service == OpenMusicService.ANGHAMI && data.origin.kind == "episode" &&
                direct.formats.isNotEmpty() && direct.formats.all { it.audio }) {
                body.put(pill("Reproducir en línea") {
                    pop()
                    playback.open(direct.clip, music = true)
                }, full, 46, top = 14)
            }
            body.put(pill("Formatos de descarga") {
                pop()
                choose(official, audio = direct.formats.all { it.audio }, ready = direct)
            }, full, 46, top = 14)
        }
        if (data.preview != null) {
            val listen = pill("Escuchar avance") { player?.toggle() }
            val unavailable = uiLabel("No se pudo reproducir el avance.", 14, soft, lines = 2).apply {
                visibility = View.GONE
            }
            player = OpenMusicPlayer(this, data, { listen.text = uiText(it) }) {
                unavailable.visibility = View.VISIBLE
                listen.visibility = View.GONE
            }
            body.put(listen, full, 46, top = 14)
            body.put(unavailable, top = 10)
        }
        data.player?.let { target ->
            body.put(pill("Abrir reproductor oficial", false) { visit(target) }, full, 46, top = 12)
        }
        musicTracks(body, data) { track ->
            openMusicCard(track.origin.url, { target ->
                // The child has closed before handing navigation to the parent sheet.
                pop()
                navigate(target)
            }, load)
        }
    }
    val open = pill("Abrir en el navegador", false) { visit(official) }.apply {
        text = uiFormat("Abrir en {0}", service)
    }
    sheet(panel, open) {
        task?.cancel()
        player?.dispose()
        player = null
    }
    task = lifecycleScope.launch {
        val data = try {
            load(link)?.takeIf { page ->
                link.identifies(page.origin) || link.short && !page.origin.short && link.service == page.origin.service
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) { null }
        val direct = data?.downloadDocument()?.let { document ->
            // The card has already verified the publication. Use these HTTPS rows in memory
            // for the selector and let the queue refresh them from the original page on save.
            try {
                NativeResolver(app.engine.canConvert, restricted = false)
                    .normalize(data.origin.url, document, "native-public", 0)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) { null }
        }
        display(data, direct)
    }
    return true
}
