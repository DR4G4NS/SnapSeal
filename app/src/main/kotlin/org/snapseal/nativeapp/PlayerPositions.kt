package org.snapseal.nativeapp

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import androidx.media3.common.Player
import java.net.URI
import java.security.MessageDigest
import java.util.Base64
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

internal const val PLAY_RESUME_VIDEO = "resumeVideo"
private const val POSITION_LIMIT = 200
private const val GENERATION = "generation"
private val mediaStorePath = Regex("""^/[A-Za-z0-9_-]+/(?:video/media|file|downloads)/[0-9]+$""")

internal val Context.videoPositionStore: SharedPreferences
    get() = getSharedPreferences("video_positions", Context.MODE_PRIVATE)

private val Context.resumeEnabled get() =
    prefs.getBoolean(PLAY_RESUME_VIDEO, true) && prefs.getBoolean("watchHistory", true)

/** Use the page supplied by the user, never a resolved CDN or media URL. */
internal fun PlayEntry.publicPage(): String? {
    if (!recordHistory || local != null) return null
    val page = clip?.url ?: return null
    if (screenAsset(page) == null || mediaUrl(page) != null) return null
    return rememberedUrl(page)
}

private fun fingerprint(identity: String): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(identity.toByteArray(Charsets.UTF_8))
    return Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
}

/** The preference file contains only opaque identifiers and numeric values.
 * No filenames, media titles, user names, raw URLs or signed stream addresses. */
internal fun PlayEntry.positionKey(): String? {
    if (!recordHistory || live || short || music) return null
    val file = local
    if (file != null) {
        if (file.stage != Stage.DONE || file.privateDownload || file.format.audio) return null
        val id = runCatching { URI(file.uri) }.getOrNull() ?: return null
        if (id.scheme != "content" || id.rawAuthority != "media" || id.query != null || id.fragment != null ||
            !mediaStorePath.matches(id.rawPath.orEmpty())) return null
        return fingerprint("media:${file.uri}:${file.size}")
    }
    val item = clip ?: return null
    val page = publicPage() ?: return null
    if (item.playlist || item.itemIndex < 0 || isCollectionUrl(page) || isChannelUrl(page) ||
        URI(page).path.orEmpty().startsWith("/shorts/")) return null
    return fingerprint("video:${item.itemIndex}:$page")
}

internal data class VideoPosition(val elapsed: Long, val duration: Long, val saved: Long) {
    val fraction: Float get() = elapsed.toFloat() / duration
    fun encode() = "$saved:$duration:$elapsed"
    fun matches(length: Long): Boolean = length > 0 && abs(length - duration) <= maxOf(2000L, duration / 100)

    companion object {
        fun create(elapsed: Long, duration: Long, saved: Long): VideoPosition? {
            if (duration !in 30_000L..604_800_000L || saved < 0 || elapsed < 5000L ||
                elapsed >= duration - maxOf(10_000L, duration / 20)) return null
            return VideoPosition(elapsed, duration, saved)
        }

        fun decode(raw: String?): VideoPosition? {
            if (raw == null || raw.length !in 5..64) return null
            val fields = raw.split(':')
            if (fields.size != 3) return null
            return create(fields[2].toLongOrNull() ?: return null, fields[1].toLongOrNull() ?: return null,
                fields[0].toLongOrNull() ?: return null)
        }
    }
}

fun Context.clearPlaybackPositions() {
    val store = videoPositionStore
    val generation = store.getLong(GENERATION, 0L) + 1
    store.edit {
        clear()
        putLong(GENERATION, generation)
    }
}

fun Context.forgetPlaybackPosition(clip: Clip) {
    val key = PlayEntry(clip = clip).positionKey() ?: return
    val store = videoPositionStore
    val current = PlaybackService.instance?.current?.positionKey()
    store.edit {
        remove(key)
        // A periodic checkpoint must not undo an explicit history deletion.
        if (key == current) putLong(GENERATION, store.getLong(GENERATION, 0L) + 1)
    }
}

fun Context.playbackFraction(clip: Clip): Float {
    if (!resumeEnabled) return 0f
    return playbackFraction(clip, PlayEntry(clip = clip).positionKey())
}

/** A visible card already computed its preference key during observer registration. */
internal fun Context.playbackFraction(clip: Clip, key: String?): Float {
    if (key == null || !resumeEnabled) return 0f
    val point = VideoPosition.decode(videoPositionStore.getString(key, null)) ?: return 0f
    return if (clip.seconds > 0 && !point.matches(clip.seconds * 1000L)) 0f else point.fraction
}

private fun SharedPreferences.writePosition(key: String, point: VideoPosition) {
    val evicted = if (contains(key)) emptyList() else {
        val saved = all.filterKeys { it != GENERATION }
        if (saved.size < POSITION_LIMIT) emptyList() else saved.entries
            .sortedBy { VideoPosition.decode(it.value as? String)?.saved ?: 0L }
            .take(saved.size - POSITION_LIMIT + 1).map { it.key }
    }
    edit {
        evicted.forEach { remove(it) }
        putString(key, point.encode())
    }
}

/** Bound to one service, never an Activity. The live flag and seekable duration
 * must be known before applying an old position, so resolution alone cannot
 * turn a live window or a different video into a restored session. */
internal class VideoPositions(private val service: PlaybackService, private val scope: CoroutineScope) {
    private val store get() = service.videoPositionStore
    private var generation = 0L
    private var owner: PlayEntry? = null
    private var key: String? = null
    private var pending: VideoPosition? = null
    private var timer: Job? = null
    private var offer = 0L

    fun begin(canResume: Boolean) {
        val entry = service.current ?: return
        if (!service.resumeEnabled || service.audioOnly) return
        val id = entry.positionKey() ?: return
        generation = store.getLong(GENERATION, 0L)
        owner = entry
        key = id
        pending = if (canResume) VideoPosition.decode(store.getString(id, null)) else null
    }

    private fun valid() = key != null && service.current === owner && !service.live &&
        !service.audioOnly && service.resumeEnabled && store.getLong(GENERATION, 0L) == generation

    fun ready() {
        val point = pending ?: return
        pending = null
        val player = service.player
        if (!valid() || !player.isCurrentMediaItemSeekable || player.currentPosition > 1500L) return
        if (!point.matches(player.duration)) {
            key?.let { id -> store.edit { remove(id) } }
            return
        }
        offer = point.elapsed
        player.seekTo(point.elapsed)
    }

    fun takeOffer(): Long {
        if (offer <= 0L || !valid()) return 0L
        val saved = offer
        offer = 0L
        return saved.takeIf { abs(service.player.currentPosition - it) < 8000L } ?: 0L
    }

    fun checkpoint() {
        val id = key ?: return
        val player = service.player
        if (!valid() || owner !== service.played || pending != null || player.playerError != null ||
            !player.isCurrentMediaItemSeekable || player.duration <= 0L ||
            player.playbackState == Player.STATE_IDLE) return
        val point = VideoPosition.create(player.currentPosition, player.duration, System.currentTimeMillis())
        if (point == null || player.playbackState == Player.STATE_ENDED) {
            if (store.contains(id)) store.edit { remove(id) }
        } else store.writePosition(id, point)
    }

    fun playing(running: Boolean) {
        timer?.cancel()
        if (!running) {
            checkpoint()
            return
        }
        if (!valid()) return
        timer = scope.launch {
            while (isActive && service.player.isPlaying && valid()) {
                delay(15_000)
                checkpoint()
            }
        }
    }

    fun finish() {
        checkpoint()
        timer?.cancel()
        timer = null
        owner = null
        key = null
        pending = null
        offer = 0L
    }
}
