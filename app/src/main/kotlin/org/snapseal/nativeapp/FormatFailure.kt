package org.snapseal.nativeapp

/** Keep the cause across the resolver, format sheet and adapter boundary.
 * In particular, a refusal is not the same as an empty public format table. */
internal val NativeHttpError.refused: Boolean
    get() = status == 401 || status == 403 || status == 429 || status == 451 ||
        redirect == SearchRedirect.VERIFICATION

internal val Throwable.stopFormatLookup: Boolean
    get() = when (this) {
        is NativeHttpError -> refused
        is ProtectedMedia, is NativeDriveConfirmation, is NativeOpenMusicOnly, is YouTubeAccessDenied,
        is PublicPlayers, is XPostChanged, is AdapterRefusal -> true
        else -> false
    }

internal const val UNSUPPORTED = "Este sitio no ofrece una descarga compatible."
internal const val NO_FORMATS = "El formato solicitado no está disponible. Prueba con otra calidad."
internal const val NOT_FOUND = "No se pudo obtener el contenido. Comprueba que el enlace sea público."
internal const val NO_PUBLIC_FORMATS = "No se encontraron formatos públicos compatibles."

/** Keep the original failure on an unknown diagnostic or a transport error. */
internal fun IllegalStateException.withOfficialPlayer(available: PublicPlayers?): IllegalStateException {
    if (available == null || stopFormatLookup || this is java.util.concurrent.CancellationException) return this
    return when (message) {
        UNSUPPORTED, NO_FORMATS, NO_PUBLIC_FORMATS -> available
        else -> this
    }
}

private class AdapterRefusal(message: String) : IllegalStateException(message)
private val responseStatus = Regex("""\b(?:http(?: error|/[0-9.]+)?|status(?: code)?|response code)\s*[:=]?\s*(401|403|429|451)\b""")

/** Never pass the tool output to the UI. It can contain paths, IDs or temporary links. */
internal fun adapterFailure(stderr: String): IllegalStateException {
    val msg = stderr.takeLast(3072).lowercase()
    val status = responseStatus.find(msg)?.groupValues?.get(1)
    return when {
        "drm" in msg -> ProtectedMedia()
        status == "451" || "geo-restricted" in msg || "not available in your country" in msg ||
            "not available from your location" in msg ->
            AdapterRefusal("El contenido no está disponible en tu región.")
        status == "401" || "sign in" in msg || "login" in msg || "cookies" in msg ||
            "private video" in msg || "requires authentication" in msg ->
            AdapterRefusal("El sitio requiere una sesión o una verificación. Prueba con otro enlace público.")
        status == "403" || status == "429" || "too many requests" in msg || "forbidden" in msg ->
            AdapterRefusal("El sitio ha limitado el acceso. Inténtalo más tarde.")
        "no space" in msg -> IllegalStateException("No queda suficiente espacio en el dispositivo.")
        "network" in msg || "timeout" in msg || "timed out" in msg || "resolve" in msg ->
            IllegalStateException("No se pudo conectar. Comprueba tu conexión.")
        "unsupported url" in msg -> IllegalStateException(UNSUPPORTED)
        "format" in msg -> IllegalStateException(NO_FORMATS)
        else -> IllegalStateException(NOT_FOUND)
    }
}
