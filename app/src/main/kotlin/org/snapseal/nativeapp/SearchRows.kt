package org.snapseal.nativeapp

import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import java.text.NumberFormat

internal fun MainActivity.displayViews(count: Long): String {
    if (count < 1) return ""
    if (count == 1L) return uiText("1 vista")
    val divisor = when {
        count >= 1_000_000_000L -> 1_000_000_000
        count >= 1_000_000L -> 1_000_000
        count >= 10_000L -> 1_000
        else -> 1
    }
    val suffix = when (divisor) {
        1_000_000_000 -> if (uiLanguage == "es") " mil M" else " B"
        1_000_000 -> " M"
        1_000 -> if (uiLanguage == "en") "K" else " mil"
        else -> ""
    }
    val format = NumberFormat.getNumberInstance(resources.configuration.locales[0]).apply {
        maximumFractionDigits = if (count / divisor >= 100 || divisor == 1) 0 else 1
    }
    return uiFormat("{0} vistas", format.format(count.toDouble() / divisor) + suffix)
}

private fun MainActivity.channelRow(clip: Clip) = row().apply {
    pad(16, 12)
    put(art(clip, 24), 48, 48)
    put(column().apply {
        put(label(clip.title, 14, ink, true, 2))
        put(label(uiText("Canal"), 12, soft), top = 4)
    }, 0, wrap, 1f, left = 16, right = 8)
    put(uiLabel("Suscribirme", 13, blackInk, true).apply {
        gravity = Gravity.CENTER
        pad(12)
        val store = getSharedPreferences("community", android.content.Context.MODE_PRIVATE)
        var displayed: Boolean? = null
        fun update() {
            val active = subscribed(clip)
            if (active == displayed) return
            displayed = active
            text = uiText(if (active) "Suscrito" else "Suscribirme")
            background = shape(if (active) surface else yellow, 18)
            setTextColor(if (active) ink else blackInk)
        }
        // A channel can appear in both All and Channels. Refresh when a
        // retained row returns and observe changes only while attached.
        val changed = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key == "subscriptions") update()
        }
        addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                store.registerOnSharedPreferenceChangeListener(changed)
                update()
            }
            override fun onViewDetachedFromWindow(v: View) {
                store.unregisterOnSharedPreferenceChangeListener(changed)
            }
        })
        action { subscription(clip, !subscribed(clip)) }
    }, wrap, 36)
}

private fun MainActivity.playlistCover(clip: Clip) = FrameLayout(this).apply {
    place(art(clip, 4))
    background = shape(surface, 4)
    clipToOutline = true
    place(column().apply {
        setBackgroundColor(0xb8000000.toInt())
        gravity = Gravity.CENTER
        if (clip.entryCount > 0) put(label(clip.entryCount.toString(), 16, Color.WHITE, true), wrap, wrap)
        put(icon(R.drawable.lib_playlist, Color.WHITE), 24, 24, top = 5)
    }, 52, full, Gravity.END)
}

/** Compact mixed-search tile. Live results and collections have separate controls. */
internal class CompactVideoCard(
    private val activity: MainActivity, private val batch: () -> List<Clip>
) : SearchVideoCard {
    private lateinit var current: Clip
    private val thumbnail = OnlineCover(activity, 4)
    private val title = activity.label("", 14, activity.ink, true, 2)
    private val author = activity.label("", 12, activity.soft)
    private val views = activity.label("", 12, activity.soft)
    private val more = activity.buttonIcon(R.drawable.ic_more, "", activity.soft) {
        activity.onlineMenu(current, batch())
    }.apply { pad(9, 9) }
    private val download = activity.buttonIcon(R.drawable.ic_download, "") {
        activity.choose(current.url, itemIndex = current.itemIndex)
    }.apply { pad(8, 8) }

    override val view = with(activity) {
        row().apply {
            val width = (resources.configuration.screenWidthDp - 204).coerceIn(112, 148)
            put(thumbnail.view, width, (width * 9 + 15) / 16, left = 16, top = 8, bottom = 8)
            put(column().apply {
                put(row().apply {
                    put(this@CompactVideoCard.title, 0, wrap, 1f, right = 4)
                    put(more, 40, 40)
                })
                put(row().apply {
                    put(column().apply {
                        put(author)
                        put(views, top = 3)
                    }, 0, wrap, 1f)
                    put(download, 40, 40, left = 4)
                }, top = 4)
            }, 0, wrap, 1f, left = 16, top = 8, right = 8, bottom = 8)
            action { openOnline(current, choices = batch()) }
            setOnLongClickListener {
                batchFromVideo(current, batch)
                true
            }
        }
    }

    override fun bind(clip: Clip) {
        current = clip
        thumbnail.bind(clip)
        title.text = clip.title
        author.text = clip.author
        author.visibility = if (clip.author.isNotBlank() && clip.author != clip.title) View.VISIBLE else View.GONE
        val text = activity.displayViews(clip.views)
        views.text = text
        views.visibility = if (text.isNotBlank()) View.VISIBLE else View.GONE
        more.contentDescription = activity.uiFormat("Más opciones de {0}", clip.title)
        download.contentDescription = activity.uiFormat("Descargar {0}", clip.title)
    }
}

fun MainActivity.searchResultRow(clip: Clip, batch: () -> List<Clip>): View {
    val list = clip.playlist || isCollectionUrl(clip.url)
    if (!list && !clip.live) return CompactVideoCard(this, batch).apply { bind(clip) }.view
    val tile = if (isChannelUrl(clip.url)) channelRow(clip) else row().apply {
        val coverWidth = (resources.configuration.screenWidthDp - 204).coerceIn(112, 148)
        put(if (list) playlistCover(clip) else onlineCover(clip, 4), coverWidth,
            (coverWidth * 9 + 15) / 16, left = 16, top = 8, bottom = 8)
        put(column().apply {
            put(label(clip.title, 14, ink, true, 2), right = 8)
            put(row().apply {
                put(column().apply {
                    if (clip.author.isNotBlank() && clip.author != clip.title) put(label(clip.author, 12, soft))
                    val subtitle = if (list) uiText("Lista") else displayViews(clip.views)
                    if (subtitle.isNotBlank()) put(label(subtitle, 12, soft), top = 3)
                }, 0, wrap, 1f)
                if (!clip.live) put(buttonIcon(R.drawable.ic_download, uiFormat("Descargar {0}", clip.title)) {
                    if (list) collectForBatch(clip.url, emptyList(), 1) else choose(clip.url, itemIndex = clip.itemIndex)
                }.apply { pad(8, 8) }, 40, 40, left = 4)
            }, top = 4)
        }, 0, wrap, 1f, left = 16, top = 8, right = 8, bottom = 8)
    }
    tile.action { openOnline(clip, choices = batch()) }
    tile.setOnLongClickListener {
        batchFromVideo(clip, batch)
        true
    }
    return tile
}
