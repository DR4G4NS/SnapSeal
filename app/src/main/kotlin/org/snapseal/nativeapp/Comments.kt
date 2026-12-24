package org.snapseal.nativeapp

import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import androidx.core.net.toUri
import androidx.lifecycle.lifecycleScope
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.json.JSONObject

private val publicCommentId = Regex("""[a-zA-Z0-9_.-]{1,150}""")

internal fun parseComments(data: JSONObject): List<Comment> =
    data.optJSONArray("comments").items().mapNotNull { row ->
        val text = row.text("text").trim().take(10000)
        if (text.isBlank()) return@mapNotNull null
        Comment(row.text("author"), text, row.optInt("like_count").coerceAtLeast(0),
            row.optInt("reply_count").coerceAtLeast(0), publicAsset(row.text("author_thumbnail")).orEmpty(),
            id = row.text("id").takeIf(publicCommentId::matches).orEmpty(),
            parent = row.text("parent").takeIf { it != "root" && publicCommentId.matches(it) }.orEmpty(),
            channel = webUrl(row.text("author_url"))?.takeIf(::isChannelUrl).orEmpty(),
            creator = row.optBoolean("author_is_uploader"), pinned = row.optBoolean("is_pinned"),
            heart = row.optBoolean("is_favorited"), timestamp = row.optLong("timestamp"))
    }

internal data class CommentThread(val parent: Comment, val children: List<Comment>)

/** Replies can appear out of order or without a parent when the public sample is truncated. */
internal fun commentThreads(data: List<Comment>): List<CommentThread> {
    val keys = mutableSetOf<String>()
    val rows = data.filter { row -> row.id.isEmpty() || keys.add(row.id) }
    val parents = rows.filter { it.parent.isBlank() || it.parent == it.id || it.parent !in keys }
    val roots = parents.mapNotNull { it.id.takeIf(String::isNotBlank) }.toSet()
    val children = rows.filter { it.parent in roots && it.parent != it.id }.groupBy { it.parent }
    return rows.filter { it.parent !in roots || it.id == it.parent }
        .map { CommentThread(it, children[it.id].orEmpty()) }
}

fun MainActivity.comments(clip: Clip, initial: List<Comment>? = null) {
    val root = column()
    val groups = column()
    val head = column()
    val bottom = column()
    val footer = pill("Ver en YouTube", false) { pop(); browser(clip.url) }
    root.put(head)
    root.put(groups)
    root.put(bottom)
    var job: Job? = null
    var shown = 0
    val expanded = mutableSetOf<String>()
    fun load(newest: Boolean, count: Int, cached: List<Comment>? = null) {
        job?.cancel()
        if (count == 40) {
            shown = 0
            expanded.clear()
            groups.removeAllViews()
            head.removeAllViews()
            head.put(heading("Comentarios"), full, 46)
            head.put(choiceStrip(listOf("Destacados", "Más recientes"), if (newest) 1 else 0) {
                load(it == 1, 40)
            }, full, 46)
        }
        bottom.removeAllViews()
        bottom.put(loading())
        job = lifecycleScope.launch {
            try {
                val data = cached ?: app.engine.comments(clip.url, newest, count)
                bottom.removeAllViews()
                if (data.isEmpty()) error("Este vídeo no tiene comentarios públicos disponibles.")
                if (data.size <= shown) {
                    bottom.put(uiLabel("No hay más comentarios públicos.", 13, soft), left = 16, top = 12)
                    return@launch
                }
                shown = data.size
                groups.removeAllViews()
                val threads = commentThreads(data)
                threads.forEach { groups.put(commentGroup(clip, it, expanded)) }
                if (count < 200 && (data.size == count || threads.size >= count * 3 / 4)) {
                    bottom.put(pill("Cargar más comentarios", false) { load(newest, count + 40) },
                        full, 44, left = 16, top = 12, right = 16)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                bottom.removeAllViews()
                bottom.put(noResults(e.userMessage()) { load(newest, count) })
            }
        }
    }
    sheet(root, footer) { job?.cancel() }
    load(false, 40, initial)
}

private fun MainActivity.commentGroup(clip: Clip, thread: CommentThread, expanded: MutableSet<String>) =
    column().apply {
        val parent = thread.parent
        put(commentRow(clip, parent, false))
        if (thread.children.isNotEmpty()) {
            val replies = column()
            val toggle = label("", 14, ink, true)
            fun update(open: Boolean) {
                if (open) expanded.add(parent.id) else expanded.remove(parent.id)
                toggle.text = when {
                    open -> uiText("Ocultar respuestas")
                    thread.children.size == 1 -> uiText("Ver 1 respuesta")
                    else -> uiFormat("Ver {0} respuestas", thread.children.size.toString())
                }
                replies.removeAllViews()
                if (open) thread.children.forEach { replies.put(commentRow(clip, it, true)) }
            }
            toggle.action { update(parent.id !in expanded) }
            put(toggle, full, 40, left = 64, right = 16)
            put(replies, left = 40)
            update(parent.id in expanded)
        }
        val page = parent.discussion
        if (page != null && activeDiscussion(clip, parent, page)) {
            put(uiLabel("Ver todas las respuestas", 14, ink, true, lines = 2).apply {
                action { commentReplies(clip, parent, page) }
            }, full, 46, left = 64, right = 16)
        } else if (parent.replies > thread.children.size) {
            put(uiLabel("Ver todas las respuestas en YouTube", 13, soft, lines = 2).apply {
                action { openComment(clip, parent) }
            }, full, 42, left = 64, right = 16)
        }
        put(View(this@commentGroup).apply { setBackgroundColor(line) }, full, 1, left = 64, top = 8, right = 16)
    }

internal fun MainActivity.openComment(clip: Clip, item: Comment) {
    val url = if (item.id.isNotBlank() && youtubeRequest(clip.url))
        clip.url.toUri().buildUpon().appendQueryParameter("lc", item.id).build().toString() else clip.url
    browser(url)
}

internal fun MainActivity.commentRow(clip: Clip, item: Comment, reply: Boolean): LinearLayout = row().apply {
    gravity = Gravity.TOP
    pad(16, 0)
    val size = if (reply) 24 else 32
    val author = item.author.ifBlank { uiText("Usuario") }
    fun channel() = showChannel(Clip(item.channel, author, cover = item.avatar, playlist = true))
    val portrait = if (item.avatar.isNotEmpty()) art(Clip(clip.url, author, cover = item.avatar), size)
        else label(author.take(1).uppercase(), 13, ink, true).apply {
            background = shape(surface, size)
            gravity = Gravity.CENTER
        }
    if (item.channel.isNotEmpty()) {
        portrait.contentDescription = author
        portrait.action { channel() }
    }
    put(portrait, size, size, top = 16, right = 16)
    put(column().apply {
        val locale = Locale.forLanguageTag(uiLanguage)
        val date = if (item.timestamp in 1..32503680000L)
            DateFormat.getDateInstance(DateFormat.MEDIUM, locale).format(Date(item.timestamp * 1000)) else ""
        val by = listOfNotNull(author, if (item.creator) uiText("Autor") else null,
            date.takeIf(String::isNotEmpty)).joinToString(" · ")
        if (item.pinned) put(uiLabel("Fijado", 11, soft, true), bottom = 2)
        put(label(by, 12, soft, true, 2).apply {
            if (item.channel.isNotEmpty()) action { channel() }
        })
        put(label(item.body, 14, lines = 5).apply {
            setTextIsSelectable(true)
            setOnClickListener { maxLines = if (maxLines == 5) Int.MAX_VALUE else 5 }
        }, top = 4)
        put(row().apply {
            put(icon(R.drawable.ic_thumb_up, soft), 17, 17)
            put(label(item.likes.toString(), 12, soft).apply {
                contentDescription = uiFormat("{0} Me gusta", item.likes.toString())
            }, wrap, full, left = 5, right = 18)
            if (item.heart) put(icon(R.drawable.player_heart_on, 0xffdc4159.toInt()).apply {
                contentDescription = uiText("Le gusta al autor")
            }, 16, 16, right = 12)
            put(icon(R.drawable.player_comments, soft), 16, 16)
            put(uiLabel("Responder en YouTube", 12, soft, true, 2), 0, full, 1f, left = 6)
            action { openComment(clip, item) }
        }, full, 42, top = 4)
    }, 0, wrap, 1f, top = 16)
}
