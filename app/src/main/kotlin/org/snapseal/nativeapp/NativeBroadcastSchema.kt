package org.snapseal.nativeapp

import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

private val unrelatedVideo = Regex(
    """(?i)(?:^|[\s_-])(?:ad|ads|advert|sponsored|related|recommended|recommendations?|suggestions?|comments?|sidebar|trailer|preview)(?:$|[\s_-])"""
)
private val videoPermissions = listOf("downloadEnabled", "allowDownload", "isDownloadable", "canDownload")
private val affirmative = setOf("true", "1", "yes", "enabled")
private val negative = setOf("false", "0", "no", "disabled")

internal fun Element.unrelatedVideo(): Boolean {
    if (hiddenMediaElement(this)) return true
    var node: Element? = this
    while (node != null) {
        if (node.tagName() in setOf("aside", "nav", "footer", "noscript", "blockquote") ||
            node.hasAttr("inert") || node.hasAttr("data-recommendations") || node.hasAttr("data-related") ||
            node.attr("data-ad").lowercase() in affirmative || unrelatedVideo.containsMatchIn(node.className() + " " + node.id()))
            return true
        node = node.parent()
    }
    return false
}

internal fun JSONObject.requireBroadcastAccess() {
    socialGuard(this)
    if (videoPermissions.any { text(it).trim().lowercase() in negative } ||
        text("isAccessibleForFree").lowercase() in negative ||
        listOf("requiresSubscription", "requiresLogin", "isPrivate", "hasDrm", "isPasswordProtected",
            "ageVerificationRequired", "isPremium", "isGeoBlocked").any { text(it).lowercase() in affirmative } ||
        listOf("drm", "has_drm", "contentProtection", "drmFamily").any { key ->
            when (val value = opt(key)) {
                null, JSONObject.NULL -> false
                is JSONObject -> true
                is JSONArray -> value.length() > 0
                else -> value.toString().lowercase() !in setOf("", "none", "false", "0")
            }
        }) throw ProtectedMedia()
}

internal fun JSONObject.authorizesDownload() = videoPermissions.any { text(it).trim().lowercase() in affirmative }
internal fun Element.authorizesDownload() = listOf("data-downloadable", "data-download-enabled",
    "data-allow-download", "data-can-download").any { attr(it).trim().lowercase() in affirmative }

internal fun JSONObject.schemaType(name: String): Boolean {
    fun match(value: String) = value == name || value == "https://schema.org/$name" || value == "http://schema.org/$name"
    val kinds = optJSONArray("@type") ?: return match(text("@type"))
    return (0 until minOf(12, kinds.length())).any { match(kinds.optString(it)) }
}

/** A VideoObject in a WebPage or Article inherits its parent page identity.
 * Do not scan unrelated properties, search results or recommendation arrays. */
internal data class DeclaredVideo(val video: JSONObject, val page: JSONObject? = null) {
    fun identity(id: String, matches: (String) -> Boolean, pageOnly: Boolean = false): Boolean? {
        var found = false
        for (field in listOf("identifier", "videoId", "video_id")) {
            if (!video.has(field) || video.isNull(field)) continue
            val key = video.optJSONObject(field)?.socialValue("value") ?: video.socialValue(field)
            if (key != id && (!key.startsWith("https://") || !matches(key))) return false
            found = true
        }
        for (row in listOfNotNull(video, page)) {
            for (field in listOf("url", "mainEntityOfPage", "embedUrl", "@id")) {
                if (pageOnly && row === video && field == "embedUrl") continue
                val raw = row.optJSONObject(field)?.socialValue("@id", "url") ?: row.socialValue(field)
                if (raw.isBlank() || raw.startsWith('#')) continue
                if (raw == row.text("contentUrl") && mediaUrl(raw) != null) continue
                if (!matches(raw.substringBefore('#'))) return false
                found = true
            }
        }
        return true.takeIf { found }
    }

    fun check() {
        page?.requireBroadcastAccess()
        video.requireBroadcastAccess()
    }
}

internal fun Document.declaredVideos(): List<DeclaredVideo> {
    val found = mutableListOf<DeclaredVideo>()
    var left = 240
    fun visit(value: Any?, parent: JSONObject?, depth: Int) {
        if (--left < 0 || depth > 8) throw NativeLimit()
        when (value) {
            is JSONArray -> for (i in 0 until value.length()) visit(value.opt(i), parent, depth + 1)
            is JSONObject -> {
                if (value.schemaType("VideoObject")) {
                    found.add(DeclaredVideo(value, parent))
                    return
                }
                if (value.has("@graph")) visit(value.opt("@graph"), parent, depth + 1)
                if (value.has("@type") && !value.schemaType("WebPage") && !value.schemaType("Article") &&
                    !value.schemaType("NewsArticle") && !value.schemaType("CreativeWork")) return
                for (field in listOf("mainEntity", "video", "associatedMedia"))
                    if (value.has(field)) visit(value.opt(field), value, depth + 1)
            }
        }
    }
    val scripts = select("script[type=application/ld+json]:not([src])").filterNot { it.unrelatedVideo() }
    if (scripts.size > 16) throw NativeLimit()
    for (script in scripts) {
        val raw = script.data().trim()
        if (raw.length !in 2..400_000 || musicStructureEnd(raw, 0) != raw.length) continue
        visit(socialJson(raw), null, 0)
    }
    return found
}

internal data class DeclaredFile(
    val url: String, val type: String = "", val label: String = "",
    val height: Int = 0, val width: Int = 0, val size: Long = 0
)

private fun JSONObject.asFile(url: String, label: String = "") = DeclaredFile(url, socialValue("encodingFormat", "mime"),
    label.ifBlank { socialValue("quality", "name") }, socialInt("height"), socialInt("width"), optLong("contentSize"))

private fun JSONObject.objects(key: String): List<JSONObject> {
    val rows = optJSONArray(key) ?: return listOfNotNull(optJSONObject(key))
    if (rows.length() > 32) throw NativeLimit()
    return rows.items()
}

/** Only an explicit, public DownloadAction can nominate a file on its own.
 * WatchAction, SeekToAction and inline playback hints have no such effect. */
internal fun JSONObject.downloadActions(id: String, matches: (String) -> Boolean): List<DeclaredFile> {
    val links = mutableListOf<DeclaredFile>()
    for (action in objects("potentialAction")) {
        if (!action.schemaType("DownloadAction")) continue
        when (val subject = action.opt("object")) {
            is JSONObject -> if (DeclaredVideo(subject).identity(id, matches) == false) continue
            is String -> if (!matches(subject)) continue
            null, JSONObject.NULL -> Unit
            else -> continue
        }
        action.requireBroadcastAccess()
        if (action.text("actionStatus").substringAfterLast('/').let { it.isNotEmpty() && it != "PotentialActionStatus" })
            continue
        fun target(value: Any?) {
            when (value) {
                is String -> links.add(action.asFile(value))
                is JSONObject -> {
                    if (value.has("@type") && !value.schemaType("EntryPoint")) return
                    value.requireBroadcastAccess()
                    val href = value.socialValue("urlTemplate", "url")
                    if (href.isNotBlank()) links.add(value.asFile(href, action.text("name")))
                }
            }
        }
        val targets = action.optJSONArray("target")
        if (targets == null) target(action.opt("target")) else {
            if (targets.length() > 16) throw NativeLimit()
            for (index in 0 until targets.length()) target(targets.opt(index))
        }
    }
    return links
}

/** Candidate encodings of the chosen video. The caller also verifies the
 * platform's permission and allowed media hosts before exposing any format. */
internal fun JSONObject.declaredEncodings(id: String, matches: (String) -> Boolean): List<DeclaredFile> =
    (listOf(this) + objects("encoding")).mapNotNull { item ->
        if (item !== this && DeclaredVideo(item).identity(id, matches) == false) return@mapNotNull null
        item.requireBroadcastAccess()
        item.socialValue("contentUrl").takeIf(String::isNotBlank)?.let { item.asFile(it) }
    }
