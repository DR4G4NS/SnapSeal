package org.snapseal.nativeapp

import java.io.Closeable
import java.net.HttpURLConnection
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Interrupt a blocking Android HTTP read on cancellation, even before the first
 * buffer or the response code is available. No socket work on the main thread. */
internal class NativeConnection(
    private val socket: HttpURLConnection, context: CoroutineContext
) : Closeable {
    private val disconnected = AtomicBoolean()
    private val watcher = CoroutineScope(context).launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
        try { awaitCancellation() } finally { if (!context.isActive) disconnect() }
    }

    private fun disconnect() {
        if (disconnected.compareAndSet(false, true)) runCatching { socket.disconnect() }
    }

    /** Ownership passes to the consumer of a successful response. */
    fun release() = watcher.cancel()

    override fun close() {
        disconnect()
        release()
    }
}
