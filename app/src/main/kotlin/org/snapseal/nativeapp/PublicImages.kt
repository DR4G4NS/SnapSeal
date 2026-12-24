package org.snapseal.nativeapp

import java.net.URL
import javax.net.ssl.HttpsURLConnection

/** Validate each image location, including redirects from public metadata. */
internal fun imageConnection(source: String): HttpsURLConnection {
    var target = source
    repeat(6) {
        val url = URL(webUrl(target) ?: error("Dirección de portada no válida."))
        val connection = url.openConnection() as HttpsURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 8000
            connection.readTimeout = 12000
            connection.setRequestProperty("Accept", "image/*")
            val code = connection.responseCode
            when (code) {
                in 200..299 -> return connection
                301, 302, 303, 307, 308 -> {
                    val destination = connection.getHeaderField("Location") ?: error("Redirección incompleta.")
                    target = URL(url, destination).toString()
                    connection.disconnect()
                }
                else -> error("No se pudo obtener la imagen.")
            }
        } catch (error: Throwable) {
            connection.disconnect()
            throw error
        }
    }
    error("Demasiadas redirecciones.")
}
