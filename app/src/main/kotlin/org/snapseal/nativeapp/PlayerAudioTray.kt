package org.snapseal.nativeapp

import android.annotation.SuppressLint
import android.graphics.Typeface
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import androidx.core.view.isVisible
import kotlin.math.abs

/** Use the same timestamp lookup for the compact and full lyrics views. */
internal fun List<LyricLine>.verseAt(ms: Long): Int {
    if (firstOrNull()?.ms == null) return -1
    val found = binarySearchBy(ms) { it.ms }
    return if (found >= 0) found else -found - 2
}

internal fun List<LyricLine>.excerptStart(verse: Int): Int =
    (verse - 1).coerceIn(0, (size - 3).coerceAtLeast(0))

/** The compact card shares the parsed lyrics with the full screen. Keep the
 * previous/current/next lines visible without constructing another list. */
internal class CompactLyrics(private val activity: MainActivity, open: () -> Unit) {
    private val rows = List(3) { activity.label("", 16, activity.ink) }
    private var previous: List<LyricLine>? = null
    private var active = -1
    val view = with(activity) {
        column().apply {
            background = shape(surface, 12)
            pad(16, 16)
            put(row().apply {
                put(uiLabel("Letras", 16, ink, true), 0, full, 1f)
                put(row().apply {
                    gravity = Gravity.CENTER
                    background = shape(yellow, 18)
                    put(icon(R.drawable.player_fullscreen, blackInk), 16, 16, left = 12)
                    put(uiLabel("Letra completa", 12, blackInk, true), wrap, full, left = 4, right = 12)
                    action(open)
                }, wrap, 28)
            }, full, 32)
            rows.forEachIndexed { i, text -> put(text, full, 26, top = if (i == 0) 16 else 0) }
            isVisible = false
            action(open)
        }
    }

    fun update(lines: List<LyricLine>, verse: Int) {
        if (previous === lines && active == verse) return
        if (previous !== lines) view.isVisible = lines.any { it.words.isNotBlank() }
        previous = lines
        active = verse
        if (!view.isVisible) return
        val offset = lines.excerptStart(verse)
        for (i in rows.indices) {
            val line = lines.getOrNull(offset + i)
            val highlighted = offset + i == verse
            rows[i].apply {
                isVisible = line != null
                text = line?.words.orEmpty()
                setTextColor(if (highlighted || line?.ms == null) activity.ink else activity.soft)
                setTypeface(null, if (highlighted) Typeface.BOLD else Typeface.NORMAL)
            }
        }
    }
}

internal fun opensAudioQueue(dx: Float, dy: Float, density: Float, millis: Long) =
    dy < 0 && abs(dy) > abs(dx) && (-dy >= density * 42 || millis in 1..220 && -dy >= density * 18)

internal fun MainActivity.queueBadge(listen: Boolean, click: () -> Unit) = row().apply {
    val name = if (listen) "Escuchar" else "Reproducir todo"
    background = shape(yellow, 18)
    gravity = Gravity.CENTER
    put(icon(if (listen) R.drawable.ic_music else R.drawable.ic_play, blackInk), 16, 16, left = 12)
    put(uiLabel(name, 12, blackInk, true), wrap, full, left = 4, right = 14)
    contentDescription = uiText(name)
    action(click)
}

/** Dedicated grab area keeps vertical scrolling of the song and lyrics intact. */
@SuppressLint("ViewConstructor")
internal class AudioQueueGrip(
    private val activity: MainActivity,
    private val listen: (() -> Unit)? = null,
    private val open: () -> Unit
) : FrameLayout(activity) {
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val position = activity.label("", 12, activity.soft)
    private val numberFormat = java.text.NumberFormat.getIntegerInstance(resources.configuration.locales[0])
    private var downX = 0f
    private var downY = 0f
    private var moved = false

    init {
        background = activity.shape(activity.page, 12)
        elevation = context.dp(4).toFloat()
        isClickable = true
        isFocusable = true
        with(activity) {
            place(column().apply {
                gravity = Gravity.CENTER_HORIZONTAL
                put(View(activity).apply { background = shape(line, 2) }, 40, 4, top = 6)
                put(row().apply {
                    put(uiLabel(if (listen == null) "Todas las canciones" else "Todos los vídeos", 16, ink, true),
                        0, full, 1f, left = 16)
                    put(position, wrap, full, left = 8)
                    if (listen == null)
                        put(icon(R.drawable.player_down, soft).apply { rotation = 180f }, 22, 22, left = 10, right = 16)
                    else put(queueBadge(true, listen), wrap, 32, left = 10, right = 16)
                }, full, 44)
            })
        }
    }

    fun bind(index: Int, count: Int, enabled: Boolean = true) {
        isVisible = enabled && count > 1
        if (!isVisible) return
        position.isVisible = listen == null || resources.configuration.screenWidthDp >= 380
        position.text = activity.getString(R.string.player_seek_position,
            numberFormat.format(index + 1), numberFormat.format(count))
        contentDescription = activity.getString(R.string.player_queue_details, index + 1, count)
    }

    override fun performClick(): Boolean {
        super.performClick()
        open()
        return true
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val dx = event.rawX - downX
        val dy = event.rawY - downY
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                animate().cancel()
                downX = event.rawX
                downY = event.rawY
                moved = false
                isPressed = true
            }
            MotionEvent.ACTION_MOVE -> {
                if (maxOf(abs(dx), abs(dy)) > slop) {
                    moved = true
                    isPressed = false
                }
                if (moved && abs(dy) > abs(dx))
                    translationY = (dy * .5f).coerceIn(-context.dp(84).toFloat(), 0f)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                isPressed = false
                animate().translationY(0f).setDuration(140).start()
                val pull = opensAudioQueue(dx, dy, resources.displayMetrics.density, event.eventTime - event.downTime)
                if (event.actionMasked == MotionEvent.ACTION_UP && (!moved || pull)) performClick()
            }
        }
        return true
    }
}
