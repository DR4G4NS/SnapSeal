package org.snapseal.nativeapp

import android.content.ClipboardManager
import android.view.Gravity
import android.widget.FrameLayout

/** Only read text on focus, and only after the user has enabled this option.
 * No service, network lookup, clipboard listener, disk cache or clipboard writes. */
internal class ClipboardBanner(private val owner: MainActivity, private val host: FrameLayout) {
    private val bar = owner.row()
    private var lastStamp = -1L
    private val dismiss = Runnable { clear() }

    fun focus() = with(owner) {
        if (!prefs.getBoolean("clipboardPrompt", false)) return@with
        val manager = getSystemService(ClipboardManager::class.java)
        val info = runCatching { manager.primaryClipDescription }.getOrNull() ?: return@with
        if (lastStamp == info.timestamp || !info.hasMimeType("text/*") ||
            info.extras?.getBoolean("android.content.extra.IS_SENSITIVE", false) == true) return@with
        lastStamp = info.timestamp
        val data = runCatching { manager.primaryClip }.getOrNull() ?: return@with
        val value = data.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.take(65536)?.toString() ?: return@with
        present(value)
    }

    internal fun present(text: String): Unit = with(owner) {
        clear()
        val links = linksIn(text).mapNotNull(::screenAsset)
        val link = links.firstOrNull() ?: return@with
        val site = siteForUrl(link)
        bar.background = shape(surface, 8, line)
        bar.elevation = dp(4).toFloat()
        bar.put(icon(site?.icon ?: R.drawable.ic_world, if (site != null) null else soft), 44, 44, left = 16)
        bar.put(column().apply {
            put(uiLabel(if (links.size == 1) "Enlace copiado" else "${links.size} enlaces copiados", 14, ink, true))
            put(label(site?.name ?: browserHost(link), 12, soft), top = 4)
        }, 0, wrap, 1f, left = 12, right = 8)
        bar.put(uiLabel("Descargar", 12, blackInk, true).apply {
            gravity = Gravity.CENTER
            background = shape(yellow, 16)
            pad(14)
            action { clear(); acceptLinks(links.joinToString("\n")) }
        }, wrap, 32, right = 12)
        bar.action { clear() }
        host.place(bar, full, 72, Gravity.BOTTOM, x = 12, y = 68)
        bar.postDelayed(dismiss, 12000)
    }

    fun clear() {
        bar.removeCallbacks(dismiss)
        host.removeView(bar)
        bar.removeAllViews()
        bar.setOnClickListener(null)
    }
}
