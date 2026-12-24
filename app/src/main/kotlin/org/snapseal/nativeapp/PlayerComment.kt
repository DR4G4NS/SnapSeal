package org.snapseal.nativeapp

import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** An absent or failed network avatar leaves the initial visible. Static
 * neighboring Shorts pages must never start an extra image request. */
internal fun MainActivity.playerAvatar(
    author: String, url: String, size: Int = 32, channel: Clip? = null
): View = FrameLayout(this).apply {
    background = shape(yellow, size / 2)
    clipToOutline = true
    val first = author.trim().ifEmpty { "SnapSeal" }
    place(label(first.substring(0, first.offsetByCodePoints(0, 1)).uppercase(), size / 2 - 2, blackInk, true).apply {
        gravity = Gravity.CENTER
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    })
    publicAsset(url)?.let { image ->
        place(ArtworkView(this@playerAvatar, image).apply { setBackgroundColor(Color.TRANSPARENT) })
    }
    if (channel?.channel() != null) {
        contentDescription = uiFormat("Abrir canal de {0}", author)
        action { showChannel(channel) }
    }
}

/** The heading opens the full thread. Only the separate preview action
 * requests a sample. Reopening it uses the same public comments in memory. */
internal class PlayerComment(private val screen: PlayerScreen, private val info: Clip) {
    private val activity = screen.activity
    private val entry = screen.selected
    private val preview = activity.row()
    private var items: List<Comment>? = null
    private var loading: Job? = null
    private var failed = false
    val view = with(activity) {
        column().apply {
            background = shape(surface, 16)
            put(row().apply {
                put(uiLabel("Comentarios", 14, ink, true), 0, full, 1f, left = 12)
                put(icon(R.drawable.ic_forward, soft), 16, 16, right = 12)
                action {
                    if (loading == null && focused()) comments(info, items)
                }
            }, full, 42)
            put(preview, full, wrap, left = 12, right = 12, bottom = 8)
        }
    }

    init { render() }

    private fun focused() = screen.svc.current === entry && activity.isTop(screen.root) &&
        !screen.expanded && entry.recordHistory

    private fun render() = with(activity) {
        preview.removeAllViews()
        preview.minimumHeight = dp(40)
        val result = items
        val top = result?.let { commentThreads(it).firstOrNull()?.parent }
        when {
            loading != null -> {
                preview.put(spinner(), 24, 24)
                preview.put(uiLabel("Cancelar", 13, soft), 0, 40, 1f, left = 10)
                preview.action { suspendWork() }
            }
            top != null -> {
                preview.put(playerAvatar(top.author, top.avatar, 24), 24, 24)
                preview.put(label(top.body.take(512), 13, ink, lines = 2), 0, wrap, 1f, left = 10)
                preview.contentDescription = uiText("Abrir comentarios") + ". " + top.body.take(512)
                preview.action { if (focused()) comments(info, result) }
            }
            result != null -> {
                preview.put(icon(R.drawable.player_comments, soft), 21, 21)
                preview.put(uiLabel("Este vídeo no tiene comentarios públicos disponibles.", 13, soft, lines = 2),
                    0, wrap, 1f, left = 10)
                preview.action { if (focused()) comments(info, result) }
            }
            else -> {
                val text = if (failed) uiFormat("{0} Toca para reintentar.",
                    uiText("No se pudieron cargar los comentarios.")) else uiText("Ver comentario destacado")
                preview.put(icon(if (failed) R.drawable.ic_reload else R.drawable.player_comments, soft), 21, 21)
                preview.put(label(text, 13, soft, lines = 2), 0, wrap, 1f, left = 10)
                preview.action { if (focused()) request() }
            }
        }
    }

    private fun request() {
        if (loading != null) return
        failed = false
        loading = screen.scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            try {
                items = activity.app.engine.comments(info.url, newest = false)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failed = true
            }
            loading = null
            if (focused()) render()
        }
        render()
        loading?.start()
    }

    fun suspendWork() {
        val job = loading ?: return
        job.cancel()
        loading = null
        render()
    }
}
