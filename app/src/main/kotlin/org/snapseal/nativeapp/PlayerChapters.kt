package org.snapseal.nativeapp

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Paint
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.widget.SeekBar
import androidx.annotation.OptIn
import androidx.core.view.isVisible
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.metadata.id3.ChapterFrame
import androidx.media3.extractor.metadata.id3.TextInformationFrame
import androidx.media3.extractor.metadata.vorbis.VorbisComment
import kotlin.math.abs

private const val CHAPTER_LIMIT = 500
private val chapterTag = Regex("""CHAPTER([0-9]{1,4})(NAME)?""", RegexOption.IGNORE_CASE)
private val chapterTimestamp = Regex("""([0-9]{1,3}):([0-5][0-9]):([0-5][0-9])(?:[.,]([0-9]{1,3}))?""")

internal fun chapterTimes(items: List<Chapter>, duration: Long): List<Chapter> =
    items.asSequence().filter { it.startMs >= 0 && (duration <= 0 || it.startMs < duration) }
        .map { it.copy(title = it.title.trim().take(300)) }
        .distinctBy { it.startMs }.take(CHAPTER_LIMIT).sortedBy { it.startMs }.toList()

/** Standard CHAPTER001 and CHAPTER001NAME tags may arrive in either order. */
internal class ChapterTags {
    private val names = mutableMapOf<Int, String>()
    private val times = mutableMapOf<Int, Long>()

    fun add(key: String, value: String) {
        val match = chapterTag.matchEntire(key) ?: return
        val index = match.groupValues[1].toInt()
        if (match.groupValues[2].isNotEmpty()) {
            if (names.size < CHAPTER_LIMIT) names[index] = value.trim().take(300)
            return
        }
        if (times.size >= CHAPTER_LIMIT) return
        val stamp = chapterTimestamp.matchEntire(value.trim()) ?: return
        val (h, m, s, ms) = stamp.destructured
        times[index] = ((h.toLong() * 60 + m.toLong()) * 60 + s.toLong()) * 1000 +
            ms.padEnd(3, '0').toLong()
    }

    fun all() = times.map { (id, ms) -> Chapter(names[id].orEmpty(), ms) }
}

@OptIn(UnstableApi::class)
internal fun trackChapters(tracks: Tracks, duration: Long): List<Chapter> {
    val frames = mutableListOf<Chapter>()
    val tags = ChapterTags()
    for (group in tracks.groups) {
        for (i in 0 until group.length) {
            val metadata = group.getTrackFormat(i).metadata ?: continue
            for (n in 0 until minOf(metadata.length(), 1500)) {
                when (val frame = metadata[n]) {
                    is ChapterFrame -> {
                        var title = ""
                        for (sub in 0 until minOf(frame.subFrameCount, 64)) {
                            val label = frame.getSubFrame(sub) as? TextInformationFrame ?: continue
                            if (label.id == "TIT2") {
                                title = label.values.firstOrNull().orEmpty()
                                break
                            }
                        }
                        frames.add(Chapter(title, frame.startTimeMs.toLong()))
                        if (frames.size >= CHAPTER_LIMIT) return chapterTimes(frames, duration)
                    }
                    is VorbisComment -> tags.add(frame.key, frame.value)
                    is TextInformationFrame -> frame.description?.let { key ->
                        tags.add(key, frame.values.firstOrNull().orEmpty())
                    }
                }
            }
        }
    }
    return chapterTimes(frames + tags.all(), duration)
}

internal fun PlayerScreen.chapterName(index: Int): String {
    val chapter = svc.chapters.getOrNull(index) ?: return ""
    return chapter.title.ifBlank { activity.uiFormat("Capítulo {0}", (index + 1).toString()) }
}

internal fun PlayerScreen.chapterAt(ms: Long): String = chapterName(svc.chapters.playingChapter(ms))

/** Preserve Android's native seek accessibility and paint boundaries on top
 * of its existing track. Omit crowded ticks and the area under the thumb. */
@SuppressLint("ViewConstructor")
internal class ChapterSlider(activity: MainActivity) : SeekBar(activity) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xd5000000.toInt()
        strokeWidth = resources.displayMetrics.density * 1.5f
    }
    private val space = activity.dp(6).toFloat()
    private var chapters = emptyList<Chapter>()
    private var duration = 0L
    var cancelling = false
        private set

    // A resize can cancel the drag while the finger remains down. AbsSeekBar
    // would otherwise interpret its eventual UP as a new tap at the new scale.
    private var interrupted = false

    // AbsSeekBar calls onStopTrackingTouch for cancellation as well as a
    // deliberate release. Keep accessibility and keyboard seeks unchanged.
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) interrupted = false
        if (interrupted) return true
        cancelling = event.actionMasked == MotionEvent.ACTION_CANCEL
        return try { super.dispatchTouchEvent(event) } finally { cancelling = false }
    }

    fun cancelDrag() {
        val now = SystemClock.uptimeMillis()
        val event = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
        try { dispatchTouchEvent(event) } finally {
            interrupted = true
            event.recycle()
        }
    }

    fun bind(marks: List<Chapter>, length: Long) {
        if (marks === chapters && duration == length) return
        chapters = marks
        duration = length
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (duration <= 0 || chapters.isEmpty()) return
        val span = width - paddingLeft - paddingRight
        if (span <= 0) return
        val center = (height + paddingTop - paddingBottom) / 2f
        val thumb = span * progress.toFloat() / max.coerceAtLeast(1)
        var previous = 0f
        for (i in chapters.indices) {
            val x = span.toFloat() * chapters[i].startMs / duration
            if (x < previous + space || x >= span - space || abs(x - thumb) < space * 1.4f) continue
            previous = x
            val drawn = if (layoutDirection == LAYOUT_DIRECTION_RTL) width - paddingRight - x else paddingLeft + x
            canvas.drawLine(drawn, center - space / 2, drawn, center + space / 2, paint)
        }
    }
}

/** The expanded chapter controls are only built for a local or audio panel. */
internal class ChapterStrip(private val screen: PlayerScreen) {
    private val activity = screen.activity
    private val owner = screen.selected
    private var current = -2
    private var items = emptyList<Chapter>()
    private val previous = activity.buttonIcon(R.drawable.player_previous, "Capítulo anterior") { move(-1) }
    private val next = activity.buttonIcon(R.drawable.player_next, "Capítulo siguiente") { move(1) }
    private val name = activity.label("", 13, activity.ink, true).apply {
        gravity = Gravity.CENTER
        action { if (screen.svc.current === owner) screen.chapters() }
    }
    val view = activity.row().apply {
        isVisible = false
        background = activity.shape(activity.surface, 20)
        put(previous, 42, 42)
        put(name, 0, full, 1f)
        put(next, 42, 42)
    }

    private fun move(amount: Int) {
        val service = screen.svc
        if (service.current !== owner || service.live || !screen.player.isCurrentMediaItemSeekable) return
        val index = service.chapters.playingChapter(screen.player.currentPosition)
        val target = service.chapters.getOrNull(index + amount) ?: return
        screen.player.seekTo(target.startMs)
    }

    fun tick(position: Long) {
        val marks = screen.svc.chapters
        val index = marks.playingChapter(position)
        if (current == index && items === marks) return
        current = index
        items = marks
        view.isVisible = marks.isNotEmpty() && !screen.live
        if (!view.isVisible) return
        name.text = if (index < 0) activity.uiText("Capítulos") else screen.chapterName(index)
        previous.isEnabled = index > 0
        next.isEnabled = index < marks.lastIndex
        previous.alpha = if (previous.isEnabled) 1f else .35f
        next.alpha = if (next.isEnabled) 1f else .35f
    }
}
