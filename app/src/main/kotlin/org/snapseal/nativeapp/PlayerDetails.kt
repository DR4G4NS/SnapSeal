package org.snapseal.nativeapp

import android.net.Uri
import android.text.SpannableString
import android.text.Spanned
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import androidx.core.net.toUri
import java.text.NumberFormat
import java.util.Locale

internal fun Clip.displayDate() = if (published.length == 8 && published.all { it.isDigit() }) {
    "${published.takeLast(2)}/${published.substring(4, 6)}/${published.take(4)}"
} else published

internal fun Clip.playerStats(activity: MainActivity): String {
    val count = if (views > 0) activity.uiFormat("{0} vistas",
        NumberFormat.getIntegerInstance(activity.resources.configuration.locales[0]).format(views)) else ""
    return listOf(count, displayDate()).filter { it.isNotBlank() }.joinToString(" · ")
}

internal fun Uri.youtubeHost(): Boolean {
    val name = host?.lowercase(Locale.ROOT) ?: return false
    return name == "youtu.be" || name == "youtube.com" || name.endsWith(".youtube.com")
}

internal fun Clip.videoKey(): String {
    val uri = url.toUri()
    if (itemIndex > 0) return "$itemIndex:$url"
    if (!uri.youtubeHost()) return url
    return uri.getQueryParameter("v") ?: uri.lastPathSegment ?: url
}

internal class PlayerDetails(private val screen: PlayerScreen, restored: DetailsPage? = null) {
    private val activity = screen.activity
    private val entry = screen.selected
    private val active = screen.svc
    private val info = checkNotNull(screen.clip)
    private val channel = info.channel()
    private val rows = activity.column()
    private val comments = if (entry.commentsAvailable(info)) PlayerComment(screen, info) else null
    private val tabs = PlayerDetailTabs(screen, info, restored)
    private val queue = activity.label("", 13, activity.ink, true)
    private val source = activity.row()
    private val blocked = activity.uiLabel("Este contenido está protegido.", 13, activity.soft, true, 2)
    private val audio = activity.buttonIcon(R.drawable.ic_listen, "Reproducir en segundo plano") {
        screen.listenInBackground()
    }.apply { pad(8, 8) }
    val view = activity.scroll(rows)

    init {
        buildInfo()
        buildActions()
        comments?.let { rows.put(it.view, left = 16, top = 4, right = 16, bottom = 8) }
        rows.put(View(activity).apply { setBackgroundColor(activity.line) }, full, 1, top = 6)
        rows.put(tabs.view)
        if (restored != null && restored.offset > 0) view.post {
            if (view.isAttachedToWindow) view.scrollTo(0, restored.offset)
        }
    }

    private fun buildInfo() = with(activity) {
        val author = info.author.ifEmpty { channel?.title ?: info.url.toUri().host.orEmpty() }
        val avatar = if (entry.recordHistory) info.avatar.ifBlank { entry.clip?.avatar.orEmpty() } else ""
        rows.put(row().apply {
            put(FrameLayout(activity).apply { bindCreator(activity, info, author, avatar) },
                40, 40, left = 12, top = 12, right = 12, bottom = 12)
            put(label(info.title, 14, ink, lines = 2).apply {
                setLineSpacing(dp(4).toFloat(), 1f)
                action { screen.description() }
            }, 0, wrap, 1f, top = 8, bottom = 8)
            put(buttonIcon(R.drawable.player_down, "Descripción") { screen.description() }
                .apply { pad(8, 8) }, 40, 40, left = 8, right = 8)
        })
        val detail = listOf(author, info.playerStats(activity)).filter { it.isNotBlank() }.joinToString(" · ")
        val subscribe = channel?.takeIf { entry.recordHistory && isChannelUrl(it.url) }
        if (detail.isNotBlank()) rows.put(row().apply {
            put(label(detail, 12, soft).apply {
                if (channel != null) action { showChannel(info) }
            }, 0, full, 1f, left = 16, right = 16)
            if (subscribe != null) put(playerSubscription(subscribe), wrap, 34, right = 16)
        }, full, if (subscribe == null) 28 else 40)
    }

    private fun buildActions() = with(activity) {
        rows.put(row().apply {
            put(source.apply {
                if (screen.live) {
                    put(liveBadge(), wrap, 24)
                } else {
                    background = shape(yellow, 20)
                    gravity = Gravity.CENTER
                    put(uiLabel("Descargar", 14, blackInk, true), wrap, full)
                    action { screen.download() }
                }
            }, 0, 36, 1f, left = 16, right = 16)
            put(blocked, 0, 36, 1f, left = 16, right = 16)
            put(audio, 40, 40)
            put(buttonIcon(R.drawable.ic_more, "Más opciones") { screen.options() }
                .apply { pad(8, 8) }, 40, 40, right = 8)
        }, full, 56)
        rows.put(queue.apply {
            background = shape(surface, 10)
            pad(14)
            action { playback.openQueue() }
        }, full, 44, left = 16, top = 4, right = 16, bottom = 4)
    }

    fun update() {
        val restricted = active.protectedContent
        source.visibility = if (restricted) View.GONE else View.VISIBLE
        audio.visibility = source.visibility
        blocked.visibility = if (restricted) View.VISIBLE else View.GONE
        queue.visibility = if (active.queue.size > 1) View.VISIBLE else View.GONE
        queue.text = activity.getString(R.string.player_queue_details, active.index + 1, active.queue.size)
        tabs.update()
    }

    fun tick() = tabs.tick()

    fun presentation() = tabs.presentation(view.scrollY)

    fun suspendWork() {
        comments?.suspendWork()
        tabs.suspendWork()
    }
}

internal fun PlayerScreen.description() = with(activity) {
    val item = clip ?: return@with
    val panel = column()
    panel.put(uiLabel("Descripción", 18, ink, true), full, 46, left = 16)
    panel.put(label(item.title, 16, ink, true, 5), left = 16, right = 16, top = 4)
    val stats = item.playerStats(activity)
    if (stats.isNotBlank()) panel.put(label(stats, 13, soft, lines = 2), left = 16, right = 16, top = 4)
    aboutCreator(item)?.let { panel.put(it, full, 64, top = 8) }
    aboutActions(item)?.let { panel.put(it, full, 36, top = 8, bottom = 4) }
    if (item.description.isNotBlank()) panel.put(label("", 14, ink, lines = Int.MAX_VALUE).apply {
        text = linkTimes(item.description)
        movementMethod = LinkMovementMethod.getInstance()
        setLineSpacing(dp(3).toFloat(), 1f)
    }, left = 16, top = 16, right = 16, bottom = 10)
    val owner = selected
    if (!live && svc.chapters.isNotEmpty()) panel.put(option(R.drawable.player_queue, "Capítulos") {
        pop()
        if (svc.current === owner) chapters()
    })
    if (selected.publicPage() != null) panel.put(option(R.drawable.ic_world, "Abrir en el navegador") {
        pop()
        if (svc.current === owner) openPage()
    })
    panel.gap(12)
    sheet(panel)
}

private fun PlayerScreen.linkTimes(text: String): SpannableString {
    val output = SpannableString(text)
    val original = selected
    val pattern = Regex("""https://[^\s<>"]+|(?<!\d)(?:(\d{1,2}):)?(\d{1,3}):([0-5]\d)(?!\d)""")
    for (match in pattern.findAll(text).take(160)) {
        val url = linkIn(match.value)
        if (url != null && (!original.recordHistory || !screenPageAllowed(url) || mediaUrl(url) != null)) continue
        if (url == null && (live || match.value.startsWith("https://"))) continue
        output.setSpan(object : ClickableSpan() {
            override fun onClick(widget: View) {
                activity.pop()
                if (url != null) {
                    if (svc.current === original) visitPage(url)
                } else if (svc.current === original && !svc.live && player.isCurrentMediaItemSeekable) {
                    val (h, m, s) = match.destructured
                    val ms = ((h.toLongOrNull() ?: 0L) * 3600 + m.toLong() * 60 + s.toLong()) * 1000
                    player.seekTo(ms.coerceAtMost(player.duration.coerceAtLeast(0)))
                }
            }
        }, match.range.first, match.range.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
    return output
}
