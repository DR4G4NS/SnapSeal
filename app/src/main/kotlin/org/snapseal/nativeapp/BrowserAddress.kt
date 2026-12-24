package org.snapseal.nativeapp

import android.view.View
import androidx.core.view.isVisible

/** The index only lives while the address field has focus. No suggestion requests leave the device. */
internal class BrowserAddressIndex(store: BrowserStore, privateTab: Boolean) {
    class Result(
        val title: String, val url: String, val icon: Int,
        val site: Boolean = false, val visit: BrowserEntry? = null
    ) {
        val host = browserHost(url)
        val key = siteSearchKey(title)
        val domain = siteSearchKey(host.removePrefix("www."))
    }

    private val choices = buildList {
        if (!privateTab) {
            for (entry in store.bookmarks) {
                if (screenAsset(entry.url) != null) add(Result(entry.title, entry.url, R.drawable.site_bookmark))
            }
        }
        sites.forEach { add(Result(it.name, it.url, it.icon, true)) }
        if (!privateTab && store.remember) {
            for (entry in store.history) {
                if (screenAsset(entry.url) != null) add(Result(entry.title, entry.url, R.drawable.ic_history, visit = entry))
            }
        }
    }.distinctBy { it.url }

    fun search(input: String): List<Result> {
        val raw = input.trim()
        // Never suggest based on a path, user name, password, query string or fragment.
        if (raw.length !in 2..120 || raw.any { !it.isLetterOrDigit() && it !in " .-_" }) return emptyList()
        val text = siteSearchKey(raw)
        if (text.length < 2) return emptyList()
        return choices.asSequence().filter { text in it.key || text in it.domain }.sortedBy {
            when {
                it.key == text || it.domain == text -> 0
                it.key.startsWith(text) || it.domain.startsWith(text) -> 1
                else -> 2
            }
        }.take(5).toList()
    }
}

internal class BrowserAddressPanel(
    private val activity: MainActivity,
    private val store: BrowserStore,
    private val navigate: (String) -> Unit
) {
    private val rows = activity.column()
    val view = activity.scroll(rows).apply {
        isFillViewport = false
        setBackgroundColor(activity.page)
        elevation = activity.dp(6).toFloat()
        visibility = View.GONE
    }
    private var index: BrowserAddressIndex? = null
    private var privateTab = false

    fun begin(privateSession: Boolean) {
        // No suggestion from the previous tab should remain on screen
        // between the focus event and the first edit in a private tab.
        if (index != null) close()
        privateTab = privateSession
        index = BrowserAddressIndex(store, privateSession)
    }

    fun close() {
        index = null
        rows.removeAllViews()
        view.isVisible = false
    }

    fun update(input: String) = render(input, null)

    // Confirm in place so closing a sheet cannot reset focus or replace a half-typed address.
    private fun render(input: String, removing: BrowserEntry?): Unit = with(activity) {
        val owner = index ?: return@with
        val hits = owner.search(input)
        rows.removeAllViews()
        val query = addressSearchQuery(input)?.takeIf { it.length >= 2 }
        view.isVisible = hits.isNotEmpty() || query != null
        if (hits.isNotEmpty()) {
            rows.put(uiLabel(if (privateTab) "Sitios web" else "Sitios y marcadores", 13, soft, true),
                full, 34, left = 16)
        }
        for (hit in hits) {
            val visit = hit.visit
            if (visit != null && visit == removing) {
                rows.put(column().apply {
                    put(uiLabel("¿Quitar esta visita del historial?", 15, ink, true, 2))
                    put(label(visit.title, 14, ink), top = 5)
                    put(label(visit.url, 12, soft, lines = 2), top = 2)
                    put(row().apply {
                        put(pill("Cancelar", false) { if (index === owner) update(input) }, 0, 40, 1f, right = 6)
                        put(pill("Eliminar") {
                            if (index === owner && !privateTab) {
                                store.forgetVisit(visit)
                                begin(false)
                                update(input)
                            }
                        }, 0, 40, 1f, left = 6)
                    }, top = 10)
                }, left = 16, top = 6, right = 16, bottom = 8)
                continue
            }
            rows.put(row().apply {
                put(icon(hit.icon, if (hit.site) null else soft), 24, 24, left = 16)
                put(column().apply {
                    put(label(hit.title, 15, ink, true))
                    put(label(hit.host, 12, soft), top = 3)
                }, 0, wrap, 1f, left = 14, right = 10)
                if (visit != null) {
                    put(buttonIcon(R.drawable.ic_close, uiFormat("Quitar {0} del historial", hit.title), soft) {
                        if (index === owner && !privateTab) render(input, visit)
                    }.apply { pad(12, 12) }, 46, 46, right = 2)
                } else put(icon(R.drawable.ic_forward, soft), 16, 16, right = 16)
                action { if (index === owner) navigate(hit.url) }
            }, full, 56)
        }
        if (query != null) {
            rows.put(option(R.drawable.ic_search, "Buscar en YouTube", query) {
                if (index === owner) navigate("https://m.youtube.com/results?search_query=" + android.net.Uri.encode(query))
            })
            rows.put(option(R.drawable.ic_world, "Buscar en la web", query) {
                if (index === owner) navigate("https://www.google.com/search?q=" + android.net.Uri.encode(query))
            })
        }
        view.scrollTo(0, 0)
    }
}
