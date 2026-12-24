package org.snapseal.nativeapp

import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import androidx.core.view.isVisible
import androidx.media3.common.PlaybackException

/** Match only Media3's explicit DRM family. Internal runtime and ordinary
 * decoder errors do not establish that a stream is protected. */
internal fun protectedPlayback(code: Int?) = when (code) {
    PlaybackException.ERROR_CODE_DRM_UNSPECIFIED,
    PlaybackException.ERROR_CODE_DRM_SCHEME_UNSUPPORTED,
    PlaybackException.ERROR_CODE_DRM_PROVISIONING_FAILED,
    PlaybackException.ERROR_CODE_DRM_CONTENT_ERROR,
    PlaybackException.ERROR_CODE_DRM_LICENSE_ACQUISITION_FAILED,
    PlaybackException.ERROR_CODE_DRM_DISALLOWED_OPERATION,
    PlaybackException.ERROR_CODE_DRM_SYSTEM_ERROR,
    PlaybackException.ERROR_CODE_DRM_DEVICE_REVOKED,
    PlaybackException.ERROR_CODE_DRM_LICENSE_EXPIRED -> true
    else -> false
}

/** A denied HTTP response cannot be recovered by choosing another rendition. */
internal fun terminalPlayback(code: Int, status: Int?): Boolean = protectedPlayback(code) ||
    code == PlaybackException.ERROR_CODE_AUTHENTICATION_EXPIRED ||
    code == PlaybackException.ERROR_CODE_NOT_AVAILABLE_IN_REGION ||
    status == 401 || status == 403 || status == 429 || status == 451

internal fun playbackMessage(code: Int): String {
    if (protectedPlayback(code)) return "Este contenido está protegido."
    return when (code) {
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
        PlaybackException.ERROR_CODE_TIMEOUT -> "Comprueba la conexión a Internet."
        PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
        PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE,
        PlaybackException.ERROR_CODE_AUTHENTICATION_EXPIRED -> "El enlace caducó o el sitio no permite reproducirlo."
        PlaybackException.ERROR_CODE_NOT_AVAILABLE_IN_REGION -> "El contenido no está disponible en tu región."
        PlaybackException.ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED -> "No se pudo establecer una conexión segura con el sitio."
        PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND -> "El archivo ya no está disponible."
        PlaybackException.ERROR_CODE_IO_NO_PERMISSION -> "No hay permiso para leer este archivo."
        PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW -> "La emisión ha avanzado. Vuelve a conectar con el directo."
        PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED,
        PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED -> "No se pudo iniciar la salida de audio."
        PlaybackException.ERROR_CODE_DECODING_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
        PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
        PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED,
        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED -> "El dispositivo no admite este formato."
        else -> "No se pudo reproducir el contenido."
    }
}

internal val PlaybackService.protectedContent get() = protectedPlayback(player.playerError?.errorCode) ||
    failure == "Este contenido está protegido."

internal val PlayerScreen.protectedContent get() = svc.protectedContent

/** An explicit user action can open the original public page. Never send a
 * resolved stream, a private tab or a local file to the browser. */
internal fun PlayerScreen.openPage() {
    val page = selected.publicPage() ?: return
    visitPage(page, errorText() != null && !protectedContent)
}

/** Apply the same exit behavior to links in the description and the queue.
 * The navigation host is called only after the player yields the screen. */
internal fun PlayerScreen.visitPage(page: String, guidance: Boolean = false) {
    if (pip || svc.current !== selected || !activity.isTop(root) || !selected.recordHistory) return
    if (!screenPageAllowed(page) || mediaUrl(page) != null) return
    svc.requestPlayback(false)
    if (fullscreen) setFullscreen(false)
    if (selected.short) close()
    navigate(page, guidance)
}

/** Inflated on the first error. Keep Back and More usable above the retry
 * action on short landscape screens and during online resolution failures. */
internal class PlayerFailure(private val screen: PlayerScreen) {
    private val activity = screen.activity
    private val owner = screen.selected
    private val icon = activity.icon(R.drawable.ic_info, Color.WHITE)
    private val message = activity.label("", 14, Color.WHITE, lines = 3).apply {
        gravity = Gravity.CENTER
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val retry = with(activity) {
        uiLabel("Reintentar", 14, Color.WHITE, true).apply {
            gravity = Gravity.CENTER
            background = shape(0x33ffffff, 22)
            action {
                if (screen.svc.current === owner && screen.errorText() != null && !screen.protectedContent)
                    screen.svc.toggle()
            }
        }
    }
    private val allowed = owner.publicPage() != null
    val view = with(activity) {
        FrameLayout(activity).apply {
            setBackgroundColor(Color.BLACK)
            isClickable = true
            place(column().apply {
                gravity = Gravity.CENTER_HORIZONTAL
                put(row().apply {
                    put(buttonIcon(R.drawable.ic_back, "Volver", Color.WHITE) { back() }, 44, 44)
                    put(View(activity), 0, 1, 1f)
                    if (screen.live) put(liveBadge(), wrap, 24)
                    put(buttonIcon(R.drawable.ic_more, "Más opciones", Color.WHITE) { screen.options() }, 44, 44)
                }, full, 44)
                put(column().apply {
                    gravity = Gravity.CENTER
                    put(icon, 40, 40, bottom = 16)
                    put(message, full, wrap, left = 12, right = 12)
                    put(row().apply {
                        gravity = Gravity.CENTER
                        put(retry, if (allowed) 0 else 128, 42, if (allowed) .8f else 0f)
                        if (allowed) put(uiLabel("Abrir en el navegador", 13, blackInk, true, 2).apply {
                            gravity = Gravity.CENTER
                            pad(6)
                            background = shape(yellow, 22)
                            action { if (screen.errorText() != null) screen.openPage() }
                        }, 0, 42, 1.2f, left = 8)
                    }, full, 44, left = 20, top = 12, right = 20, bottom = 8)
                }, full, 0, 1f)
            })
            addOnLayoutChangeListener { _, left, top, right, bottom, _, _, _, _ ->
                val height = bottom - top
                icon.isVisible = height >= dp(242)
                message.maxLines = if (height < dp(176)) 2 else 3
                val body = getChildAt(0)
                val inset = ((right - left - dp(560)) / 2).coerceAtLeast(0)
                val panel = (body as android.widget.LinearLayout).getChildAt(1)
                if (panel.paddingLeft != inset) panel.setPadding(inset, 0, inset, 0)
            }
        }
    }

    fun update(text: String) {
        if (message.text != text) message.text = text
        val restricted = screen.protectedContent
        retry.isVisible = !restricted
        retry.text = activity.uiText(if (screen.svc.waitingForNetwork) "Cancelar reanudación" else "Reintentar")
        icon.setImageResource(when {
            restricted -> R.drawable.player_lock
            screen.svc.waitingForNetwork || text == activity.uiText("Comprueba la conexión a Internet.") -> R.drawable.player_offline
            else -> R.drawable.ic_info
        })
    }
}
