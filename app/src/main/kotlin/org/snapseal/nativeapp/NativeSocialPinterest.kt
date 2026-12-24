package org.snapseal.nativeapp

import org.json.JSONObject

// The first argument is opaque. Only consume the second argument, a single
// complete JSON literal already returned in the public page. Never evaluate JS.
private val pinRegistration = Regex(
    """^window\.__PWS_RELAY_REGISTER_COMPLETED_REQUEST__\s*\(\s*"[^"\\\r\n]{1,8192}"\s*,\s*"""
)
private val pinClassicVariant = Regex("""V_[A-Za-z0-9_]{1,22}""")
private val pinCompactVariant = Regex("""v(?:[0-9]{2,4}P|HLSV[0-9]{1,2}(?:Mobile|MOBILE)?)""")
private val pinBarriers = listOf("isViewerRestricted", "is_viewer_restricted", "isHidden", "is_hidden",
    "hasHiddenInnerPin", "has_hidden_inner_pin", "blockedByMe", "blocked_by_me")
private val pinDenials = setOf("private", "protected", "restricted", "blocked", "login_required", "unauthenticated",
    "unauthorized", "forbidden", "access_denied", "permission_denied", "401", "403", "451")

internal fun pinterestLiteral(text: String): String? {
    val end = text.removeSuffix(";").trimEnd()
    if (!end.endsWith(')')) return null
    val prefix = pinRegistration.find(end) ?: return null
    val start = prefix.range.last + 1
    if (end.getOrNull(start) != '{') return null
    return end.substring(start, end.lastIndex).trimEnd().takeIf { it.endsWith('}') }
}

/** Match the classic label without treating a publisher's name like v720P
 * as a measurement. Actual dimensions always come from the descriptor. */
internal fun pinterestQuality(key: String, compact: Boolean): String? {
    if (!compact) return key.takeIf { pinClassicVariant.matches(it) } ?: "video"
    if (!pinCompactVariant.matches(key)) return null
    val name = key.drop(1)
    return "V_" + if (name.endsWith("mobile", true)) name.dropLast(6) + "_MOBILE" else name
}

internal fun checkPinAccess(item: JSONObject?) {
    socialGuard(item)
    if (item == null) return
    if (pinBarriers.any { item.optBoolean(it) || item.optInt(it) == 1 }) throw ProtectedMedia()
    if (item.socialValue("videoStatus", "statusCode", "status").lowercase() in pinDenials) throw ProtectedMedia()
    val errors = item.optJSONArray("errors") ?: return
    for (i in 0 until minOf(30, errors.length())) {
        val error = errors.optJSONObject(i) ?: continue
        if (error.socialValue("code", "statusCode").lowercase() in pinDenials ||
            error.optJSONObject("extensions").socialValue("code").lowercase() in pinDenials) throw ProtectedMedia()
    }
}

private data class PinFile(val address: String, val width: Int, val height: Int, val durationMs: Long)

/** Some pages publish both a detail card and a summary. A mobile alias may be
 * omitted by the summary only if the detail card maps it to the exact same file. */
private fun SocialPost.pinFiles(video: JSONObject): Map<String, PinFile>? {
    val list = video.optJSONObject("videoList") ?: return null
    val files = mutableMapOf<String, PinFile>()
    for (name in list.keys()) {
        val row = list.optJSONObject(name) ?: continue
        val label = pinterestQuality(name, true) ?: return null
        val address = asset(row.socialValue("url")) ?: return null
        val width = row.optInt("width")
        val height = row.optInt("height")
        // The optional mobile alias sometimes has no duration. The enclosing
        // card describes the post, not this representation. Its value cannot
        // substitute for the duration explicitly published for this very URL.
        val mobileAlias = label == "V_HLSV3_MOBILE"
        val duration = if (!row.isNull("duration")) row.optLong("duration", -1L)
            else if (mobileAlias) 0L else video.optLong("duration")
        if (width !in 1..16384 || height !in 1..16384 ||
            duration !in 1L..604_800_000L && !(mobileAlias && duration == 0L)) return null
        if (files.put(label, PinFile(address, width, height, duration)) != null) return null
    }
    val primary = files["V_HLSV4"]
    val mobile = files["V_HLSV3_MOBILE"]
    if (primary != null && mobile != null) {
        val declared = if (mobile.durationMs == 0L) mobile.copy(durationMs = primary.durationMs) else mobile
        if (declared == primary) files.remove("V_HLSV3_MOBILE")
    }
    if (files.values.any { it.durationMs == 0L }) return null
    return files.takeIf { it.isNotEmpty() }
}

private fun SocialPost.samePinFiles(first: JSONObject, next: JSONObject): Boolean {
    fun sameId(left: JSONObject, right: JSONObject, key: String): Boolean {
        val value = left.socialValue(key)
        return value.isNotBlank() && value == right.socialValue(key)
    }
    // Each pin.entityId has already been checked against the requested permalink.
    if (!sameId(first, next, "id")) return false
    val a = first.optJSONObject("videos") ?: return false
    val b = next.optJSONObject("videos") ?: return false
    if (!sameId(a, b, "entityId") || !sameId(a, b, "id")) return false
    val files = pinFiles(a) ?: return false
    return files == pinFiles(b)
}

/** Match the pin itself, never nested recommendations or a video entity's
 * own ID. The numeric entityId is independent of the renderer's opaque id. */
internal fun SocialPage.publishedPin(): JSONObject? {
    if (post.site != SocialSite.PINTEREST) return null
    var selected: JSONObject? = null
    for (page in publicPinRecords()) {
        val envelope = page.optJSONObject("data") ?: continue
        val result = envelope.optJSONObject("v3GetPinQueryv2") ?: continue
        val pin = result.optJSONObject("data")
        if (pin != null && pin.socialValue("entityId").let { it.isNotBlank() && it != post.id }) continue
        checkPinAccess(page)
        checkPinAccess(envelope)
        checkPinAccess(result)
        if (pin == null || pin.socialValue("__typename") != "Pin" || pin.socialValue("entityId") != post.id)
            continue
        checkPinAccess(pin)
        checkPinAccess(pin.optJSONObject("pinner"))
        val video = pin.optJSONObject("videos")
        checkPinAccess(video)
        val variants = video?.optJSONObject("videoList")
        checkPinAccess(variants)
        if (variants != null) {
            if (variants.length() > 30) {
                allowStandaloneVideo = false
                continue
            }
            for (key in variants.keys()) checkPinAccess(variants.optJSONObject(key))
        }
        val status = pin.socialValue("videoStatus").lowercase()
        val other = pin.socialValue("id")
        // A selected page with a restriction or a carousel cannot be downgraded
        // to a single preview or a different attachment on a subsequent read.
        if (status !in setOf("", "ready", "complete", "completed", "available") ||
            pin.optBoolean("isPromoted") || pin.optBoolean("isDownstreamPromotion") ||
            pin.optJSONObject("storyPinData") != null || pin.optJSONObject("carouselData") != null ||
            other.isNotEmpty() && other.all { it.isDigit() } && other != post.id ||
            (page.optJSONArray("errors")?.length() ?: 0) > 0) {
            allowStandaloneVideo = false
            continue
        }
        if (!identified || variants == null || !variants.keys().asSequence().any { pinCompactVariant.matches(it) })
            continue
        if (selected == null) selected = pin
        else if (!post.samePinFiles(selected, pin)) allowStandaloneVideo = false
    }
    return selected
}
