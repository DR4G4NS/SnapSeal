package org.snapseal.nativeapp

import android.content.Context
import androidx.core.content.edit
import androidx.media3.common.Player
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal const val PLAY_REMEMBER = "player.rememberMusic"
private const val MAX_MUSIC_ITEMS = 250
private const val MAX_MUSIC_LENGTH = 900_000

internal val Context.musicRestore get() = getSharedPreferences("music_restore", Context.MODE_PRIVATE)

internal val Context.rememberMusic get() = prefs.getBoolean(PLAY_REMEMBER, true) &&
    prefs.getBoolean("watchHistory", true)

/** Clearing watched history also invalidates every pending write for this queue. */
fun Context.clearPlaybackQueue() {
    val store = musicRestore
    val generation = store.getLong("generation", 0L) + 1
    store.edit {
        clear()
        putLong("generation", generation)
    }
}

/** Automatic playback records hold the permanent page supplied by the user.
 * A public link to a media file may still be saved explicitly in a list. */
internal fun playbackHistoryPage(url: String): String? {
    if (url.isBlank()) return null
    val page = if ('#' in url) rememberedUrl(url) ?: return null else url
    if (!shareablePage(page) || mediaUrl(page) != null || linkIn(page) != page) return null
    return page
}

internal fun String.playbackText(): String =
    if ("://" in this || startsWith("content:", true) || startsWith("file:", true) || '?' in this && '=' in this)
        "" else trim().take(160).filterNot { it.isISOControl() }.trimEnd { it.isHighSurrogate() }

private fun Clip.restorableMusic(): Clip? {
    if (live || playlist || itemIndex < 0) return null
    val page = playbackHistoryPage(url) ?: return null
    if (isCollectionUrl(page)) return null
    val name = browserTitle(title.playbackText(), page)
    // Long-lived public page links only. Redact artwork, stream addresses,
    // author URLs, descriptions and HTTP request headers from the saved state.
    return Clip(page, name, seconds = seconds.coerceAtLeast(0), itemIndex = itemIndex)
}

internal data class SavedMusic(
    val clips: List<Clip>,
    val selected: Int,
    val positionMs: Long,
    val generation: Long
) {
    val entry = PlayEntry(clip = clips[selected], music = true)
    fun validFor(context: Context) = context.rememberMusic &&
        context.musicRestore.getLong("generation", 0L) == generation
    fun encode(): String = JSONObject().apply {
        put("version", 1)
        put("selected", selected)
        put("clips", JSONArray(clips.map { clip ->
            JSONObject().put("url", clip.url).put("title", clip.title)
                .put("index", clip.itemIndex).put("seconds", clip.seconds)
        }))
    }.toString()

    companion object {
        fun capture(
            queue: List<PlayEntry>, active: PlayEntry, generation: Long, audioQueue: Boolean = false
        ): SavedMusic? {
            if (active.local != null || active.short || active.live || !active.recordHistory || active.clip == null)
                return null
            val current = queue.indexOf(active)
            if (current < 0) return null
            val from = (current - MAX_MUSIC_ITEMS / 2).coerceIn(0, (queue.size - MAX_MUSIC_ITEMS).coerceAtLeast(0))
            val items = mutableListOf<Clip>()
            var selected = -1
            for (index in from until minOf(queue.size, from + MAX_MUSIC_ITEMS)) {
                val entry = queue[index]
                if (entry.local != null || entry.short || entry.live || !entry.recordHistory ||
                    !audioQueue && !entry.music && entry !== active)
                    continue
                val clip = entry.clip?.restorableMusic() ?: continue
                if (entry === active) selected = items.size
                items.add(clip)
            }
            if (selected < 0) return null
            return SavedMusic(items, selected, 0L, generation)
        }

        fun decode(raw: String, positionMs: Long, generation: Long): SavedMusic? {
            if (raw.length !in 1..MAX_MUSIC_LENGTH) return null
            return runCatching {
                val data = JSONObject(raw)
                if (data.optInt("version") != 1) return null
                val items = data.getJSONArray("clips")
                if (items.length() !in 1..MAX_MUSIC_ITEMS) return null
                val selected = data.getInt("selected")
                if (selected !in 0 until items.length()) return null
                val clips = List(items.length()) { index ->
                    val row = items.getJSONObject(index)
                    Clip(row.getString("url"), row.getString("title"),
                        seconds = row.optInt("seconds"), itemIndex = row.optInt("index"))
                        .restorableMusic() ?: return null
                }
                val duration = clips[selected].seconds * 1000L
                val offset = if (positionMs < 0 || duration > 0 && positionMs >= duration - 3000) 0L
                    else positionMs.coerceAtMost(7 * 24 * 60 * 60_000L)
                SavedMusic(clips, selected, offset, generation)
            }.getOrNull()
        }
    }
}

internal suspend fun Context.loadRememberedMusic(): SavedMusic? = withContext(Dispatchers.IO) {
    if (!rememberMusic) return@withContext null
    val store = musicRestore
    val values = store.all
    val raw = values["queue"] ?: return@withContext null
    val saved = (raw as? String)?.let {
        SavedMusic.decode(it, values["position"] as? Long ?: 0L, values["generation"] as? Long ?: 0L)
    }
    val canonical = saved?.encode()
    if (canonical != raw) withContext(Dispatchers.Main.immediate) {
        // The player writes and clears this preference on the main thread.
        // Never overwrite a newer queue or resurrect one the user just cleared.
        if (rememberMusic && store.all == values) store.edit {
            if (canonical == null) {
                remove("queue")
                remove("position")
            } else putString("queue", canonical)
        }
    }
    saved
}

/**
 * Capture only after real playback has started. Queue serialization runs off
 * the player thread. The generation guard prevents a late completion from
 * restoring data after clearing history or switching off the setting.
 */
internal class MusicMemory(private val svc: PlaybackService, private val scope: CoroutineScope) {
    private var generation: Long? = null
    private var active: PlayEntry? = null
    private var items = emptyList<PlayEntry>()
    private var write: Job? = null
    private var timer: Job? = null
    private var stored = false
    private var capturedAudioQueue = false
    private var savedInSession = false

    fun begin() {
        checkpoint()
        timer?.cancel()
        write?.cancel()
        active = null
        items = emptyList()
        stored = false
        savedInSession = false
        generation = if (svc.rememberMusic) svc.musicRestore.getLong("generation", 0L) else null
    }

    fun restored(saved: SavedMusic) {
        // Explicit Stop should also dismiss a restored queue if its first
        // public page has expired before the player can report a first frame.
        if (generation == saved.generation && saved.validFor(svc)) savedInSession = true
    }

    private fun valid() = generation != null && svc.rememberMusic &&
        svc.musicRestore.getLong("generation", 0L) == generation

    private fun offset(): Long {
        val player = svc.player
        val duration = player.duration
        val elapsed = player.currentPosition.coerceAtLeast(0L)
        return if (player.playbackState == Player.STATE_ENDED || duration > 0 && elapsed >= duration - 3000)
            0L else elapsed
    }

    fun checkpoint() {
        if (stored && !svc.live && svc.audioOnly && active === svc.current && active === svc.played && valid())
            svc.musicRestore.edit { putLong("position", offset()) }
    }

    fun changed() {
        val current = svc.current ?: return
        val stamp = generation ?: return
        if (current !== svc.played || svc.live || !svc.audioOnly || current.clip == null ||
            current.short || !current.recordHistory || !valid()) return
        if (active === current && items == svc.queue && capturedAudioQueue == svc.audioQueue) return
        active = current
        val captured = svc.queue.toList()
        val audioQueue = svc.audioQueue
        capturedAudioQueue = audioQueue
        items = captured
        stored = false
        write?.cancel()
        write = scope.launch {
            val raw = withContext(Dispatchers.Default) {
                SavedMusic.capture(captured, current, stamp, audioQueue)?.encode()
            } ?: return@launch
            if (raw.length > MAX_MUSIC_LENGTH || !valid()) return@launch
            if (current !== svc.current || svc.live) {
                active = null
                return@launch
            }
            svc.musicRestore.edit {
                putString("queue", raw)
                putLong("position", offset())
            }
            stored = true
            savedInSession = true
        }
    }

    fun playing(running: Boolean) {
        timer?.cancel()
        if (!running) {
            checkpoint()
            return
        }
        changed()
        if (svc.live || !svc.audioOnly || active == null || active !== svc.current || !valid()) return
        timer = scope.launch {
            while (isActive && !svc.live && svc.audioOnly && svc.player.isPlaying && active === svc.current && valid()) {
                delay(15_000)
                checkpoint()
            }
        }
    }

    fun stop() {
        timer?.cancel()
        write?.cancel()
        if (savedInSession && valid()) svc.clearPlaybackQueue()
        active = null
        items = emptyList()
        stored = false
        savedInSession = false
        generation = null
    }
}
