package org.snapseal.nativeapp

import android.content.Context
import android.content.SharedPreferences
import android.view.Gravity
import android.view.View
import android.widget.HorizontalScrollView
import androidx.core.net.toUri

/** Community actions always act on the visible part of the original public
 * post. The signed URLs returned by the media resolver are never persisted. */
internal fun PlayEntry.listItem(info: Clip): Clip? {
    if (local != null || !recordHistory) return null
    val origin = screenAsset(clip?.url) ?: return null
    val page = rememberedUrl(origin) ?: return null
    // A stable, public MP3 or MP4 may be saved explicitly even though it
    // cannot be used as the browser help page for a playback error.
    return info.copy(
        url = page,
        cover = screenAsset(info.cover)?.let(::rememberedUrl).orEmpty(),
        channelUrl = screenAsset(info.channelUrl)?.let(::rememberedUrl).orEmpty(),
        avatar = ""
    )
}

internal fun PlayEntry.commentsAvailable(info: Clip) =
    !live && publicPage() != null && info.url.toUri().youtubeHost() && screenPageAllowed(info.url)

/** Keep both creator buttons in sync when subscribing from the About sheet or
 * the channel page. Register only while the respective row is attached. */
internal fun MainActivity.playerSubscription(channel: Clip) = label("", 13, ink, true).apply {
    gravity = Gravity.CENTER
    pad(14)
    background = shape(surface, 18)
    fun refresh() {
        val active = subscribed(channel)
        text = uiText(if (active) "Suscrito" else "Suscribirme")
        isSelected = active
        contentDescription = uiText(if (active) "Cancelar suscripción" else "Suscribirme")
    }
    action { subscription(channel, !subscribed(channel)) }
    val store = getSharedPreferences("community", Context.MODE_PRIVATE)
    val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || key == "subscriptions") refresh()
    }
    addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) {
            store.registerOnSharedPreferenceChangeListener(listener)
            refresh()
        }
        override fun onViewDetachedFromWindow(v: View) {
            store.unregisterOnSharedPreferenceChangeListener(listener)
        }
    })
}

internal enum class PlayerList(
    val key: String, val title: String, val add: String, val remove: String, val icon: Int
) {
    LIKES("likes", "Me gusta", "Me gusta", "Quitar de Me gusta", R.drawable.ic_thumb_up),
    LATER("later", "Ver más tarde", "Añadir a Ver más tarde", "Quitar de Ver más tarde", R.drawable.ic_history);

    fun contains(context: Context, item: Clip) = context.onlineItems(key).any { it.identity == item.identity }

    fun toggle(activity: MainActivity, item: Clip): Boolean {
        val active = !contains(activity, item)
        if (!activity.saveOnlineItem(key, item, active)) return false
        activity.message(activity.uiFormat(if (active) "Se guardó en {0}" else "Se quitó de {0}",
            activity.uiText(title)))
        return active
    }
}

internal fun PlayerScreen.aboutCreator(info: Clip): View? = with(activity) {
    val author = info.author.ifBlank { info.channel()?.title.orEmpty() }
    if (author.isBlank()) return@with null
    val channel = info.channel()
    row().apply {
        val image = if (selected.recordHistory) info.avatar.ifEmpty { selected.clip?.avatar.orEmpty() } else ""
        val portrait = playerAvatar(author, image, 32)
        val name = label(author, 14, ink, true, 2)
        if (channel != null) {
            fun open() {
                pop()
                if (fullscreen) setFullscreen(false)
                showChannel(info)
            }
            portrait.contentDescription = uiFormat("Abrir canal de {0}", author)
            portrait.action { open() }
            name.action { open() }
        }
        put(portrait, 32, 32, left = 16, right = 12)
        put(name, 0, full, 1f, right = 10)
        if (channel != null && selected.recordHistory && isChannelUrl(channel.url))
            put(playerSubscription(channel), wrap, 36, right = 16)
    }
}

internal fun PlayerScreen.aboutActions(info: Clip): View? = with(activity) {
    val owner = selected
    if (!owner.recordHistory || screenAsset(owner.clip?.url) == null) return@with null
    val item = owner.listItem(info)
    val actions = row()
    fun chip(id: Int, label: String, list: PlayerList? = null, run: () -> Unit = {}) {
        val icon = icon(id)
        val title = uiLabel(label, 13, ink, true)
        actions.put(row().apply {
            put(icon, 17, 17, left = 12, right = 7)
            put(title, wrap, full, right = 13)
            fun render(on: Boolean) {
                isSelected = on
                background = shape(if (on) yellow else surface, 18)
                icon.setColorFilter(if (on) blackInk else ink)
                title.setTextColor(if (on) blackInk else ink)
                contentDescription = uiText(if (list == null) label else if (on) list.remove else list.add)
            }
            render(list != null && item != null && list.contains(activity, item))
            action {
                if (list != null && item != null) render(list.toggle(activity, item))
                else {
                    pop()
                    if (svc.current === owner) run()
                }
            }
        }, wrap, 36, right = 8)
    }
    if (item != null) chip(R.drawable.ic_thumb_up, "Me gusta", PlayerList.LIKES)
    chip(R.drawable.ic_share, "Compartir") { share() }
    if (item != null) chip(R.drawable.ic_history, "Ver más tarde", PlayerList.LATER)
    if (owner.commentsAvailable(info)) chip(R.drawable.player_comments, "Comentarios") { comments(info) }
    HorizontalScrollView(activity).apply {
        isHorizontalScrollBarEnabled = false
        clipToPadding = false
        pad(16, 0)
        addView(actions)
    }
}
