package org.snapseal.nativeapp

import org.json.JSONObject

internal enum class YouTubeRestriction(val label: String) {
    PRIVATE("Este vídeo de YouTube es privado."),
    AGE("YouTube requiere verificar tu edad para ver este vídeo."),
    RESTRICTED("El modo restringido oculta este vídeo."),
    LOGIN("YouTube requiere iniciar sesión para ver este vídeo."),
    CONFIRM("YouTube requiere una confirmación para ver este vídeo.")
}

internal class YouTubeAccessDenied(val reason: YouTubeRestriction) : IllegalStateException(reason.label)

/** Match the selected player's structured signals. Never guess from localized
 * error text, a missing status, an offline event, or a generic failure. */
internal fun youtubeDenial(
    details: JSONObject?, micro: JSONObject, status: JSONObject?, restricted: Boolean
): YouTubeRestriction? {
    val code = status?.text("status")
    return when {
        details?.optBoolean("isPrivate") == true || micro.optBoolean("isPrivate") ||
            code == "PRIVATE" || code == "VIDEO_PRIVATE" -> YouTubeRestriction.PRIVATE
        code == "AGE_VERIFICATION_REQUIRED" || code == "AGE_CHECK_REQUIRED" || code == "AGE_RESTRICTED" ||
            status?.optBoolean("requiresAgeVerification") == true || micro.optBoolean("isAgeRestricted") ->
            YouTubeRestriction.AGE
        code == "RESTRICTED_MODE" || restricted && !micro.optBoolean("isFamilySafe", true) ->
            YouTubeRestriction.RESTRICTED
        code == "LOGIN_REQUIRED" -> YouTubeRestriction.LOGIN
        code == "CONTENT_CHECK_REQUIRED" -> YouTubeRestriction.CONFIRM
        else -> null
    }
}

/** Recognize a sign-in or consent redirect without following it. */
internal fun youtubeRedirectRestriction(url: String): YouTubeRestriction? {
    val uri = youtubeHttps(url) ?: return null
    val path = uri.rawPath
    val signin = when (uri.host.lowercase()) {
        "consent.google.com", "consent.youtube.com" -> return YouTubeRestriction.CONFIRM
        "accounts.google.com" -> path == "/ServiceLogin" || path == "/signin" ||
            path.startsWith("/signin/") || path.startsWith("/v3/signin/")
        "www.youtube.com", "youtube.com", "music.youtube.com", "m.youtube.com" -> path == "/signin"
        else -> false
    }
    return if (signin) YouTubeRestriction.LOGIN else null
}
