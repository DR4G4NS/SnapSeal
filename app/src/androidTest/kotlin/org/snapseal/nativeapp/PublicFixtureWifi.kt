package org.snapseal.nativeapp

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Bundle
import android.os.Looper
import androidx.test.platform.app.InstrumentationRegistry
import java.io.IOException
import java.net.URL
import javax.net.ssl.HttpsURLConnection

/** Only for explicitly requested instrumentation. Some Wi-Fi VPNs do not
 * carry Android's validation flag. Check the existing public fixture through
 * the app's default route. Never select, bind or switch to another network. */
internal fun Context.publicFixtureWifi(): Boolean {
    if (unmeteredWifi()) return true
    val args = InstrumentationRegistry.getArguments()
    val check = args.getString("validatePublicWifi")
    val xStatus = check == "x" && args.getString("xWindow") == "public"
    if (!xStatus && check != "mdn" || Looper.myLooper() === Looper.getMainLooper()) return false
    val service = getSystemService(ConnectivityManager::class.java)
    val network = service.activeNetwork ?: return false
    fun suitable(): Boolean {
        if (network != service.activeNetwork || service.isActiveNetworkMetered) return false
        val caps = service.getNetworkCapabilities(network) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
            !caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_SUSPENDED) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) &&
            !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL)
    }
    fun unavailable(reason: String): Boolean {
        // Diagnostics are opt-in and contain no network ID, URL, DNS address or response text.
        InstrumentationRegistry.getInstrumentation().sendStatus(2, Bundle().apply { putString("fixtureWifi", reason) })
        return false
    }
    if (!suitable()) return unavailable("network-not-eligible")
    val sample = if (xStatus) URL("https://x.com/SpaceX/status/2077785645645209727")
        else URL("https://interactive-examples.mdn.mozilla.net/media/cc0-videos/flower.mp4")
    val probe = sample.openConnection() as HttpsURLConnection
    return try {
        probe.requestMethod = "HEAD"
        probe.instanceFollowRedirects = false
        probe.connectTimeout = 4_000
        probe.readTimeout = 4_000
        probe.useCaches = false
        val code = probe.responseCode
        val type = probe.contentType?.substringBefore(';')?.trim()
        when {
            code != 200 -> unavailable("HTTP-$code")
            xStatus && type != "text/html" -> unavailable("unexpected-page")
            !xStatus && (type != "video/mp4" || probe.contentLengthLong != 1_128_375L) ->
                unavailable("unexpected-fixture")
            !suitable() -> unavailable("network-changed")
            else -> true
        }
    } catch (e: IOException) {
        unavailable(e.javaClass.simpleName)
    } finally {
        probe.disconnect()
    }
}
