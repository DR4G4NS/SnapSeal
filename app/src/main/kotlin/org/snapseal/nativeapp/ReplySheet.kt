package org.snapseal.nativeapp

import android.view.View
import android.widget.ScrollView
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

internal fun MainActivity.activeDiscussion(clip: Clip, parent: Comment, replies: CommentReplies): Boolean =
    replies.matches(clip.url, parent.id, app.engine.commentLanguage(), prefs.getBoolean("youtubeRestricted", false))

/** Keep the enclosing comments list, sort order and scroll offset in place. */
internal fun MainActivity.commentReplies(clip: Clip, parent: Comment, discussion: CommentReplies) {
    if (!activeDiscussion(clip, parent, discussion)) return
    val items = column()
    val bottom = column()
    val body = column().apply {
        put(commentRow(clip, parent, false))
        put(View(this@commentReplies).apply { setBackgroundColor(line) }, full, 1, left = 16, right = 16)
        put(items)
        put(bottom)
    }
    val top = buttonIcon(R.drawable.site_up, "Volver arriba") {
        (body.parent as? ScrollView)?.smoothScrollTo(0, 0)
    }.apply { isVisible = false }
    val header = row().apply {
        put(uiLabel("Respuestas", 14, ink, true), 0, 40, 1f, left = 16)
        put(top, 44, 44)
        put(buttonIcon(R.drawable.ic_close, "Cerrar panel") { pop() }, 44, 44, right = 6)
    }
    val footer = pill("Responder en YouTube", false) { openComment(clip, parent) }
    var task: Job? = null
    var shown = 0
    fun load() {
        if (task?.isActive == true || !activeDiscussion(clip, parent, discussion)) return
        bottom.removeAllViews()
        bottom.put(loading(64))
        task = lifecycleScope.launch {
            try {
                val page = discussion.read(shown)
                ensureActive()
                bottom.removeAllViews()
                if (!activeDiscussion(clip, parent, discussion)) return@launch
                for (comment in page.items) items.put(commentRow(clip, comment, true), left = 12)
                shown += page.items.size
                if (page.more) {
                    bottom.put(pill("Cargar más respuestas", false) { load() }, full, 44, left = 16, top = 12, right = 16)
                } else if (shown < parent.replies) {
                    bottom.put(uiLabel("Ver todas las respuestas en YouTube", 14, soft, lines = 2).apply {
                        action { openComment(clip, parent) }
                    }, full, 48, left = 16, right = 16)
                } else if (shown == 0) {
                    bottom.put(uiLabel("No hay más respuestas públicas.", 14, soft), left = 16, top = 12)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                bottom.removeAllViews()
                val terminal = e is ProtectedMedia || e is NativeHttpError && e.status in setOf(401, 403, 429, 451)
                bottom.put(noResults(e.userMessage(), if (terminal) null else ({ load() })))
            }
        }
    }
    headedSheet(body, header, footer) { task?.cancel() }
    (body.parent as? ScrollView)?.setOnScrollChangeListener { view, _, y, _, _ ->
        top.isVisible = y > view.height / 2
    }
    load()
}
