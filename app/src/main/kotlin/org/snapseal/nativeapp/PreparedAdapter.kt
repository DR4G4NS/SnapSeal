package org.snapseal.nativeapp

import java.io.OutputStream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * A one-shot adapter can import its own modules while Kotlin checks a public
 * watch page. It starts with no URL. Only the normal fallback can provide one.
 * No process is shared between pages or kept alive between requests.
 */
internal class AdapterInput(private val timeoutMs: Long = 3_000L) {
    private val requested = CompletableDeferred<Unit>()
    internal class Expired : Exception()

    fun request() {
        check(requested.complete(Unit))
    }

    suspend fun submit(url: String, stream: OutputStream, allowed: () -> Boolean) {
        require(url.length <= 8192 && url.startsWith("https://") && url.none { it.isWhitespace() || it.isISOControl() })
        if (withTimeoutOrNull(timeoutMs) { requested.await() } == null) throw Expired()
        currentCoroutineContext().ensureActive()
        check(allowed()) { "Los ajustes han cambiado. Vuelve a intentarlo." }
        stream.use { it.write("$url\n".toByteArray(Charsets.UTF_8)) }
    }
}

internal class PreparedAdapter private constructor(
    private val input: AdapterInput, private val response: Deferred<String?>
) {
    suspend fun read(): String? {
        input.request()
        return response.await()
    }

    companion object {
        private val slot = Mutex()

        /** Never queue speculative work. The caller can always use the normal
         * path when the slot is busy or the bundled modules are not installed. */
        suspend fun <T> during(
            start: suspend (AdapterInput) -> String?,
            inspect: suspend (PreparedAdapter?) -> T
        ): T {
            return supervisorScope {
                if (!slot.tryLock()) return@supervisorScope inspect(null)
                val input = AdapterInput()
                // Enter try/finally before dispatch so that even immediate
                // cancellation releases the slot after the process is gone.
                val response = async(start = CoroutineStart.UNDISPATCHED) {
                    try {
                        withContext(Dispatchers.IO) { start(input) }
                    } catch (_: AdapterInput.Expired) {
                        null
                    } finally {
                        slot.unlock()
                    }
                }
                try {
                    inspect(PreparedAdapter(input, response))
                } finally {
                    response.cancel()
                }
            }
        }
    }
}
