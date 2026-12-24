package org.snapseal.nativeapp

import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.FrameLayout
import androidx.core.view.isVisible
import android.widget.ListView
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.core.content.edit
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.metadata.vorbis.VorbisComment
import androidx.media3.extractor.metadata.id3.BinaryFrame
import androidx.media3.extractor.metadata.id3.TextInformationFrame
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.util.UUID

internal data class LyricLine(val ms: Long?, val words: String)
private const val MAX_LYRICS = 256 * 1024
private val stamp = Regex("""\[(?:(\d{1,2}):)?(\d{1,4}):([0-5]\d)(?:[.,:](\d{1,3}))?]""")
private val lyricTag = Regex("""\[[a-zA-Z]+:.*]""")
private val offsetPattern = Regex("""(?i)\[offset:\s*([+-]?\d{1,8})\s*]""")

/** LRC permits several timestamps on one line and a signed, file-wide offset. */
internal fun parseLyrics(input: String): List<LyricLine> {
    if (input.length > MAX_LYRICS || '\u0000' in input) return emptyList()
    val offset = offsetPattern.find(input)?.groupValues?.get(1)?.toLongOrNull() ?: 0
    val timed = mutableListOf<LyricLine>()
    val plain = mutableListOf<LyricLine>()
    for (line in input.removePrefix("\uFEFF").lineSequence().take(5000)) {
        val text = line.trim().take(2000)
        if (text.isEmpty()) continue
        val marks = stamp.findAll(text).take(40).toList()
        if (marks.isEmpty()) {
            if (!text.matches(lyricTag)) plain.add(LyricLine(null, text))
            continue
        }
        val words = stamp.replace(text, "").trim()
        for (mark in marks) {
            val (h, m, s, f) = mark.destructured
            val time = ((h.toLongOrNull() ?: 0) * 3600 + m.toLong() * 60 + s.toLong()) * 1000 +
                f.padEnd(3, '0').toLong() + offset
            timed.add(LyricLine(time.coerceAtLeast(0), words))
            if (timed.size >= 5000) break
        }
        if (timed.size >= 5000) break
    }
    if (timed.isEmpty()) return plain
    return timed.groupBy { it.ms }.map { (ms, lines) ->
        LyricLine(ms, lines.joinToString("\n") { it.words }.take(2000))
    }.sortedBy { it.ms }
}

private fun decodeLyrics(data: ByteArray): String {
    if (data.size > MAX_LYRICS) return ""
    val encoding = when {
        data.size >= 2 && data[0] == (-1).toByte() && data[1] == (-2).toByte() -> Charsets.UTF_16LE
        data.size >= 2 && data[0] == (-2).toByte() && data[1] == (-1).toByte() -> Charsets.UTF_16BE
        else -> Charsets.UTF_8
    }
    val text = String(data, encoding)
    return if (text.contains('\uFFFD') && encoding == Charsets.UTF_8)
        String(data, Charsets.ISO_8859_1) else text
}

@OptIn(UnstableApi::class)
private fun embeddedLyrics(tracks: Tracks): String? {
    for (group in tracks.groups) {
        for (index in 0 until group.length) {
            val metadata = group.getTrackFormat(index).metadata ?: continue
            for (i in 0 until metadata.length()) {
                val text = when (val frame = metadata[i]) {
                    is VorbisComment -> if (frame.key.uppercase() in setOf("LYRICS", "UNSYNCEDLYRICS"))
                        frame.value else null
                    is TextInformationFrame -> if (frame.description?.contains("lyrics", true) == true)
                        frame.values.firstOrNull() else null
                    is BinaryFrame -> if (frame.id == "USLT" && frame.data.size in 5..MAX_LYRICS) {
                        // ID3 USLT stores an encoding byte, three language bytes,
                        // the terminated description and then the lyric body.
                        val charset = when (frame.data[0].toInt()) {
                            1 -> Charsets.UTF_16
                            2 -> Charsets.UTF_16BE
                            3 -> Charsets.UTF_8
                            else -> Charsets.ISO_8859_1
                        }
                        String(frame.data, 4, frame.data.size - 4, charset)
                            .substringAfter('\u0000').trim('\uFEFF', '\u0000')
                    } else null
                    else -> null
                }
                if (!text.isNullOrBlank() && text.length <= MAX_LYRICS) return text
            }
        }
    }
    return null
}

internal class PlayerLyrics(private val screen: PlayerScreen, open: () -> Unit) {
    private val activity = screen.activity
    private val entry = screen.selected
    private val key = "player.lyrics." + UUID.nameUUIDFromBytes(entry.key.toByteArray())
    private val saved get() = if (entry.recordHistory) activity.prefs.getString(key, null)?.toUri() else null
    private val compactLyrics = CompactLyrics(activity, open)
    val compact get() = compactLyrics.view
    private var lines: List<LyricLine> = emptyList()
    private var highlight = -1
    private var manualUntil = 0L
    private var token = 0
    private val preview = VersePreview(activity) { index -> follow(index) }
    private val tools = activity.row().apply {
        gravity = Gravity.CENTER
        put(activity.uiLabel("Abrir letra", 14, activity.ink, true).apply {
            pad(16)
            action { pick() }
        }, wrap, full)
        if (entry.canLookUpLyrics()) put(activity.buttonIcon(R.drawable.ic_search, "Buscar letra") {
            search()
        }, 44, 44)
        put(activity.buttonIcon(R.drawable.ic_more, "Opciones de letra") { actions() }, 44, 44)
    }
    private val adapter = object : BaseAdapter() {
        override fun getCount() = lines.size
        override fun getItem(position: Int) = lines[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, recycled: View?, parent: ViewGroup): View {
            val line = getItem(position)
            val active = position == highlight
            val text = recycled as? TextView ?: activity.label("", 16, lines = 8).apply {
                gravity = Gravity.CENTER
                pad(18, 8)
            }
            text.text = line.words
            text.setTextColor(if (active || line.ms == null) activity.ink else activity.soft)
            text.setTypeface(null, if (active) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
            return text
        }
    }
    private val list = ListView(activity).apply {
        divider = null
        adapter = this@PlayerLyrics.adapter
        isVerticalScrollBarEnabled = false
        setOnItemClickListener { _, _, index, _ -> follow(index) }
        setOnScrollListener(object : AbsListView.OnScrollListener {
            override fun onScrollStateChanged(view: AbsListView, state: Int) {
                if (state == AbsListView.OnScrollListener.SCROLL_STATE_TOUCH_SCROLL &&
                    lines.firstOrNull()?.ms != null) {
                    manualUntil = Long.MAX_VALUE
                    previewLine(view)
                } else if (state == AbsListView.OnScrollListener.SCROLL_STATE_IDLE && manualUntil > 0) {
                    manualUntil = SystemClock.elapsedRealtime() + 4000L
                }
            }
            override fun onScroll(view: AbsListView, first: Int, count: Int, total: Int) {
                if (manualUntil > 0L && count > 0) previewLine(view)
            }
        })
    }
    private val note = activity.label("", 14, activity.soft, lines = 4).apply { gravity = Gravity.CENTER }
    val view = activity.column().apply {
        put(note, full, 0, 1f, left = 12, right = 12)
        put(list, full, 0, 1f)
        put(FrameLayout(activity).apply {
            place(tools)
            place(preview.view)
        }, full, 44)
    }

    private fun previewLine(list: AbsListView) {
        if (!screen.showLyrics || screen.svc.current !== entry || !screen.player.isCurrentMediaItemSeekable) return
        val index = list.pointToPosition(list.width / 2, list.height / 2)
        val line = lines.getOrNull(index) ?: return
        val time = line.ms ?: return
        if (screen.player.duration > 0 && time >= screen.player.duration) {
            preview.hide()
            tools.isVisible = true
            return
        }
        tools.isVisible = false
        preview.show(index, line)
    }

    private fun follow(index: Int? = null) {
        if (screen.svc.current !== entry || !screen.showLyrics || screen.pip) return
        val player = screen.player
        val time = index?.let { lines.getOrNull(it)?.ms }
        if (time != null && player.isCurrentMediaItemSeekable && (player.duration <= 0 || time < player.duration))
            player.seekTo(time)
        resetPreview()
        tick()
    }

    fun resetPreview() {
        manualUntil = 0L
        highlight = -2
        preview.hide()
        tools.isVisible = true
    }

    fun load() {
        entry.sessionLyrics?.let { setLines(it); return }
        val uri = saved
        if (uri != null) read(uri, false) else embedded()
    }

    private fun embedded() {
        val currentToken = ++token
        val tracks = screen.player.currentTracks
        screen.scope.launch {
            val rows = withContext(Dispatchers.Default) { parseLyrics(embeddedLyrics(tracks).orEmpty()) }
            if (currentToken == token) setLines(rows)
        }
    }

    private fun setLines(rows: List<LyricLine>) {
        lines = rows
        resetPreview()
        list.visibility = if (rows.isEmpty()) View.GONE else View.VISIBLE
        note.visibility = if (rows.isEmpty()) View.VISIBLE else View.GONE
        note.setText(R.string.player_lyrics_prompt)
        adapter.notifyDataSetChanged()
        tick()
    }

    private fun pick() {
        activity.playback.pickDocument { uri ->
            if (screen.svc.current === entry) read(uri, true)
        }
    }

    private fun search(): Unit = with(activity) {
        val meta = screen.player.mediaMetadata
        val name = meta.title?.toString()?.takeIf { it.isNotBlank() }
            ?: screen.clip?.title ?: entry.title
        val artist = meta.artist?.toString()?.takeIf { it.isNotBlank() } ?: screen.clip?.author.orEmpty()
        val text = if (artist.isNotBlank() && !name.contains(artist, true)) "$artist $name" else name
        val length = (screen.player.duration.coerceAtLeast(0) / 1000).coerceAtMost(86400).toInt()
        findLyrics(entry, text, length, { screen.svc.current === entry && view.isAttachedToWindow }) {
            token++
            entry.sessionLyrics = it
            setLines(it)
        }
    }

    private fun actions(): Unit = with(activity) {
        sheet(column().apply {
            if (entry.canLookUpLyrics()) put(option(R.drawable.ic_search, "Buscar letra", "LRCLIB") {
                pop()
                search()
            })
            if (entry.sessionLyrics != null) put(option(R.drawable.ic_close, "Quitar la letra de LRCLIB") {
                pop()
                entry.sessionLyrics = null
                load()
            })
            put(option(R.drawable.ic_folder, "Abrir letra", "Archivos LRC o TXT") { pop(); pick() })
            if (saved != null) put(option(R.drawable.ic_close, "Desvincular letra", "El archivo se conserva.") {
                pop()
                remember(null)
                load()
            })
        })
    }

    private fun remember(next: Uri?) {
        if (!entry.recordHistory) {
            if (next != null) activity.message("La letra estará disponible durante esta sesión.")
            return
        }
        val previous = saved
        if (next == previous) return
        val resolver = activity.contentResolver
        if (next != null) runCatching {
            resolver.takePersistableUriPermission(next, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }.onFailure {
            activity.message("La letra estará disponible durante esta sesión.")
            return
        }
        activity.prefs.edit { putString(key, next?.toString()) }
        if (previous != null && activity.prefs.all.values.none { it == previous.toString() }) {
            runCatching { resolver.releasePersistableUriPermission(previous, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        }
    }

    private fun read(uri: Uri, importing: Boolean) {
        val currentToken = ++token
        screen.scope.launch {
            val rows = withContext(Dispatchers.IO) {
                runCatching {
                    val data = activity.contentResolver.openInputStream(uri)?.use { stream ->
                        val output = ByteArrayOutputStream()
                        val buffer = ByteArray(8192)
                        while (output.size() <= MAX_LYRICS) {
                            val n = stream.read(buffer)
                            if (n < 0) break
                            output.write(buffer, 0, n)
                        }
                        output.toByteArray()
                    }
                    if (data == null) emptyList() else parseLyrics(decodeLyrics(data))
                }.getOrDefault(emptyList())
            }
            if (currentToken != token) return@launch
            if (rows.isEmpty()) {
                if (importing) activity.message("Selecciona un LRC o TXT de hasta 256 KB.")
                // A temporarily unavailable provider should not unlink the document.
                else embedded()
            } else {
                if (importing) {
                    entry.sessionLyrics = null
                    remember(uri)
                }
                setLines(rows)
            }
        }
    }

    fun tick() {
        val index = lines.verseAt(screen.player.currentPosition)
        compactLyrics.update(lines, index)
        if (!screen.showLyrics || SystemClock.elapsedRealtime() < manualUntil) return
        if (manualUntil > 0L) resetPreview()
        if (index == highlight) return
        highlight = index
        adapter.notifyDataSetChanged()
        if (index >= 0) list.smoothScrollToPositionFromTop(index, list.height * 2 / 5, 200)
    }
}
