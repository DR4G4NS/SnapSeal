package org.snapseal.nativeapp

import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NativeDashTextTest {
    private val root = "https://media.example.org/"
    private val source = Source(root + "video.mpd", mapOf("Accept" to "*/*", "Cookie" to "omit"), "dash")

    private fun captions(description: String, embedded: Boolean = false): List<Subtitle> {
        val document = """<MPD mediaPresentationDuration="PT6S"><Period>
            <AdaptationSet mimeType="video/mp4"><Representation id="v" height="240">
                <BaseURL>movie.mp4</BaseURL></Representation></AdaptationSet>
            <AdaptationSet mimeType="text/vtt" lang="es"><Representation id="words">
                $description</Representation></AdaptationSet>
            </Period></MPD>""".replace('@', '$')
        val rows = NativeDash.parse(source, document, embedded).map { it.format }
        val item = Metadata.read(JSONObject().put("formats", JSONArray(rows)), source.url, true)
        return item.captionsFor(item.formats.first()).toList()
    }

    @Test fun preservesPresentationGapsWhenConvertingLocalCueTimes(): Unit = runBlocking {
        val description = """<SegmentTemplate timescale="10" media="cap-@Time@.vtt" presentationTimeOffset="100">
            <SegmentTimeline><S t="100" d="20"/><S t="140" d="20"/></SegmentTimeline></SegmentTemplate>"""
        val track = captions(description).single()
        assertEquals(listOf(0L, 4000L), track.parts.map { it.startMs })
        assertEquals(listOf(2000L, 6000L), track.parts.map { it.endMs })
        assertTrue(captions(description, embedded = true).isEmpty())
        val requested = mutableListOf<String>()
        val result = track.manifestVtt { url, _, headers ->
            requested.add(url)
            assertEquals(mapOf("Accept" to "*/*"), headers)
            "WEBVTT\n\n00:00.125 --> 00:01.250\nFrase ${requested.size}\n"
        }
        assertEquals(listOf(root + "cap-100.vtt", root + "cap-140.vtt"), requested)
        assertEquals("WEBVTT\n\n00:00:00.125 --> 00:00:01.250\nFrase 1\n\n" +
            "00:00:04.125 --> 00:00:05.250\nFrase 2\n\n", result)
    }

    @Test fun mergesGlobalOverlapsAndRejectsNestedManifests(): Unit = runBlocking {
        val track = captions("""<SegmentList duration="3">
            <SegmentURL media="a.vtt"/><SegmentURL media="b.webvtt"/></SegmentList>""").single()
        val result = track.manifestVtt { _, _, _ -> "WEBVTT\n\n00:02.000 --> 00:04.000\nHabla\n" }
        assertEquals("WEBVTT\n\n00:00:02.000 --> 00:00:04.000\nHabla\n\n", result)
        val error = runCatching { track.manifestVtt { _, _, _ -> "#EXTM3U\nnested.vtt" } }.exceptionOrNull()
        assertTrue(error is IOException)
    }

    @Test fun invalidListsDoNotHideTheVideoOrOfferUnsupportedText() {
        for (description in listOf(
            """<SegmentList><SegmentURL media="a.vtt"/></SegmentList>""",
            """<SegmentList duration="6"><SegmentURL media="a.vtt" mediaRange="0-100"/></SegmentList>""",
            """<SegmentTemplate duration="3" media="same.vtt"/>""",
            """<SegmentTemplate duration="3" media="seg-@Number@.m4s"/>""",
            """<SegmentTemplate duration="3" media="file:///seg-@Number@.vtt"/>""",
            """<SegmentTemplate duration="1" timescale="1000" media="seg-@Number@.vtt"/>""",
            """<SegmentTemplate duration="6" initialization="init.vtt" media="a.vtt"/>"""
        )) assertTrue(description, captions(description).isEmpty())
    }
}
