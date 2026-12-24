package org.snapseal.nativeapp

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NativeDashTest {
    private val src = Source("https://cdn.example.org/root/show.mpd", emptyMap(), "dash")
    private val cmd = """<MPD type="static" mediaPresentationDuration="PT9.5S"><Period>
        <AdaptationSet mimeType="video/mp4" codecs="avc1.4D401E">
          <BaseURL>../clips/</BaseURL>
          <SegmentTemplate timescale="1000" duration="4000" startNumber="7"
             initialization="${'$'}RepresentationID${'$'}-init.m4s" media="v${'$'}Number%04d${'$'}.m4s"/>
          <Representation id="v" height="720" width="1280" bandwidth="2400000"/>
        </AdaptationSet>
        <AdaptationSet mimeType="audio/mp4" lang="es" codecs="mp4a.40.2">
          <Representation id="a" bandwidth="128000">
            <SegmentTemplate timescale="100" initialization="a.mp4" media="a${'$'}Time${'$'}.m4s">
              <SegmentTimeline><S t="0" d="400" r="-1"/></SegmentTimeline>
            </SegmentTemplate>
          </Representation>
        </AdaptationSet>
    </Period></MPD>"""

    @Test fun inheritedTemplateTimelineAndFixedDurationResolveTheSamePeriod() {
        val rows = NativeDash.parse(src, cmd)
        val (main, audio) = rows
        assertEquals(4, main.segments.size)
        assertTrue(main.segments.first().init)
        assertEquals("https://cdn.example.org/clips/v-init.m4s", main.segments.first().url)
        assertEquals("https://cdn.example.org/clips/v0009.m4s", main.segments.last().url)
        assertEquals("https://cdn.example.org/root/a800.m4s", audio.segments.last().url)
        val media = Metadata.read(JSONObject().put("formats", JSONArray(rows.map { it.format })), src.url, true)
        val plan = checkNotNull(media.nativePlan(media.formats.first(), true))
        assertTrue(plan.split)
        assertEquals("dash", plan.primary.source.protocol)
        assertEquals("es", media.tracks.first().language)
    }

    @Test fun segmentBaseAndRangeList() {
        val xml = """<MPD><Period><AdaptationSet mimeType="video/mp4">
            <Representation id="one"><BaseURL>one.mp4</BaseURL><SegmentBase indexRange="0-39"/></Representation>
            <Representation id="two"><BaseURL>two.mp4</BaseURL><SegmentList duration="3">
              <Initialization range="0-99"/><SegmentURL mediaRange="100-299"/>
            </SegmentList></Representation></AdaptationSet></Period></MPD>"""
        val (one, two) = NativeDash.parse(src, xml)
        assertEquals("https://cdn.example.org/root/one.mp4", one.format.text("url"))
        assertEquals("https", one.format.text("protocol"))
        assertTrue(one.segments.isEmpty())
        assertEquals("bytes=100-299", two.segments.last().range?.header)
        assertFalse(two.segments.last().init)
    }

    @Test fun encryptedUnboundedExternalAndLocalInputsAreNotDownloaded() {
        assertThrows(ProtectedMedia::class.java) {
            NativeDash.parse(src, cmd.replace("<Period>", "<Period><ContentProtection/>"))
        }
        for (replaced in listOf(
            cmd.replace("static", "dynamic"), cmd.replace("PT9.5S", "unspecified"),
            cmd.replace("r=\"-1\"", "r=\"4000000\""), cmd.replace("d=\"400\"", "d=\"0\""),
            cmd.replace("../clips/", "file:///cache/"), cmd.replace("../clips/", "https://localhost/"),
            cmd.replace("../clips/", "https://x.example.org/a?password=x"),
            "<!DOCTYPE MPD>" + cmd, cmd.replace("</MPD>", "<Period/></MPD>")
        )) assertThrows(java.io.IOException::class.java) { NativeDash.parse(src, replaced) }
    }
}
