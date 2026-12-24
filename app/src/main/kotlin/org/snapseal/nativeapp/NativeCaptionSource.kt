package org.snapseal.nativeapp

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import java.io.IOException
import java.io.InterruptedIOException
import kotlinx.coroutines.runBlocking

/** Resolve only the selected timed-text sidecar on Media3's loader thread. Keep the real URI so
 * media error handling can turn off a missing caption without restarting another source. */
@OptIn(UnstableApi::class)
internal class NativeCaptionSource(
    private val ordinary: DataSource.Factory, private val exact: Uri,
    private val load: suspend () -> String?
) : DataSource {
    private val listeners = mutableListOf<TransferListener>()
    private var delegate: DataSource? = null

    override fun addTransferListener(listener: TransferListener) {
        if (listener !in listeners) {
            listeners += listener
            delegate?.addTransferListener(listener)
        }
    }

    override fun open(dataSpec: DataSpec): Long {
        check(delegate == null)
        val data = if (dataSpec.uri != exact) ordinary.createDataSource() else {
            val vtt = try { runBlocking { load() } } catch (e: InterruptedException) {
                throw InterruptedIOException().apply { initCause(e) }
            } catch (e: IOException) {
                throw e
            } catch (e: Exception) {
                throw IOException("Subtítulos no disponibles.", e)
            }
            if (vtt.isNullOrBlank()) throw IOException("Subtítulos no disponibles.")
            ByteArrayDataSource(vtt.toByteArray(Charsets.UTF_8))
        }
        delegate = data
        listeners.forEach(data::addTransferListener)
        return data.open(dataSpec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int) =
        checkNotNull(delegate).read(buffer, offset, length)

    override fun getUri(): Uri? = delegate?.uri
    override fun getResponseHeaders(): Map<String, List<String>> = delegate?.responseHeaders.orEmpty()
    override fun close() {
        val open = delegate
        delegate = null
        open?.close()
    }
}

@OptIn(UnstableApi::class)
internal fun DataSource.Factory.withCaption(
    track: Subtitle?, selected: Uri?, restricted: Boolean
): DataSource.Factory {
    if (track == null || selected == null || selected.toString() != track.url ||
        !track.isManifestTrack && !NativeTimedText.supports(track.ext)) return this
    return DataSource.Factory {
        NativeCaptionSource(this, selected) {
            if (track.isManifestTrack) track.manifestVtt(restricted) else NativeTimedText.read(track.url, restricted)
        }
    }
}
