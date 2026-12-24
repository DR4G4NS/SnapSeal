package org.snapseal.nativeapp

import android.media.MediaDataSource
import android.media.MediaExtractor
import android.media.MediaFormat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Verify the audio metadata against the OS demuxer on a bounded in-memory
 * prefix. An incomplete MP4 header is inconclusive, never proof of silence. */
@RunWith(AndroidJUnit4::class)
class SocialTrackProbeTest {
    private class Prefix(val bytes: ByteArray, val length: Int) : MediaDataSource() {
        override fun getSize() = length.toLong()
        override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
            if (size == 0) return 0
            if (position !in 0L until length.toLong()) return -1
            val count = minOf(length - position.toInt(), size)
            System.arraycopy(bytes, position.toInt(), buffer, offset, count)
            return count
        }
        override fun close() {}
    }

    private suspend fun probe(post: SocialPost, source: Source): String {
        val limit = 65536
        val connection = NativeWeb.open(source.url, source.headers + ("Range" to "bytes=0-${limit - 1}")) {
            post.asset(it) == it
        }
        val data = ByteArray(limit)
        var offset = 0
        NativeConnection(connection, currentCoroutineContext()).use {
            connection.inputStream.use { input ->
                while (offset < limit) {
                    val n = input.read(data, offset, limit - offset)
                    if (n <= 0) break
                    offset += n
                }
            }
        }
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(Prefix(data, offset))
            val types = (0 until extractor.trackCount).map {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty().substringBefore('/')
            }.filter { it in setOf("audio", "video") }.distinct().sorted()
            types.joinToString("+").ifBlank { "unknown" }
        } catch (_: IOException) {
            "incomplete"
        } finally {
            extractor.release()
        }
    }

    private fun declaration(item: JSONObject?): String {
        val value = item?.opt("has_audio")
        return if (value is Boolean) value.toString() else "unspecified"
    }

    @Test fun publicMp4TrackTable() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val context = inst.targetContext
        assumeTrue(InstrumentationRegistry.getArguments().getString("socialTracks") == "public")
        assumeTrue(context.unmeteredWifi() && context.app.queue.items.value.none { it.downloading })
        val input = inst.context.assets.open("public_media.json").bufferedReader().use { it.readText() }
        val fixtures = JSONArray(input).items().filter { it.text("name") in setOf("Instagram", "Instagram Reels", "Facebook") }
        assertEquals(3, fixtures.size)
        val output = File(context.cacheDir, "social-tracks.tsv")
        output.writeText("site\titem\tkind\theight\tdeclared_audio\tmodel_audio\tdefault\theader_tracks\n")
        runBlocking(Dispatchers.IO) {
            for (fixture in fixtures) {
                val name = fixture.text("name")
                val url = fixture.text("url")
                val post = checkNotNull(socialPost(url))
                check(post.id in setOf("10154383743583686", "BQ0eAlwhDrw", "Chunk8-jurw"))
                val status = try {
                    withTimeoutOrNull(45_000L) {
                        val html = NativeWeb.text(url, headers = NativeSocial.pageHeaders, allow = post::acceptRedirect)
                        val data = NativeSocial.parse(url, html) ?: return@withTimeoutOrNull "empty"
                        val media = NativeResolver(true, false).normalize(url, data, "native-social", 0)
                            ?: return@withTimeoutOrNull "unusable"
                        val page = SocialPage(post, Jsoup.parse(html, post.url))
                        if (!page.readable()) return@withTimeoutOrNull "closed"
                        val record = page.selected.firstOrNull { row ->
                            listOf("has_audio", "edge_sidecar_to_children", "carousel_media").any { row.has(it) }
                        }
                        val edges = record?.optJSONObject("edge_sidecar_to_children")?.optJSONArray("edges")
                        for (part in media.parts.ifEmpty { listOf(media) }.take(4)) {
                            val position = part.clip.itemIndex.coerceAtLeast(1)
                            val item = record?.optJSONArray("carousel_media")?.optJSONObject(position - 1)
                                ?: edges?.optJSONObject(position - 1)?.optJSONObject("node") ?: record
                            val seen = hashSetOf<String>()
                            for (stream in part.nativeStreams.values.distinctBy { it.source.url }.take(12)) {
                                val kind = if ("-dash-" in stream.id) "dash" else "progressive"
                                val default = part.streams.contains(stream.source)
                                val shape = "$kind-${stream.height}-${stream.audio}-${stream.video}"
                                if (!seen.add(shape) && !default) continue
                                val result = probe(post, stream.source)
                                output.appendText(listOf(name, position, kind, stream.height, declaration(item),
                                    stream.audio, default, result).joinToString("\t") + "\n")
                            }
                        }
                        "ok"
                    } ?: "timeout"
                } catch (_: ProtectedMedia) { "restricted" }
                  catch (e: NativeHttpError) { "http-${e.status}" }
                  catch (_: IOException) { "network" }
                if (status != "ok") output.appendText("$name\t0\t-\t0\t-\t-\t-\t$status\n")
            }
        }
    }
}
