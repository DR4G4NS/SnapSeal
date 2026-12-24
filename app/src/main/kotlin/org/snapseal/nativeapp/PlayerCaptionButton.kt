package org.snapseal.nativeapp

import android.graphics.Color
import androidx.core.net.toUri
import androidx.core.view.isVisible
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.Tracks

/** The short action restores the user's choice. If multiple tracks could be
 * used and no preference has been set, ask through the regular picker. */
internal class PlayerCaptionButton(private val screen: PlayerScreen) {
    private val activity = screen.activity
    private val service = screen.svc
    private val owner = screen.selected
    private var observed: Tracks? = null
    private var embedded = false

    val view = activity.buttonIcon(R.drawable.player_captions, "Activar subtítulos", Color.WHITE) {
        if (available()) toggle()
    }.apply {
        isVisible = false
        setOnLongClickListener {
            if (available()) screen.captionOptions()
            true
        }
    }

    private fun available() = service.current === owner && !service.audioOnly && !service.loading &&
        !screen.pip && screen.errorText() == null && !service.protectedContent

    fun update() {
        val tracks = service.player.currentTracks
        if (observed !== tracks) {
            observed = tracks
            embedded = tracks.playerTracks(C.TRACK_TYPE_TEXT).isNotEmpty()
        }
        val active = service.caption != null || tracks.isTypeSelected(C.TRACK_TYPE_TEXT)
        view.isVisible = available() && (active || embedded || owner.subtitleFile != null ||
            service.media?.hasText(service.quality) == true)
        if (active != view.isSelected) {
            view.isSelected = active
            view.setColorFilter(if (active) yellow else Color.WHITE)
            view.contentDescription = activity.uiText(if (active) "Desactivar subtítulos" else "Activar subtítulos")
        }
    }

    private fun toggle() {
        val entries = screen.embedded(C.TRACK_TYPE_TEXT)
        if (service.caption != null || entries.any { it.selected }) {
            if (service.caption != null) service.switchCaption(null)
            else service.selectEmbedded(C.TRACK_TYPE_TEXT, null)
            activity.message("Subtítulos desactivados")
            return
        }
        val choices = service.trackChoices
        val external = owner.subtitleFile?.track
        val public = service.media?.playableText(service.quality).orEmpty()
        val previous = choices.lastExternal?.takeIf { last ->
            last == external || public.any { it.url == last.uri.toString() }
        }
        val count = entries.size + public.size + if (external == null) 0 else 1
        val caption = previous ?: if (count == 1) external else null
        val inside = choices.lastEmbedded?.find(entries) { it.track.key }
            ?: entries.singleOrNull()?.takeIf { count == 1 }
        val track = public.singleOrNull()?.takeIf { count == 1 }
            ?: public.preferredCaption(activity.prefs.getString("subtitleLanguage", ""))
        val name = when {
            caption != null -> {
                service.switchCaption(caption)
                caption.code?.let { activity.trackTitle(it, caption.name) } ?: caption.name
            }
            inside != null -> {
                service.selectEmbedded(C.TRACK_TYPE_TEXT, inside.group, inside.index)
                inside.label
            }
            track != null -> {
                service.switchCaption(PlayerCaption(track.url.toUri(), track.label,
                    track.language, MimeTypes.TEXT_VTT))
                activity.trackTitle(track.language, track.label) +
                    if (track.auto) activity.uiText(" · Automáticos") else ""
            }
            else -> return screen.captionOptions()
        }
        activity.message(activity.uiFormat("Subtítulos activados · {0}", name))
    }
}
