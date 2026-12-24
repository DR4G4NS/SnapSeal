package org.snapseal.nativeapp

import java.net.URI
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

private const val MAX_LINKS = 100
private const val MAX_LENGTH = 2048
private val privateRoute = Regex(
    """(?i)(?:^|[./_-])(?:private|messages?|inbox|billing|account|payment|members?|login|signin|oauth2?|auth|token|secret|session|verify|consent|challenge|captcha|adult|nsfw|porn|xxx|18\+)(?:$|[./_-])"""
)
private val binaryPath = Regex(
    """(?i)\.(?:jpe?g|webp|avif|heic|png|gif|m3u|m4s|ts|mp[234]|mpeg|flv|avi|wmv|pdf|zip|rar|apk|exe)(?:$|[/;])"""
)
private val queryId = Regex("""(?:v|video|clip|oid|id)=[a-zA-Z0-9_-]{1,96}""")
private val referral = Regex("""(?:si|feature|t|start|utm_[a-z_]+|igsh|igshid|fbclid|gclid|ref_src)=[a-zA-Z0-9_.~-]{1,180}""")

/** A history entry must identify an actual publication. A URL accepted for immediate
 * playback, a redirect, an arbitrary page or a media URL is not sufficient. */
private fun publicPublication(raw: String): String? {
    if (raw.length !in 10..MAX_LENGTH || rememberedUrl(raw) != raw || !shareablePage(raw) ||
        !screenPageAllowed(raw) || mediaUrl(raw) != null) return null
    val uri = embedUri(raw) ?: return null
    val path = uri.path
    if (privateRoute.containsMatchIn(uri.host + path) || binaryPath.containsMatchIn(path) ||
        path.any { it.isISOControl() || it in "%?#\\" } || "//" in path) return null
    val ids = linkedMapOf<String, String>()
    for (part in uri.rawQuery?.split('&').orEmpty()) {
        if (referral.matches(part)) continue
        if (part.matches(Regex("lang=[a-zA-Z]{2}(?:[_-][a-zA-Z]{2})?")) &&
            uri.host.lowercase().removePrefix("www.").removePrefix("m.") in internationalVideoSites) continue
        if (uri.host == "play.tudou.com" && part.matches(Regex("showid=[a-zA-Z0-9]{10,48}"))) continue
        if (!queryId.matches(part) || ids.put(part.substringBefore('='), part) != null) return null
    }
    // A permalink may contain referrals, but a second publication identifier
    // must never be silently dropped in favour of the one in its path.
    if (ids.isNotEmpty()) {
        val fields = when {
            path.trim('/') in setOf("watch", "video.php", "watch.php") -> setOf("v")
            path.trim('/') == "video_ext.php" -> setOf("oid", "id")
            uri.host.equals("clips.twitch.tv", true) && path.trim('/') == "embed" -> setOf("clip")
            uri.host.equals("player.twitch.tv", true) && path.trim('/').isEmpty() -> setOf("video")
            uri.host.equals("geo.dailymotion.com", true) && path.endsWith("/player.html") -> setOf("video")
            else -> return null
        }
        if (ids.keys != fields) return null
    }
    val suffix = if (ids.isEmpty()) "" else ids.values.joinToString("&", "?")
    val page = "https://${uri.host.lowercase()}${uri.rawPath}$suffix"
    NativeYouTube.page(page)?.let { return it.url }
    socialPost(page)?.let { post ->
        // Canonical post links omit share codes and referral parameters.
        val id = post.id
        return when (post.site) {
            SocialSite.INSTAGRAM -> {
                val kind = path.trim('/').substringBeforeLast('/').substringAfterLast('/')
                "https://www.instagram.com/$kind/$id/"
            }
            SocialSite.FACEBOOK -> "https://www.facebook.com/watch?v=$id"
            SocialSite.X -> "https://x.com/i/web/status/$id" + when {
                post.slot == 0 -> ""
                post.photo -> "/photo/${post.slot}"
                else -> "/video/${post.slot}"
            }
            SocialSite.TIKTOK -> if (post.photo) null else "https://www.tiktok.com/video/$id"
            SocialSite.KWAI -> "https://www.kwai.com/video/$id"
            SocialSite.SNACK -> "https://www.snackvideo.com/video/$id"
            SocialSite.BLUESKY -> "https://bsky.app/profile/${post.author}/post/$id"
            SocialSite.PINTEREST -> "https://www.pinterest.com/pin/$id/"
            SocialSite.OK -> "https://ok.ru/video/$id"
            SocialSite.VK -> "https://vk.com/video$id"
        }?.takeIf { post.samePost(socialPost(it)) }
    }
    broadcastRoute(page)?.let { return if (it.kind == BroadcastKind.TWITCH_CHANNEL) null else it.official }
    embedTarget(page)?.let { return it.url }
    if (ids.isNotEmpty()) return null
    Spotlight.id(page)?.let { return "https://www.snapchat.com/spotlight/$it" }
    val clean = URI(page)
    if (ThreadMedia.samePost(clean, clean)) return "https://www.threads.com${clean.rawPath.trimEnd('/')}"
    musicPageLink(page)?.let { return if (it.short || it.collection) null else it.url }
    NativeOpenMusic.link(page)?.let { return if (it.single) it.url else null }
    return embedArticle(page)?.takeIf { it.domain in setOf("bola.com", "mthai.com", "youku.com",
        "tudou.com", "iqiyi.com", "vidio.com") || it.domain in internationalVideoSites }?.url
}

internal fun recoveryPage(raw: String): String? = runCatching {
    val page = publicPublication(raw) ?: return null
    // The on-disk representation must pass the same checks when read back.
    page.takeIf { publicPublication(it) == it && !isCollectionUrl(it) }
}.getOrNull()

/** The ID is the random trash directory name, never the transfer ID or a local path.
 * Zero means no index was specified. Explicit carousel positions start at one. */
internal data class DeletedSource(val entry: String, val page: String, val index: Int) {
    val identity get() = page to index.coerceAtLeast(1)
    internal fun valid() = index >= 0 && entry.length == 36 &&
        runCatching { UUID.fromString(entry).toString() == entry }.getOrDefault(false) && recoveryPage(page) == page
}

internal fun Transfer.recoveryPageIfOwned(owned: Boolean): String? {
    if (!owned || stage != Stage.DONE || privateDownload || sealedInput.isNotEmpty() ||
        !uri.startsWith("content://") || format.playlistIndex < 0) return null
    return recoveryPage(url)
}

/** A stale dialog cannot authorize a different part of the same publication. */
internal fun Transfer.sameRemoval(live: Transfer?): Boolean =
    live != null && id == live.id && uri == live.uri && destination == live.destination && url == live.url &&
        format.playlistIndex == live.format.playlistIndex && live.stage == Stage.DONE &&
        !live.privateDownload && live.sealedInput.isEmpty()

private fun compactSources(entries: Sequence<DeletedSource>) =
    entries.distinctBy { it.entry }.distinctBy { it.identity }.take(MAX_LINKS).toList()

private fun unpackSources(raw: String): List<DeletedSource> {
    if (raw.length > (MAX_LENGTH + 54) * MAX_LINKS) return emptyList()
    return compactSources(raw.lineSequence().take(MAX_LINKS).mapNotNull { line ->
        val parts = line.split('\t', limit = 3)
        if (parts.size != 3) return@mapNotNull null
        DeletedSource(parts[0], parts[2], parts[1].toIntOrNull() ?: return@mapNotNull null)
            .takeIf { it.valid() }
    })
}

/** One process-wide store. Invalidating a consent also blocks writes from a batch
 * still copying after the user cleared history or disabled source retention. */
internal class DeletedSourceStore(
    private val enabled: () -> Boolean,
    private val read: () -> String,
    private val write: (String) -> Unit
) {
    private val state = MutableStateFlow<List<DeletedSource>?>(null)
    val changes = state.asStateFlow()
    private var revision = Any()

    class Consent internal constructor(internal val revision: Any)

    private fun permitted(): Boolean {
        if (enabled()) return true
        revision = Any()
        if (state.value?.isEmpty() != true) publish(emptyList())
        return false
    }

    @Synchronized fun offer(): Consent? = if (permitted()) Consent(revision) else null

    private fun publish(items: List<DeletedSource>, original: String? = null) {
        val encoded = items.joinToString("\n") { "${it.entry}\t${it.index}\t${it.page}" }
        if (encoded != original) write(encoded)
        state.value = items
    }

    @Synchronized fun entries(): List<DeletedSource> {
        if (!permitted()) return emptyList()
        state.value?.let { return it }
        val raw = read()
        val entries = unpackSources(raw)
        publish(entries, raw)
        return entries
    }

    @Synchronized fun remember(consent: Consent?, additions: List<DeletedSource>) {
        if (!permitted() || consent?.revision !== revision || additions.isEmpty()) return
        val valid = additions.asReversed().asSequence().filter { it.valid() }
        val previous = entries()
        val updated = compactSources(valid + previous.asSequence())
        if (updated != previous && permitted() && consent?.revision === revision) publish(updated)
    }

    @Synchronized fun forget(ids: Set<String>) {
        if (ids.isEmpty()) return
        val previous = entries()
        val remaining = previous.filterNot { it.entry in ids }
        if (remaining.size != previous.size) publish(remaining)
    }

    @Synchronized fun forgetPage(url: String, index: Int) {
        if (index < 0 || url.isBlank()) return
        val previous = entries()
        if (previous.isEmpty()) return
        val key = (recoveryPage(url) ?: return) to index.coerceAtLeast(1)
        val remaining = previous.filterNot { it.identity == key }
        if (remaining.size != previous.size) publish(remaining)
    }

    @Synchronized fun clear() {
        revision = Any()
        publish(emptyList())
    }

    @Synchronized fun resolve(entry: DeletedSource): DeletedSource? =
        entries().firstOrNull { it == entry && it.valid() }

    /** The store accepts only verified canonical publications. Use its current
     * order and require the exact selected records, including their trash IDs. */
    @Synchronized fun resolve(selected: Set<DeletedSource>): List<DeletedSource> {
        if (selected.isEmpty()) return emptyList()
        val matches = entries().filter { it in selected }
        return if (matches.size == selected.size) matches else emptyList()
    }
}
