package org.snapseal.nativeapp

import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NativeHtmlTest {
    private val page = "https://example.org/news/demo"
    private val resolver = NativeResolver(true, false)
    private val probe = NativeHtml { source, hint ->
        val audio = hint == "m4a" || source.url.endsWith(".mp3")
        val ext = if (audio) hint.ifBlank { "mp3" } else "mp4"
        NativeProbe(NativeKind(ext, audio), if (audio) 7000 else 9000, "\"file1\"")
    }

    private fun player(id: String, expiry: Long = 2_000_000_000L, levels: List<Int> = listOf(360, 720)) =
        """<video aria-label="Prueba" poster="/images/$id.jpg">
            ${levels.joinToString("") { "<source label='${it}p' src='/$id/$it.mp4?expires=$expiry' type='video/mp4'>" }}
            <track kind="captions" label="Español" srclang="es" src="/$id/es.vtt">
            <track kind="subtitles" srclang="pt_BR" src="/$id/pt.vtt">
        </video>"""

    private suspend fun read(
        body: String, key: String = "", index: Int = 0, checker: NativeHtml = probe
    ) = resolver.declaredPage(page, PageMedia.parse(body, page), key, index, checker)

    @Test fun manualQualityAndSubtitleDriveTheSameNativePlan() = runBlocking {
        val media = checkNotNull(read("<title>Otro título</title>" + player("first")))
        assertEquals("Prueba", media.clip.title)
        assertEquals("https://example.org/images/first.jpg", media.clip.cover)
        assertEquals(listOf(720, 360), media.variants.map { it.height })
        assertEquals(setOf("es", "pt-BR"), media.subtitles.map { it.language }.toSet())
        val caption = media.subtitles.single { it.language == "es" }
        val pick = media.formats.single { it.label.startsWith("720p") }.withOptions(null, caption)!!
        val plan = checkNotNull(media.nativePlan(pick, true))
        assertEquals("https://example.org/first/720.mp4?expires=2000000000", plan.primary.source.url)
        assertEquals("https://example.org/first/es.vtt", plan.captions!!.url)
        assertEquals("\"file1\"", plan.primary.rangeTag)
        assertFalse(plan.primary.declaredLength)
        assertEquals(9000L, plan.estimatedBytes)
        assertNull(media.nativePlan(pick, false))
    }

    @Test fun theSameNameAndQualityCannotMoveAQueuedFileToADifferentPlayer() = runBlocking {
        val a = player("first")
        val b = player("second")
        val combined = checkNotNull(read(a + b))
        assertEquals(listOf(1, 2), combined.parts.map { it.clip.itemIndex })
        val second = combined.parts.last()
        val choice = second.formats.single { it.label.startsWith("360p") }.forClip(second.clip)
        val task = Transfer("818e0ba9-5fb7-4991-a354-942123456789", second.clip.title, page, choice)
        val json = task.encode()
        assertFalse("expires=" in json.toString() || "second" in json.toString())
        val saved = Transfer.decode(json).format
        assertNotEquals(combined.clip.pageSource, saved.pageSource)
        assertEquals(2, saved.playlistIndex)
        assertNull(combined.parts.first().nativePlan(saved, true))
        val renewed = player("second", 2_000_000_101L, listOf(720, 360))
        val fresh = checkNotNull(read(renewed + a, saved.pageSource, saved.playlistIndex))
        val plan = checkNotNull(fresh.nativePlan(saved, true))
        assertEquals("https://example.org/second/360.mp4?expires=2000000101", plan.primary.source.url)
        assertEquals("https://example.org/second/es.vtt", fresh.subtitles.single { it.language == "es" }.url)
        assertNull(read(a, saved.pageSource, saved.playlistIndex))
        assertNull(read(renewed.replace("360.mp4", "wrong.mp4"), saved.pageSource, 2))
        val stripped = task.copy(stage = Stage.DONE).withoutFinishedSource().format
        assertEquals("", stripped.pageSource)
        assertEquals("local", stripped.selector)
    }

    @Test fun audioAndVideoAreSeparateItemsEvenWhenInterleavedInTheDocument() = runBlocking {
        val body = """<audio title="Entrevista"><source type="audio/mp4" src="/track">
            <track srclang="en" src="/unrelated.vtt"></audio>""" + player("demo")
        val media = checkNotNull(read(body))
        val audio = media.parts.first()
        assertTrue(audio.formats.all { it.audio })
        assertTrue(audio.subtitles.isEmpty())
        assertEquals("https://example.org/track", audio.streams.single().url)
        assertEquals("Entrevista · 1", audio.clip.title)
        val movie = checkNotNull(read(body, index = 2))
        assertEquals(media.parts.last().formats, movie.formats)
        assertTrue(movie.nativeStreams.values.none { it.source.url.contains("/track") })
        assertNull(read(body, index = 3))
    }

    @Test fun aTypedManifestWithoutASuffixKeepsItsOwnHeightAndCaptions() = runBlocking {
        val seen = mutableListOf<String>()
        val core = NativeResolver(true, false, manifests = NativeManifests { source ->
            seen.add(source.protocol)
            listOf(JSONObject().put("url", source.url + "/one.m3u8").put("protocol", "m3u8_native")
                .put("format_id", "v1").put("ext", "mp4"))
        })
        val html = """<video><source src="/manifest" type="application/vnd.apple.mpegurl" data-res="480p">
             <track src="/subs.vtt" srclang="en"></video>"""
        val media = core.declaredPage(page, PageMedia.parse(html, page), html = NativeHtml { _, _ ->
            error("No se debe sondear un manifiesto como MP4")
        })!!
        assertEquals(listOf("m3u8_native"), seen)
        val option = media.formats.single { !it.audio }.withOptions(null, media.subtitles.single())!!
        assertTrue(option.label.startsWith("480p"))
        assertTrue(media.nativePlan(option, true)!!.primary.hls)
    }

    @Test fun oneUnavailableQualityDoesNotHideTheOtherValidOptions() = runBlocking {
        val partial = NativeHtml { source, _ ->
            if (source.url.contains("/720.")) throw NativeHttpError(404)
            NativeProbe(NativeKind("mp4", false), 100)
        }
        val media = checkNotNull(read(player("item"), checker = partial))
        assertEquals(listOf(360), media.variants.map { it.height })
        val failed = runCatching { read(player("item"), checker = NativeHtml { _, _ ->
            throw IOException("Offline")
        }) }.exceptionOrNull()
        assertEquals("Offline", failed?.message)
    }

    @Test fun anExplicitRefusalCannotBeReplacedByAnotherRendition() = runBlocking {
        for (status in listOf(401, 403, 429, 451)) {
            val failed = runCatching { read(player("demo"), checker = NativeHtml { source, _ ->
                if (source.url.contains("/720.")) throw NativeHttpError(status)
                NativeProbe(NativeKind("mp4", false), 1200)
            }) }.exceptionOrNull()
            assertEquals(status, (failed as NativeHttpError).status)
        }
        for (flag in listOf("controlslist='nodownload'", "data-private='true'", "data-download-allowed='false'",
            "data-protected='true'", "data-drm='true'", "data-paywall='true'")) {
            val html = player("demo").replace("<video ", "<video $flag ")
            assertThrows(ProtectedMedia::class.java) { PageMedia.parse(html, page) }
        }
    }

    @Test fun playerIdentityCannotBeSuppliedByHiddenOrPrivateElements() = runBlocking {
        val html = """<aside>${player("other")}</aside>
            <video style="display: none" src="/silent.mp4"></video>
            <video inert src="/hidden.mp4"></video>
            <video src="/private/inside.mp4"></video>
            <video src="/track.mp4?signature=sensitive"></video>
            <video src="/file.mp4#other"></video>
            <video src="/media.mp4">
              <track kind="chapters" srclang="en" src="/ch.vtt">
              <track srclang="en" src="/a.vtt?sessionid=secret">
              <track srclang="xx" src="/a.srt">
              <track srclang="xy" src="https://127.0.0.1/en.vtt">
              <track srclang="es" src="/valid.vtt">
              <track srclang="ES" src="/other.vtt">
            </video>"""
        val media = checkNotNull(read(html))
        assertEquals("https://example.org/media.mp4", media.streams.single().url)
        assertTrue(media.parts.isEmpty())
        assertEquals("https://example.org/valid.vtt", media.subtitles.single().url)
    }

    @Test fun twoReadersBoundTheWorkAndNeverProbeTextOrDuplicateSources() = runBlocking {
        val start = CompletableDeferred<Unit>()
        val peak = AtomicInteger()
        val active = AtomicInteger()
        val calls = AtomicInteger()
        val checker = NativeHtml { _, _ ->
            calls.incrementAndGet()
            val count = active.incrementAndGet()
            if (count == 2) start.complete(Unit)
            peak.updateAndGet { maxOf(it, count) }
            withTimeout(5000) { start.await() }
            delay(8)
            active.decrementAndGet()
            NativeProbe(NativeKind("mp4", false), 101)
        }
        val samples = listOf(240, 360, 360, 720, 1080, 2160)
        val media = checkNotNull(read(player("only", levels = samples), checker = checker))
        assertEquals(5, calls.get())
        assertEquals(2, peak.get())
        assertEquals(5, media.nativeStreams.size)
    }
}
