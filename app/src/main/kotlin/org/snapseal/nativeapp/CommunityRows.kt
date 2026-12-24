package org.snapseal.nativeapp

import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.HorizontalScrollView
import android.widget.ListView
import androidx.core.widget.doAfterTextChanged
import java.net.URI

internal fun MainActivity.recentlyWatched(clips: List<Clip>): View {
    val strip = row().apply { gap(16) }
    clips.forEach { clip ->
        strip.put(column().apply {
            put(onlineCover(clip, 6), 130, 80)
            put(label(clip.title, 12, ink, lines = 2).apply { gravity = Gravity.TOP }, full, 32, top = 8)
            action { openOnline(clip, choices = clips) }
            setOnLongClickListener { onlineMenu(clip, clips); true }
        }, 130, 120, right = 12)
    }
    return HorizontalScrollView(this).apply {
        isHorizontalScrollBarEnabled = false
        addView(strip, wrap, full)
    }
}

private fun MainActivity.subscriptionIcon(channel: Clip): View {
    val cover = channel.avatar.ifBlank { channel.cover }
    if (cover.isNotBlank()) return art(channel.copy(cover = cover), 24)
    val initial = channel.title.trim().let { title ->
        if (title.isEmpty()) "" else String(Character.toChars(title.codePointAt(0)))
    }
    return label(initial, 20, ink, true).apply {
        gravity = Gravity.CENTER
        background = shape(surface, 24)
    }
}

internal fun MainActivity.subscriptionStrip(channels: List<Clip>): View {
    val strip = row().apply { gap(16) }
    channels.take(12).forEach { channel ->
        strip.put(subscriptionIcon(channel).apply {
            contentDescription = channel.title
            action { showChannel(channel) }
            setOnLongClickListener { onlineMenu(channel, emptyList()); true }
        }, 48, 48, right = 12)
    }
    strip.put(buttonIcon(R.drawable.ic_forward, "Todos los canales", blackInk) {
        subscriptionDirectory()
    }.apply { background = shape(yellow, 24) }, 48, 48, right = 16)
    return HorizontalScrollView(this).apply {
        isHorizontalScrollBarEnabled = false
        addView(strip, wrap, full)
    }
}

internal fun MainActivity.subscriptionRow(channel: Clip): View = row().apply {
    put(subscriptionIcon(channel), 48, 48, left = 16)
    val handle = runCatching { URI(channel.url).path.split('/').firstOrNull { it.startsWith("@") } }.getOrNull()
    put(column().apply {
        put(label(channel.title, 14))
        put(label(handle ?: uiText("Suscrito"), 12, soft), top = 8)
    }, 0, wrap, 1f, left = 16, right = 10)
    put(buttonIcon(R.drawable.ic_forward, uiFormat("Más opciones de {0}", channel.title), soft) {
        onlineMenu(channel, emptyList())
    }, 44, 44, right = 4)
    action { showChannel(channel) }
    setOnLongClickListener { onlineMenu(channel, emptyList()); true }
}

internal fun MainActivity.subscriptionDirectory() {
    val field = field("Buscar canales")
    val empty = noResults("Sin coincidencias")
    var all = emptyList<Clip>()
    var shown = all
    val channels = object : BaseAdapter() {
        override fun getCount() = shown.size
        override fun getItem(position: Int) = shown[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View =
            subscriptionRow(getItem(position)).apply { minimumHeight = dp(72) }
    }
    val list = ListView(this).apply {
        divider = null
        adapter = channels
    }
    val page = column().apply {
        put(topBar("Todos los canales"), full, 56)
        put(field, full, 42, left = 16, right = 16, bottom = 10)
        put(empty)
        put(list, full, 0, 1f)
    }
    fun update() {
        val needle = field.text.toString().trim()
        shown = if (needle.isBlank()) all else all.filter {
            it.title.contains(needle, true) || it.url.contains(needle, true)
        }
        channels.notifyDataSetChanged()
        list.setSelection(0)
        empty.visibility = if (shown.isEmpty()) View.VISIBLE else View.GONE
    }
    field.doAfterTextChanged { update() }
    watchCommunity(page) {
        all = onlineItems("subscriptions")
        update()
    }
}
