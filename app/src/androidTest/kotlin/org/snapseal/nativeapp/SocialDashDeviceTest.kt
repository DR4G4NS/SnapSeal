package org.snapseal.nativeapp

import android.media.MediaExtractor
import android.media.MediaFormat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayInputStream
import java.io.File
import java.net.URL
import java.util.concurrent.ConcurrentLinkedQueue
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Public post shapes, synthetic media, and a transport that cannot reach a
 * network. The test exercises the real format picker, muxer and Android parser. */
@RunWith(AndroidJUnit4::class)
class SocialDashDeviceTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx = inst.targetContext
    private val base = "https://fixture.fbcdn.net/"
    private val manifest = """
        <MPD type="static" mediaPresentationDuration="PT3S"><Period>
          <AdaptationSet mimeType="video/mp4" codecs="avc1.64000a">
            <Representation id="v" width="96" height="64" bandwidth="7500">
              <BaseURL>${base}selected.mp4?edition=second</BaseURL>
            </Representation>
          </AdaptationSet>
          <AdaptationSet mimeType="audio/mp4" lang="es" codecs="mp4a.40.2">
            <Representation id="a" bandwidth="24000">
              <BaseURL>${base}sound.m4a?edition=second</BaseURL>
            </Representation>
          </AdaptationSet>
          <AdaptationSet mimeType="text/vtt" lang="es">
            <Representation id="t"><BaseURL>${base}text.vtt</BaseURL></Representation>
          </AdaptationSet>
        </Period></MPD>""".trimIndent()

    private fun asset(track: Int) = listOf("init-$track.m4s", "frag-$track-1.m4s",
        "frag-$track-2.m4s", "frag-$track-3.m4s").fold(byteArrayOf()) { bytes, name ->
        bytes + inst.context.assets.open("segments/$name").use { it.readBytes() }
    }

    private class Reply(address: String, val data: ByteArray) : HttpsURLConnection(URL(address)) {
        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun usingProxy() = false
        override fun getCipherSuite() = "fixture"
        override fun getLocalCertificates() = null
        override fun getServerCertificates() = emptyArray<java.security.cert.Certificate>()
        override fun getResponseCode() = 200
        override fun getHeaderField(key: String?) = null
        override fun getContentType() = if (url.path.endsWith(".m4a")) "audio/mp4" else "video/mp4"
        override fun getContentLengthLong() = data.size.toLong()
        override fun getInputStream() = ByteArrayInputStream(data)
    }

    @Test fun pairedStreamsAndTextFromThreePostShapes(): Unit = runBlocking {
        val engine = Engine(ctx, nativeOnly = true)
        assumeTrue(engine.canConvert)
        val report = File(ctx.cacheDir, "social-fixtures.tsv")
        report.writeText("site\titem\tinputs\tbytes\tvideo_ms\taudio_ms\tcaptions\n")
        val clip = JSONObject().put("code", "Example_1").put("media_type", 2)
            .put("video_dash_manifest", manifest).put("video_duration", 3)
        val album = JSONObject().put("code", "Album_1").put("carousel_media", JSONArray()
            .put(JSONObject(clip.toString().replace("selected.mp4", "different.mp4")))
            .put(JSONObject().put("media_type", 1).put("display_url", "${base}photo.jpg"))
            .put(clip))
        val fb = JSONObject().put("id", "1234567").put("videoDeliveryLegacyFields",
            JSONObject().put("dash_manifest", manifest).put("browser_native_sd_url", "${base}unused.mp4")
                .put("sd_height", 32))
        val cases = listOf(Triple("reel", "https://www.instagram.com/reel/Example_1/", clip),
            Triple("carousel", "https://www.instagram.com/p/Album_1/", album),
            Triple("facebook", "https://www.facebook.com/Example/videos/1234567/", fb))
        val items = mapOf("selected.mp4" to asset(0), "sound.m4a" to asset(1))
        for ((name, url, data) in cases) ctx.inScratch { folder ->
            val html = """<html><head><title>Local</title><meta property="og:url" content="$url"></head>
               <body><script type="application/json">$data</script></body></html>"""
            suspend fun read(body: String): Media {
                val json = checkNotNull(NativeSocial.parse(url, body))
                val post = checkNotNull(NativeResolver(true, false).normalize(url, json, "native-social", 0))
                if (name != "carousel") return post
                assertEquals(listOf(1,3), post.parts.map { it.clip.itemIndex })
                return post.parts.last()
            }
            val previous = read(html.replace("edition=second", "edition=first"))
            val selection = previous.formats.single { !it.audio && '+' in it.selector }
            val format = checkNotNull(selection.withOptions(null, previous.captionsFor(selection).single()))
            val updated = read(html)
            val plan = checkNotNull(updated.nativePlan(format, true))
            assertTrue(plan.split)
            val inputs = ConcurrentLinkedQueue<String>()
            val files = NativeFile { address, _ ->
                require(address.startsWith(base) && address.endsWith("?edition=second"))
                val filename = URL(address).path.removePrefix("/")
                inputs.add(filename)
                Reply(address, items.getValue(filename))
            }
            val transfer = NativeTransfer(0, false, engine::localFfmpeg, files = files,
                readDocument = { address, _, _ ->
                    require(address == "${base}text.vtt")
                    inputs.add("text.vtt")
                    "WEBVTT\n\n00:00:00.100 --> 00:00:01.800\nSnapSeal\n\n"
                })
            val result = transfer.save(plan, folder) {}
            assertEquals(setOf("selected.mp4", "sound.m4a", "text.vtt"), inputs.toSet())
            assertEquals(3, inputs.size)
            val extractor = MediaExtractor()
            try {
                extractor.setDataSource(result.absolutePath)
                val tracks = (0 until extractor.trackCount).map { extractor.getTrackFormat(it) }
                fun type(track: MediaFormat) = track.getString(MediaFormat.KEY_MIME).orEmpty()
                fun ms(prefix: String) = tracks.single { type(it).startsWith(prefix) }
                    .getLong(MediaFormat.KEY_DURATION) / 1000
                val captions = tracks.count { type(it).startsWith("text/") || "subtitle" in type(it) }
                val video = ms("video/")
                val audio = ms("audio/")
                report.appendText("$name\t${format.playlistIndex}\t${inputs.size}\t${result.length()}\t$video\t$audio\t$captions\n")
                assertTrue(video in 2900..3250)
                assertTrue(audio in 2900..3250)
                assertEquals(1, captions)
            } finally { extractor.release() }
        }
    }
}
