package org.snapseal.nativeapp

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Deterministic local traffic, only when the queue is idle. Preferences are restored. */
@RunWith(AndroidJUnit4::class)
class BandwidthDeviceTest {
    private val inst get() = InstrumentationRegistry.getInstrumentation()
    private val app get() = inst.targetContext.app
    private val url = "https://media.example.org/"
    private class Reply(url: String, val data: ByteArray) : HttpsURLConnection(URL(url)) {
        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun usingProxy() = false
        override fun getCipherSuite() = "fixture"
        override fun getLocalCertificates() = null
        override fun getServerCertificates() = null
        override fun getResponseCode() = 200
        override fun getHeaderField(name: String?): String? = null
        override fun getContentLengthLong() = data.size.toLong()
        override fun getContentType() = if (url.path.endsWith(".mp4")) "video/mp4" else "video/mp2t"
        override fun getInputStream() = data.inputStream()
    }

    private fun set(kib: Int?) {
        inst.runOnMainSync {
            app.prefs.edit().apply {
                if (kib == null) remove("limitKiB") else putInt("limitKiB", kib)
            }.apply()
        }
        assertEquals(kib ?: 0, app.engine.bandwidth.limitKiB)
    }

    @Test fun mixedDirectAndHlsShareTheCapAndReactWhileRunning(): Unit = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("rateTiming") == "true")
        assumeTrue(app.queue.items.value.none { it.downloading })
        val previous = app.prefs.getInt("limitKiB", 0).takeIf { app.prefs.contains("limitKiB") }
        val src = Source(url + "input.mp4", emptyMap(), "https")
        val playlist = Source(url + "index.m3u8", emptyMap(), "m3u8_native")
        val manifest = "#EXTM3U\n#EXTINF:3,\nclip.ts\n#EXT-X-ENDLIST\n".toByteArray()
        val packet = ByteArray(188).apply { this[0] = 0x47; this[1] = 0x40; this[2] = 0x21; this[3] = 0x10 }
        val ts = ByteArray(256 * 188) { packet[it % 188] }
        val movie = ByteArray(96 * 1024 - ts.size).apply {
            this[3] = 20
            "ftypisom".toByteArray().copyInto(this, 4)
        }
        val files = NativeFile { link, _ -> Reply(link, movie) }
        val hls = NativeHlsClient { link, _ -> Reply(link, if (link == playlist.url) manifest else ts) }
        try {
            withContext(app.engine.bandwidth) {
                app.inScratch { folder ->
                    set(64)
                    val start = SystemClock.elapsedRealtime()
                    val direct = async { files.download(src, folder, "video", NativeKind("mp4", false), 0) {} }
                    val parts = async { hls.download(playlist, folder, "main", 0) {} }
                    val results = withTimeout(7000) { direct.await() to parts.await() }
                    val elapsed = SystemClock.elapsedRealtime() - start
                    assertArrayEquals(movie, results.first.readBytes())
                    assertArrayEquals(ts, results.second.readBytes())
                    assertTrue("Combined transfer took $elapsed ms", elapsed in 1310..3500)
                    set(16)
                    val began = CompletableDeferred<Unit>()
                    val changing = async {
                        files.download(src, folder, "audio", NativeKind("mp4", false), 16) { began.complete(Unit) }
                    }
                    withTimeout(1500) { began.await() }
                    delay(160)
                    assertTrue(changing.isActive)
                    val change = SystemClock.elapsedRealtime()
                    set(0)
                    val done = withTimeout(1500) { changing.await() }
                    val released = SystemClock.elapsedRealtime() - change
                    assertArrayEquals(movie, done.readBytes())
                    File(app.cacheDir, "bandwidth.tsv").writeText(
                        "bytes\tlimitKiB\tidealMs\tcombinedMs\tafterUnlimitedMs\n98304\t64\t1500\t$elapsed\t$released\n"
                    )
                }
            }
        } finally { set(previous) }
    }
}
