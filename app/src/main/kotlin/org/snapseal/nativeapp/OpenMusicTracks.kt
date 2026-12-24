package org.snapseal.nativeapp

import android.view.View
import android.widget.LinearLayout

private const val tracksPerPage = 12

/** Append rows from this document in small groups. Opening a row is the only action
 * that requests another publication. The underlying sheet keeps its scroll position. */
internal fun MainActivity.musicTracks(
    body: LinearLayout, page: OpenMusicPage, select: (OpenMusicTrack) -> Unit
) {
    if (!page.origin.collection || page.tracks.isEmpty()) return
    val heading = if (page.origin.kind == "album") "Pistas de este álbum" else "Pistas de esta lista"
    body.put(uiLabel(heading, 16, ink, true, lines = 2).apply {
        isAccessibilityHeading = true
    }, top = 18, bottom = 6)
    val entries = column()
    body.put(entries)
    var loaded = 0
    fun append() {
        val end = minOf(page.tracks.size, loaded + tracksPerPage)
        for (index in loaded until end) {
            val track = page.tracks[index]
            val ordinal = uiFormat("Pista {0}", track.position.toString())
            val title = track.title.ifBlank { ordinal }
            val time = if (track.seconds > 0) durationText(track.seconds) else ""
            entries.put(row().apply {
                minimumHeight = dp(56)
                pad(2, 8)
                val details = column().apply {
                    put(label(title, 15, ink, true, lines = 2))
                    if (track.artist.isNotBlank()) put(label(track.artist, 13, soft, lines = 2), top = 3)
                }
                if (track.title.isNotBlank()) put(label(track.position.toString(), 13, soft), wrap, wrap, right = 10)
                put(details, 0, wrap, 1f)
                if (time.isNotEmpty()) put(label(time, 13, soft), wrap, wrap, left = 8)
                put(icon(R.drawable.ic_forward, soft), 17, 17, left = 8)
                contentDescription = listOf(ordinal.takeIf { track.title.isNotBlank() }.orEmpty(),
                    uiFormat("Abrir ficha de {0}", title), track.artist, time)
                    .filter(String::isNotBlank).joinToString(", ")
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
                for (i in 0 until childCount) getChildAt(i).importantForAccessibility =
                    View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                action { if (canFinishAction(this)) select(track) }
            })
        }
        loaded = end
    }
    append()
    if (loaded < page.tracks.size) {
        lateinit var more: View
        more = pill("Mostrar más pistas", false) {
            append()
            if (loaded == page.tracks.size) more.visibility = View.GONE
        }
        body.put(more, full, 48, top = 8)
    }
}
