package org.snapseal.nativeapp

import java.net.URI
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import org.jsoup.nodes.Document

private val restrictions = setOf(
    "hasdrm", "drm", "drmenabled", "isdrm", "isdrmprotected", "encrypted", "isencrypted", "isprotected",
    "protected", "private", "isprivate", "privateitem", "privateaccount", "isprohibited", "isrestricted", "isblocked",
    "isdeleted", "ispaid", "paywall", "ispaywalled", "requirespayment", "loginrequired", "isloginrequired",
    "requireslogin", "requiresauthentication", "requiresmembership", "subscribersonly", "agerestricted",
    "isgeoblocked", "geoblocked", "nodownload", "disabledownload", "downloadblocked", "downloadrestricted"
)
private val unavailable = setOf("isaccessibleforfree", "allowdownload", "downloadallowed", "downloadenabled",
    "canbedownloaded", "candownload", "isdownloadallowed", "canview", "ispublic", "canplay")
private val barrierValues = setOf("private", "protected", "paywall", "paywalled", "paid", "login_required",
    "members_only", "subscriber_only", "locked", "blocked", "friends_only", "restricted")
private val trueValues = setOf("1", "true", "yes", "enabled", "required")
private val falseValues = setOf("0", "false", "no", "disabled")
private val policyFields = setOf("privacy", "visibility", "availability", "access", "status")
private val protectionFields = setOf("drm", "drmdata", "drminfo", "licenseurl", "widevine", "fairplay",
    "contentprotection", "encryptionkey")
private val clearValues = setOf("none", "null", "clear")
private val inlineManifests = setOf("dashmanifestxmlstring", "dashmanifest", "videodashmanifest")
private val guardedFields = restrictions + unavailable + policyFields + protectionFields +
    inlineManifests + "controlslist"
private val barriers = Regex("""(?i)^(?:log ?in|sign ?in|inicia sesión|access denied|security check|captcha|just a moment|verify your identity|content unavailable|video unavailable|verification required|вход|войти|авторизация|доступ ограничен|видеозапись недоступна|проверка безопасности)(?:$|[ ·|:…-])""")
private val initialTweet = Regex("""^(?:window\.)?__INITIAL_STATE__\s*=\s*""")
private val privateKey = Regex("""(?i)(?:^|_)(?:recommendations?|related|ads?|promoted|comments?|replies|suggestions?|feed|timeline|feedback)(?:_|$)""")

/** Check only the selected post and its player metadata, not recommendations or unrelated ads. */
internal fun socialGuard(data: JSONObject?) {
    if (data == null) return
    val keys = data.keys()
    while (keys.hasNext()) {
        val key = keys.next()
        val normalized = key.lowercase().replace("_", "").replace("-", "")
        if (normalized !in guardedFields) continue
        val raw = data.opt(key)
        if (raw == null || raw == JSONObject.NULL) continue
        val value = when (raw) {
            is String -> raw.take(72).trim().lowercase()
            is Number, is Boolean -> raw.toString()
            else -> ""
        }
        if (normalized in restrictions && value in trueValues ||
            normalized in unavailable && value in falseValues ||
            normalized in policyFields && value in barrierValues ||
            normalized in protectionFields &&
                (value.isNotBlank() && value !in falseValues && value !in clearValues ||
                    raw is JSONObject && raw.length() > 0 || raw is JSONArray && raw.length() > 0) ||
            normalized == "controlslist" && "nodownload" in value ||
            normalized in inlineManifests && raw is String && raw.contains("ContentProtection", true)
        ) throw ProtectedMedia()
    }
}

/** Balance quoted JSON before using the platform decoder. Never evaluate inline JavaScript. */
internal fun socialJson(raw: String, offset: Int = 0, exact: Boolean = false): Any? {
    if (offset !in raw.indices || raw[offset] !in "[{") return null
    var quoted = false
    var escaped = false
    var depth = 0
    val end = minOf(raw.length, offset + 1_800_000)
    for (index in offset until end) {
        val c = raw[index]
        if (quoted) {
            if (escaped) escaped = false
            else if (c == '\\') escaped = true
            else if (c == '"') quoted = false
        } else when (c) {
            '"' -> quoted = true
            '[', '{' -> if (++depth > 64) return null
            ']', '}' -> if (--depth == 0) {
                if (exact && index != raw.lastIndex) return null
                return try { JSONTokener(raw.substring(offset, index + 1)).nextValue() }
                catch (_: Exception) { null }
            }
        }
    }
    return null
}

internal fun JSONObject.nestedData(key: String): JSONObject? = when (val value = opt(key)) {
    is JSONObject -> value
    is String -> socialJson(value.trim()) as? JSONObject
    else -> null
}

/** Search bounded JSON trees by exact post identifier. The receiver always validates the record. */
internal fun socialFind(root: Any?, match: (JSONObject) -> Boolean): JSONObject? {
    var remaining = 75_000
    fun visit(node: Any?, depth: Int): JSONObject? {
        if (--remaining < 0 || depth > 40) return null
        when (node) {
            is JSONObject -> {
                if (match(node)) return node
                val names = node.keys()
                while (names.hasNext() && remaining > 0) {
                    val key = names.next()
                    val value = node.opt(key)
                    if ((value is JSONObject || value is JSONArray) && !privateKey.containsMatchIn(key))
                        visit(value, depth + 1)?.let { return it }
                }
            }
            is JSONArray -> for (index in 0 until node.length()) {
                if (remaining <= 0) break
                visit(node.opt(index), depth + 1)?.let { return it }
            }
        }
        return null
    }
    return visit(root, 0)
}

internal fun Document.checkSocialAccess() {
    if (select("video[controlslist],audio[controlslist]").any {
            it.attr("controlslist").split(Regex("\\s+")).any { token -> token.equals("nodownload", true) }
        } || select("[itemprop=isAccessibleForFree]").any { it.attr("content").equals("false", true) } ||
        select("input[type=password]").any {
            it.closest("[hidden],[aria-hidden=true],template") == null
        } || select("form[action*=captcha],form[action*=checkpoint],[data-paywall=true]," +
            "[data-login-required=true],[data-age-gate=true],video[data-drm],audio[data-drm]").isNotEmpty() ||
        barriers.containsMatchIn(title().trim())
    ) throw ProtectedMedia()
}

internal class SocialPage(val post: SocialPost, val document: Document, val pictures: PostPictures? = null) {
    private val metadata = document.select("meta[content]")
    private val matched = mutableListOf<JSONObject>()
    val selected: List<JSONObject> get() = matched
    val scripts = document.select("script:not([src])").take(500)
    private class Record(val text: String, val pin: Boolean = false) {
        val root by lazy(LazyThreadSafetyMode.NONE) { socialJson(text, exact = pin) }
    }
    private val candidates by lazy(LazyThreadSafetyMode.NONE) {
        scripts.asSequence().mapNotNull { tag ->
            val text = tag.data().trim()
            if (text.length !in 2..1_800_000) return@mapNotNull null
            // TikTok's page-level status can omit the item ID when access is unavailable.
            if (post.id !in text && (post.site != SocialSite.TIKTOK || "webapp.video-detail" !in text))
                return@mapNotNull null
            if (text.first() in "[{") return@mapNotNull Record(text)
            if (post.site == SocialSite.PINTEREST)
                return@mapNotNull pinterestLiteral(text)?.let { Record(it, pin = true) }
            if (post.site != SocialSite.X) return@mapNotNull null
            val assignment = initialTweet.find(text) ?: return@mapNotNull null
            val literal = text.substring(assignment.range.last + 1).removeSuffix(";").trim()
            if (literal.startsWith('{') && literal.endsWith('}')) Record(literal) else null
        }.take(40).toList()
    }
    val title by lazy { socialText(meta("og:title").ifBlank { document.title() }) }
    // An image collection, a live post or an unavailable detail can still have a teaser.
    var allowStandaloneVideo = true
    var identified = false
        private set
    private val structured by lazy {
        scripts.asSequence().filter { it.attr("type").equals("application/ld+json", true) }.take(12)
            .mapNotNull { socialJson(it.data().trim()) }.flatMap { raw ->
                when (raw) {
                    is JSONArray -> raw.items().asSequence()
                    is JSONObject -> sequenceOf(raw) + raw.optJSONArray("@graph").items().asSequence()
                    else -> emptySequence()
                }
            }.take(150).toList()
    }

    fun meta(key: String) = metadata.firstOrNull {
        it.attr("property").equals(key, true) || it.attr("name").equals(key, true)
    }?.attr("content")?.trim().orEmpty()

    fun readable(): Boolean {
        document.checkSocialAccess()
        for (node in structured) {
            socialGuard(node)
            socialGuard(node.optJSONObject("mainEntity"))
            socialGuard(node.optJSONObject("video"))
            socialGuard(node.optJSONObject("mainEntity")?.optJSONObject("video"))
        }
        val canonical = document.selectFirst("link[rel=canonical][href]")?.absUrl("href")
        var identity = post
        for (raw in listOfNotNull(canonical, meta("og:url"))) {
            if (raw.isBlank()) continue
            val uri = runCatching { URI(post.url).resolve(raw) }.getOrNull() ?: continue
            val accepted = identity.follow(uri.toString())
            if (accepted != null) {
                identity = accepted
                identified = true
            } else if (socialPost(uri.toString()) != null) return false
        }
        checkPostRestrictions()
        return true
    }

    // A denied post may still have an OG preview. Check the matching record even when the
    // provider has already omitted every source from it. Ignore unrelated people in the page.
    private fun checkPostRestrictions() {
        val nested = listOf("owner", "user", "author", "video", "item_control", "videoDeliveryLegacyFields", "dash_info")
        val identifiers = when (post.site) {
            SocialSite.INSTAGRAM -> arrayOf("code", "shortcode")
            SocialSite.X -> arrayOf("rest_id", "id_str", "id")
            SocialSite.FACEBOOK -> arrayOf("id", "video_id", "videoId")
            SocialSite.KWAI, SocialSite.SNACK -> arrayOf("photoId", "photo_id", "id")
            else -> arrayOf("id", "video_id", "videoId", "aweme_id", "movieId")
        }
        for (record in candidates) {
            socialFind(record.root) { item ->
                // Reuse the mandatory access-control traversal. Avoid allocating a vararg
                // array and scanning the same large feed a second time for each candidate.
                val actual = identifiers.firstNotNullOfOrNull { field ->
                    when (val id = item.opt(field)) {
                        is String -> id.trim().takeUnless { it.isEmpty() || it == "null" }
                        is Number -> id.toString()
                        else -> null
                    }
                }
                if (actual == post.id) {
                    if (matched.size < 256) matched += item
                    socialGuard(item)
                    for (name in nested) socialGuard(item.optJSONObject(name))
                    if (post.site == SocialSite.X) guardTweet(item)
                }
                false
            }
        }
    }

    fun records(vararg hints: String): Sequence<Any> = candidates.asSequence()
        .filter { record -> hints.any { it in record.text } }.mapNotNull { it.root }

    fun publicPinRecords() = candidates.asSequence().filter { it.pin }.mapNotNull { it.root as? JSONObject }

    fun declaredVideo(): JSONObject? {
        if (!identified) return null
        val result = SocialVideo(this)
        val videos = structured.flatMap { row ->
            val main = row.optJSONObject("mainEntity")
            listOfNotNull(row, main, row.optJSONObject("video"), main?.optJSONObject("video"))
        }.filter { it.socialValue("@type").substringAfterLast('/') == "VideoObject" }
        val video = videos.singleOrNull()
        if (video != null) {
            socialGuard(video)
            result.title = video.socialValue("name", "headline")
            result.description = video.socialValue("description")
            result.seconds = video.socialSeconds("duration")
            result.image = video.socialValue("thumbnailUrl").ifEmpty {
                video.optJSONArray("thumbnailUrl")?.optString(0).orEmpty()
            }
            result.author = video.optJSONObject("author").socialValue("name").ifBlank {
                structured.firstNotNullOfOrNull { obj ->
                    obj.optJSONObject("mainEntity")?.optJSONObject("author")?.socialValue("name")
                }.orEmpty()
            }
            result.add("structured", video.socialValue("contentUrl"), video.socialInt("width"), video.socialInt("height"),
                type = video.socialValue("encodingFormat"))
        }
        val og = meta("og:video:secure_url").ifBlank { meta("og:video:url") }.ifBlank { meta("og:video") }
        val kind = meta("og:video:type").lowercase()
        val ext = runCatching { URI(og).path.orEmpty().substringAfterLast('.').lowercase() }.getOrDefault("")
        if (ext in setOf("mp4", "m3u8", "webm", "m4v") || kind in setOf("video/mp4", "video/webm") ||
            kind.contains("mpegurl")) {
            result.add("og", og, meta("og:video:width").toIntOrNull() ?: 0,
                meta("og:video:height").toIntOrNull() ?: 0, type = kind)
        }
        if (result.seconds == 0) result.seconds = meta("video:duration").toIntOrNull() ?: 0
        return result.json()
    }
}
