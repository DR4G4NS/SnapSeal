package org.snapseal.nativeapp

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.media3.common.PlaybackException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** A connection failure and an actual offline interval are both required.
 * A server response, a decoder error or a stalled but online server never
 * triggers a new request here. */
internal fun PlayEntry.canResumeNetwork(code: Int, status: Int?, playing: Boolean): Boolean =
    playing && clip != null && local == null && recordHistory && status == null &&
        (code == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
            code == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT)

internal enum class NetworkReadiness { OFFLINE, UNSUITABLE, READY }

internal fun networkReadiness(
    validated: Boolean, metered: Boolean, wifi: Boolean, wifiOnly: Boolean
): NetworkReadiness = when {
    !validated -> NetworkReadiness.OFFLINE
    metered || wifiOnly && !wifi -> NetworkReadiness.UNSUITABLE
    else -> NetworkReadiness.READY
}

internal fun ConnectivityManager.networkReadiness(wifiOnly: Boolean): NetworkReadiness {
    val caps = getNetworkCapabilities(activeNetwork)
    return networkReadiness(
        caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true,
        caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) != true,
        caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true, wifiOnly
    )
}

/** Events are hints only. Check the current default route on the main
 * thread so a late callback from an old network cannot authorize playback. */
internal fun ConnectivityManager.defaultRouteSignals(): Flow<Unit> = callbackFlow {
    val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) { trySend(Unit) }
        override fun onLost(network: Network) { trySend(Unit) }
    }
    try {
        registerDefaultNetworkCallback(callback)
    } catch (_: RuntimeException) {
        close()
        return@callbackFlow
    }
    trySend(Unit) // close the gap between the offline check and registration
    awaitClose { runCatching { unregisterNetworkCallback(callback) } }
}.conflate()

/** One owner on the main thread. At most one wakeup per failed navigation or
 * media item, even if Android sends several capability changes. */
internal class NetworkRecovery(
    private val scope: CoroutineScope,
    private val connection: () -> NetworkReadiness,
    private val signals: () -> Flow<Unit>,
    private val changed: () -> Unit,
    private val timeoutMs: Long = 45_000L
) {
    private var pending: Job? = null
    private var used = false
    val waiting get() = pending != null

    fun reset() {
        cancel()
        used = false
    }

    fun cancel() {
        val job = pending ?: return
        pending = null
        job.cancel()
        changed()
    }

    fun schedule(allowed: () -> Boolean, resume: () -> Unit): Boolean {
        if (used || waiting || !allowed() || connection() != NetworkReadiness.OFFLINE) return false
        used = true
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val ready = withTimeoutOrNull(timeoutMs) {
                    signals().firstOrNull { connection() == NetworkReadiness.READY }
                }
                if (ready != null && pending === coroutineContext[Job] && allowed() &&
                    connection() == NetworkReadiness.READY) resume()
            } finally {
                if (pending === coroutineContext[Job]) {
                    pending = null
                    changed()
                }
            }
        }
        pending = job
        changed()
        job.start()
        return true
    }
}
