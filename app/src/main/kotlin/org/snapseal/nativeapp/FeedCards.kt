package org.snapseal.nativeapp

import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.HorizontalScrollView
import androidx.core.view.isGone
import androidx.core.view.isNotEmpty

internal interface SearchVideoCard {
    val view: View
    fun bind(clip: Clip)
}

internal fun MainActivity.feedCard(clip: Clip, batch: () -> List<Clip>, menu: (() -> Unit)?,
                                   open: (() -> Unit)?): View =
    FeedVideoCard(this, batch, menu, open).apply { bind(clip) }.view

internal fun FrameLayout.bindCreator(activity: MainActivity, clip: Clip, author: String, avatar: String) {
    removeAllViews()
    background = null
    if (author.isEmpty()) return
    place(activity.playerAvatar(author, avatar, 32, clip), 32, 32)
    if (clip.live) {
        background = activity.shape(Color.TRANSPARENT, 20).apply { setStroke(activity.dp(2), FEED_LIVE) }
        place(activity.icon(R.drawable.ic_feed_live, Color.WHITE).apply {
            background = activity.shape(FEED_LIVE, 4)
            contentDescription = activity.uiText("EN DIRECTO")
            pad(0, 1)
        }, 30, 14, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
    }
}

/** The action closures always read the current item, including after a long scroll. */
internal class FeedVideoCard(
    private val activity: MainActivity, private val batch: () -> List<Clip>,
    private val menu: (() -> Unit)? = null, private val open: (() -> Unit)? = null,
    private val recommendation: Boolean = false
) : SearchVideoCard {
    private lateinit var current: Clip
    private val thumbnail = OnlineCover(activity, if (recommendation) 9 else 6, large = true)
    private val cover = FeedPlayerSlot(activity) { activity.batchFromVideo(current, batch, menu) }
    private val authorSlot = FrameLayout(activity)
    private val title = activity.label("", 14, activity.ink, false, 2)
    private val stats = activity.label("", 12, activity.soft, lines = 2)
    private val listen = activity.buttonIcon(R.drawable.ic_listen, "") {
        if (cover.targets(current)) activity.playback.listenFromFeed(cover, current)
        else activity.playback.open(current, true)
    }.apply { pad(9, 9) }
    private val download = activity.buttonIcon(R.drawable.ic_download, "") {
        activity.choose(current.url, itemIndex = current.itemIndex)
    }.apply { pad(8, 8) }
    private val more = activity.buttonIcon(R.drawable.ic_more, "", activity.soft) {
        if (menu != null) menu() else activity.onlineMenu(current, batch())
    }.apply { pad(10, 9) }
    private val actions = activity.row().apply {
        if (!recommendation) put(listen, 40, 40)
        put(download, 40, 40)
        put(more, 40, 40)
    }
    private val metadata = object : LinearLayout(activity) {
        init {
            gravity = Gravity.TOP or Gravity.END
            put(stats, 0, wrap, 1f, top = 8, bottom = 8)
            put(actions, wrap, 40)
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            // The author/date needs usable space even in a split pane or
            // with large type. Keep the action views and focus across reflow.
            val count = 1 + (if (recommendation) 0 else 1) + (if (download.isGone) 0 else 1)
            val remaining = MeasureSpec.getSize(widthMeasureSpec) - count * context.dp(40)
            val stack = MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED &&
                stats.text.isNotEmpty() && remaining < 8 * stats.textSize
            if (stack != (orientation == VERTICAL)) {
                orientation = if (stack) VERTICAL else HORIZONTAL
                val params = stats.layoutParams as LinearLayout.LayoutParams
                params.width = if (stack) full else 0
                params.weight = if (stack) 0f else 1f
                params.bottomMargin = if (stack) 0 else context.dp(8)
            }
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }
    private val details = with(activity) {
        column().apply {
            put(this@FeedVideoCard.title, right = if (recommendation) 0 else 8)
            put(metadata, bottom = 8)
        }
    }
    override val view = with(activity) {
        column().apply {
            cover.setup(thumbnail.view, thumbnail::snapshot)
            put(cover, full, wrap, left = 16, top = 8, right = 16)
            put(row().apply {
                gravity = Gravity.TOP
                // A fixed 40 dp frame leaves room for the live ring without
                // moving the title or the author's touch target on a rebind.
                put(authorSlot, 40, 40, left = if (recommendation) 12 else 20,
                    top = if (recommendation) 10 else 12)
                put(details, 0, wrap, 1f, left = 4, top = if (recommendation) 14 else 16)
            }, right = 16)
            action {
                if (open != null) open()
                else if (!playback.inlineDetails(cover, current)) openOnline(current, choices = batch())
            }
            setOnLongClickListener {
                if (recommendation) onlineMenu(current, batch()) else batchFromVideo(current, batch, menu)
                true
            }
        }
    }

    override fun bind(clip: Clip): Unit = with(activity) {
        val author = clip.author.takeUnless { it == clip.title }.orEmpty()
        val unchanged = ::current.isInitialized && current.author == author && current.avatar == clip.avatar &&
            current.channelUrl == clip.channelUrl && current.live == clip.live && authorSlot.isNotEmpty()
        current = clip
        cover.bind(clip, enabled = open == null)
        thumbnail.bind(clip)
        authorSlot.visibility = if (author.isEmpty()) View.GONE else View.VISIBLE
        if (!unchanged) authorSlot.bindCreator(activity, clip, author, clip.avatar)
        val indent = when {
            author.isEmpty() -> if (recommendation) 16 else 20
            recommendation -> 12
            else -> 4
        }
        val layout = details.layoutParams as LinearLayout.LayoutParams
        if (layout.leftMargin != dp(indent)) {
            layout.leftMargin = dp(indent)
            details.layoutParams = layout
        }
        this@FeedVideoCard.title.text = clip.title
        stats.text = listOf(author, displayViews(clip.views), clip.displayDate())
            .filter { it.isNotBlank() }.joinToString("  ·  ")
        listen.contentDescription = uiFormat("Escuchar {0}", clip.title)
        download.visibility = if (clip.live) View.GONE else View.VISIBLE
        download.contentDescription = uiFormat("Descargar {0}", clip.title)
        more.contentDescription = uiFormat("Más opciones de {0}", clip.title)
    }
}

internal fun MainActivity.musicKinds(selected: Int, select: (Int) -> Unit) = row().apply {
    val labels = listOf("Canciones", "Listas", "SoundCloud")
    labels.forEachIndexed { index, name ->
        val current = index == selected
        put(column().apply {
            gravity = Gravity.CENTER_HORIZONTAL
            isSelected = current
            put(uiLabel(name, 14, if (current) ink else soft, current).apply { gravity = Gravity.CENTER },
                full, 0, 1f)
            put(View(this@musicKinds).apply { if (current) background = shape(yellow, 2) }, 26, 3)
            action { if (!current) select(index) }
        }, 0, full, 1f)
    }
}

internal fun MainActivity.musicHighlights(content: LinearLayout, songs: () -> List<Clip>) {
    val carousel = row()
    carousel.gap(16)
    songs().take(5).forEach { clip ->
        carousel.put(column().apply {
            put(art(clip, 8), 136, 136)
            put(label(clip.title, 13, ink, true, 2), full, 38, top = 6)
            action {
                val all = songs()
                playback.openList(all, all.indexOf(clip).coerceAtLeast(0), true)
            }
            setOnLongClickListener { onlineMenu(clip, songs(), true); true }
        }, 136, wrap, right = 12)
    }
    content.put(HorizontalScrollView(this).apply {
        isHorizontalScrollBarEnabled = false
        addView(carousel)
    }, top = 12)
    content.put(row().apply {
        put(heading("Canciones"), 0, full, 1f)
        put(buttonIcon(R.drawable.lib_shuffle, "Reproducción aleatoria") {
            playback.openList(songs().shuffled(), 0, true)
        }, 44, 44)
        put(buttonIcon(R.drawable.ic_play, "Reproducir todas") {
            playback.openList(songs(), 0, true)
        }, 44, 44, right = 10)
    }, full, 52)
}
