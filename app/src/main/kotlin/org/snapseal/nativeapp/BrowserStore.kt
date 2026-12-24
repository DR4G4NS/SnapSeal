package org.snapseal.nativeapp

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import java.net.URI
import org.json.JSONArray
import org.json.JSONObject

// Typed URLs and WebView callbacks go through the same policy. In particular, never
// turn a custom scheme or an invalid URL into a search query against another site.
private val siteHost = Regex("""(?i)(?:[a-z\d](?:[a-z\d-]{0,61}[a-z\d])?\.)+[a-z][a-z\d-]{1,62}""")
private val internalSuffixes = listOf(".localhost", ".local", ".lan", ".internal", ".home.arpa", ".onion")
private val installer = Regex("""(?i)\.(?:apk|apks|aab|xapk|apkm|exe|msi|bat|cmd|dmg|dex|jar)(?:$|[/;])""")
private val mediaPath = Regex("""(?i)\.(?:m4a|mp3|m4v|mp4|aac|webm|mkv|ogg|oga|ogv|opus|flac|mov|wav|m3u8|mpd)(?:$|[/;])""")
private val audioPath = Regex("""(?i)\.(?:m4a|mp3|aac|ogg|oga|opus|flac|wav)(?:$|[/;])""")
private val transientPath = Regex(
    """(?i)(?:^|[./_-])(?:auth|oauth2?|sign-?in|sign-?up|log-?in|logout|register|token|sso|callback|password|challenge|session|account|accounts|checkout|reset|recover)(?:$|[./_-])"""
)
internal fun browserAccountPath(page: URI) = transientPath.containsMatchIn(page.host + page.path)

private val transientParam = Regex(
    """(?i)(?:^|[?&;])(?:[^=&;]*(?:token|passw|secret|signature|auth|session|email|credential|cookie|nonce|api.?key)[^=&;]*|sig|s|key|otp|code|state|ticket|expires|sid|jwt)="""
)
private val credentialParam = Regex(
    """(?i)(?:^|[?&;])(?:access_token|id_token|refresh_token|password|cookie|authorization|sessionid|api_key|jwt)="""
)
private val invisible = Regex("""[\p{Cc}\p{Cf}]""")

internal fun webUrl(raw: String?): String? = validatedWebUrl(raw, publicOnly = false)

/** Scoped to a single parsed document. Only the hostname grammar is
 * memoized. Every URL still goes through the credential and path checks. */
internal class MediaAddresses {
    private val hosts = hashSetOf<String>()
    fun asset(raw: String?) = validatedWebUrl(raw, true, hosts)
}

private fun validatedWebUrl(raw: String?, publicOnly: Boolean, verified: MutableSet<String>? = null): String? {
    val value = raw?.trim() ?: return null
    if (value.length !in 9..8192 || !value.startsWith("https://", true) ||
        invisible.containsMatchIn(value) || '\\' in value) return null
    val uri = runCatching { URI(value) }.getOrNull() ?: return null
    val host = uri.host?.lowercase() ?: return null
    if (uri.userInfo != null || uri.port == 0 || uri.port > 65535) return null
    if (verified?.contains(host) != true) {
        if (!siteHost.matches(host) || internalSuffixes.any(host::endsWith)) return null
        if (verified != null && verified.size < 64) verified.add(host)
    }
    val path = uri.path.orEmpty()
    if ('.' in path && installer.containsMatchIn(path)) return null
    if (publicOnly && (uri.query?.let { '=' in it && credentialParam.containsMatchIn(it) } == true ||
            uri.fragment?.let { '=' in it && credentialParam.containsMatchIn(it) } == true)) return null
    return value
}

internal fun browserInput(raw: String): String? = typedAddress(raw)

internal fun browserHost(url: String) = runCatching { URI(url).host }.getOrNull().orEmpty()
internal fun publicAsset(raw: String?): String? = validatedWebUrl(raw, publicOnly = true)


// A URL selected by a rendered page is less trustworthy than one supplied
// deliberately. Exclude authentication routes and temporary or private links
// before exposing any candidate to the player, downloader, clipboard or share UI.
private val temporaryAddress = Regex(
    """(?i)(?:^|[?&;])(?:x-amz-[^=]*|x-goog-[^=]*|hdnea|hdnts|policy|key-pair-id|accesskey)="""
)
private val privatePath = Regex("""(?i)(?:^|/)(?:private|direct|messages|inbox|checkout|settings|payments)(?:/|$)""")

internal fun screenAsset(raw: String?): String? {
    val url = cleanXShare(publicAsset(raw) ?: return null)
    val uri = URI(url)
    if (browserAccountPath(uri) || privatePath.containsMatchIn(uri.path.orEmpty()))
        return null
    for (part in listOfNotNull(uri.query, uri.fragment)) {
        if (transientParam.containsMatchIn(part) || temporaryAddress.containsMatchIn(part)) return null
    }
    return url.takeIf { linkIn(it) == it }
}

internal fun screenPageAllowed(page: String?) =
    screenAsset(page)?.let { rememberedUrl(it) != null } == true

internal fun mediaUrl(url: String, mime: String = ""): String? {
    val safe = publicAsset(url) ?: return null
    val type = mime.lowercase().substringBefore(';')
    if (type.contains("package-archive") || type.contains("executable") || type.contains("drm")) return null
    return safe.takeIf { type.startsWith("audio/") || type.startsWith("video/") ||
        type == "application/vnd.apple.mpegurl" || type == "application/x-mpegurl" ||
        type == "application/dash+xml" || mediaPath.containsMatchIn(URI(it).path.orEmpty()) }
}
internal fun audioUrl(url: String) = audioPath.containsMatchIn(URI(url).path.orEmpty())
internal fun browserTitle(raw: String?, url: String) =
    raw.orEmpty().replace(invisible, " ").trim().take(160).ifBlank { browserHost(url) }

// Never store fragments (which can carry OAuth responses), sign-in pages,
// credentials or short-lived media URLs in automatic history or restored tabs.
internal fun rememberedUrl(raw: String): String? {
    val value = cleanXShare(webUrl(raw)?.substringBefore('#') ?: return null)
    val uri = URI(value)
    if (value.length > 2048 || browserAccountPath(uri) ||
        privatePath.containsMatchIn(uri.path.orEmpty()) || temporaryAddress.containsMatchIn(uri.query.orEmpty()) ||
        transientParam.containsMatchIn(uri.query.orEmpty()) ||
        mediaPath.containsMatchIn(uri.path.orEmpty()) && uri.query != null) return null
    return value
}

internal data class BrowserEntry(
    val url: String,
    val title: String,
    val time: Long = System.currentTimeMillis(),
    val quick: Boolean = false,
    val desktop: Boolean = false
) {
    fun stored() = rememberedUrl(url)?.let {
        copy(url = it, title = browserTitle(title, it))
    }
}

internal val Context.browserStore: BrowserStore
    get() = BrowserStore(getSharedPreferences("browser", Context.MODE_PRIVATE))

/** Only normal tabs are serialized. WebView session state stays in memory. */
internal class BrowserStore(private val storage: SharedPreferences) {
    companion object {
        const val MAX_TABS = 24
        const val HISTORY_LIMIT = 250
    }

    var remember: Boolean
        get() = storage.getBoolean("record", true)
        set(value) { storage.edit { putBoolean("record", value) } }

    private fun read(key: String) = runCatching {
        JSONArray(storage.getString(key, "[]") ?: "[]").items().mapNotNull {
            BrowserEntry(it.text("url"), it.text("title"), it.optLong("time"),
                it.optBoolean("quick"), it.optBoolean("desktop")).stored()
        }
    }.getOrDefault(emptyList())

    private fun write(key: String, entries: List<BrowserEntry>) {
        val data = JSONArray()
        entries.mapNotNull { it.stored() }.forEach {
            data.put(JSONObject().put("url", it.url).put("title", it.title)
                .put("time", it.time).put("quick", it.quick).put("desktop", it.desktop))
        }
        storage.edit { putString(key, data.toString()) }
    }

    val bookmarks get() = read("bookmarks")
    val history get() = read("history")
    val tabs get() = read("tabs").take(MAX_TABS)
    fun bookmark(url: String) = bookmarks.find { it.url == rememberedUrl(url) }
    fun bookmark(item: BrowserEntry, previous: String? = null): Boolean {
        val value = item.stored() ?: return false
        val current = bookmarks.toMutableList()
        val index = current.indexOfFirst { it.url == (previous ?: value.url) }
        current.removeAll { it.url == value.url || it.url == previous }
        current.add(index.coerceIn(0, current.size), value)
        write("bookmarks", current)
        return true
    }

    /** An edit can reorder and unpin shortcuts, never overwrite or erase a bookmark. */
    fun arrangeShortcuts(original: List<String>, ordered: List<String>): Boolean {
        val all = bookmarks
        val pinned = all.filter { it.quick }.associateBy { it.url }
        val keep = ordered.toSet()
        if (pinned.keys.toList() != original || keep.size != ordered.size || !pinned.keys.containsAll(keep))
            return false
        if (ordered == original) return true
        val sorted = ordered.map { pinned.getValue(it) } +
            pinned.values.filterNot { it.url in keep }.map { it.copy(quick = false) }
        val next = sorted.iterator()
        write("bookmarks", all.map { if (it.quick) next.next() else it })
        return true
    }

    fun moveShortcut(from: String, to: String): Boolean {
        val original = bookmarks.filter { it.quick }.map { it.url }
        val items = original.toMutableList()
        val old = items.indexOf(from)
        val destination = items.indexOf(to)
        if (old < 0 || destination < 0 || old == destination) return false
        items.add(destination, items.removeAt(old))
        return arrangeShortcuts(original, items)
    }

    fun pinBookmarks(urls: Set<String>, pin: Boolean) {
        val current = bookmarks
        if (current.none { it.url in urls && it.quick != pin }) return
        write("bookmarks", current.map { if (it.url in urls) it.copy(quick = pin) else it })
    }

    fun bookmarkVisits(urls: Set<String>) {
        val saved = bookmarks
        val existing = saved.mapTo(hashSetOf()) { it.url }
        val additions = history.filter { it.url in urls && it.url !in existing }
            .map { it.copy(quick = false, desktop = false) }
        if (additions.isNotEmpty()) write("bookmarks", additions + saved)
    }

    fun visit(item: BrowserEntry, privateTab: Boolean = false) {
        if (privateTab || !remember) return
        val value = item.stored() ?: return
        val old = history
        if (old.firstOrNull()?.let { it.url == value.url && it.title == value.title &&
                value.time - it.time in 0..1500 } == true) return
        write("history", (listOf(value) + old.filterNot { it.url == value.url }).take(HISTORY_LIMIT))
    }

    fun saveTabs(entries: List<BrowserEntry>) {
        write("tabs", entries.filter { it.url.isNotEmpty() }.take(MAX_TABS))
    }

    fun remove(urls: Set<String>, fromHistory: Boolean) {
        val key = if (fromHistory) "history" else "bookmarks"
        write(key, read(key).filterNot { it.url in urls })
    }

    /** A stale address suggestion must not remove a newer visit to the same URL. */
    fun forgetVisit(original: BrowserEntry): Boolean {
        if (!remember) return false
        val visits = history
        if (original !in visits) return false
        write("history", visits.filterNot { it == original })
        return true
    }

    fun clearHistory() = storage.edit { remove("history") }

    fun observeBookmarks(onChange: () -> Unit): SharedPreferences.OnSharedPreferenceChangeListener {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == "bookmarks") onChange()
        }
        storage.registerOnSharedPreferenceChangeListener(listener)
        return listener
    }

    fun stopObserving(listener: SharedPreferences.OnSharedPreferenceChangeListener) =
        storage.unregisterOnSharedPreferenceChangeListener(listener)
}
