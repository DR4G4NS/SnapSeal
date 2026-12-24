package org.snapseal.nativeapp

import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

class NativeDashClockTest {
    private val source = Source("https://media.example.org/dir/index.mpd", emptyMap(), "dash")
    private fun xml(
        fields: String, content: String = "", mpd: String = "", period: String = "", extra: String = "",
        media: String = "frag-@Number@-@Time@.m4s"
    ) = """<MPD $mpd><Period $period>
        <AdaptationSet mimeType="video/mp4" codecs="avc1.4D401E">
         $extra<SegmentTemplate initialization="@RepresentationID@-init.mp4" media="$media" $fields>
           $content</SegmentTemplate>
         <Representation id="v" bandwidth="1600000" height="720"/>
        </AdaptationSet></Period></MPD>""".replace('@', '$')

    private fun parts(body: String) = NativeDash.parse(source, body).single().segments.drop(1)
    private fun names(body: String) = parts(body).map { it.url.substringAfterLast('/') }
    private fun timeline(rows: String) = "<SegmentTimeline>$rows</SegmentTimeline>"
    private fun invalid(body: String) {
        assertThrows(IOException::class.java) { NativeDash.parse(source, body) }
    }

    @Test fun nonzeroPeriodStartUsesOnlyTheRemainingPresentationAndNanosecondsRoundUp() {
        val fields = """duration="2000" startNumber="7" timescale="1000" presentationTimeOffset="100" """
        fun document(end: String) = xml(fields, mpd = """mediaPresentationDuration="$end" """,
            period = """start="PT9.125S" """)
        assertEquals(listOf("frag-7-100.m4s", "frag-8-2100.m4s", "frag-9-4100.m4s"),
            names(document("PT15.125S")))
        val next = parts(document("PT15.125000001S"))
        assertEquals(4, next.size)
        assertEquals(0.000000001, next.last().duration, 1e-13)
        val shorter = xml(fields, mpd = """mediaPresentationDuration="PT30S" """,
            period = """start="PT9.125S" duration="PT4.5S" """)
        assertEquals(listOf(2.0, 2.0, 0.5), parts(shorter).map { it.duration })
        assertEquals(900000L, NativeDash.parse(source, shorter).single().format.getLong("filesize_approx"))
    }

    @Test fun explicitStartAndTrailingPartialSegmentsDoNotShiftTheOriginalNumbers() {
        val rows = timeline("""<S t="0" d="250" r="-1"/><S t="1000" d="500" r="-1"/>""")
        val doc = xml("""timescale="1000" startNumber="7" presentationTimeOffset="600" """, rows,
            period = """duration="PT1.15S" """)
        assertEquals(listOf("frag-9-500.m4s", "frag-10-750.m4s", "frag-11-1000.m4s", "frag-12-1500.m4s"),
            names(doc))
        val durations = parts(doc).map { it.duration }
        assertArrayEquals(doubleArrayOf(.15, .25, .5, .25), durations.toDoubleArray(), .000001)
    }

    @Test fun inclusiveFinalNumberCanCloseAFixedOrOpenEndedTimelineWithoutPeriodDuration() {
        val fixed = xml("""startNumber="0" endNumber="2" duration="3" """)
        assertEquals(listOf("frag-0-0.m4s", "frag-1-3.m4s", "frag-2-6.m4s"), names(fixed))
        val last = """<SupplementalProperty schemeIdUri="urn:mpeg:dash:last-segment-number:2016" value="8"/>"""
        val open = xml("""startNumber="6" """, timeline("""<S t="5" d="2" r="-1"/>"""), extra = last)
        assertEquals(listOf("frag-6-5.m4s", "frag-7-7.m4s", "frag-8-9.m4s"), names(open))
        val shorter = xml("""startNumber="6" duration="2" endNumber="7" """,
            mpd = """mediaPresentationDuration="PT30S" """)
        assertEquals(2, parts(shorter).size)
        invalid(xml("""startNumber="6" duration="2" endNumber="7" """, extra = last))
    }

    @Test fun aChildTemplateInheritsTheTimelineInitializationAndTimescaleOfItsAncestors() {
        val body = """<MPD><Period duration="PT3S">
            <SegmentTemplate timescale="50" initialization="init-@RepresentationID@.m4s">
             <SegmentTimeline><S t="0" d="50" r="-1"/></SegmentTimeline>
            </SegmentTemplate>
            <AdaptationSet mimeType="audio/mp4">
             <SegmentTemplate media="wrong-@Number@" startNumber="19"/>
             <Representation id="a" bandwidth="128000"><SegmentTemplate media="audio-@Number@-@Time@.m4s"/>
             </Representation></AdaptationSet></Period></MPD>""".replace('@', '$')
        assertEquals(listOf("audio-19-0.m4s", "audio-20-50.m4s", "audio-21-100.m4s"), names(body))
        assertEquals("init-a.m4s", NativeDash.parse(source, body).single().segments.first().url.substringAfterLast('/'))
    }

    @Test fun escapedDollarAdjacentPlaceholdersAndIntegerFormatsHaveDistinctMeanings() {
        val doc = xml("""duration="2" startNumber="15" endNumber="16" """,
            media = "@@@RepresentationID@@Number%04X@-@Bandwidth@-@Time%010d@.m4s")
        assertEquals(listOf("\$v000F-1600000-0000000000.m4s", "\$v0010-1600000-0000000002.m4s"), names(doc))
        for (bad in listOf("@Number", "@Unset@", "@Time%098d@", "@Number%0xd@", "constant", "ajax@@")) {
            invalid(xml("""duration="2" endNumber="2" """, media = bad))
        }
        invalid(doc.replace("id=\"v\"", "id=\"../bad\""))
        invalid(doc.replace("bandwidth=\"1600000\"", ""))
    }

    @Test fun rejectsOverlapsAmbiguousRepeatsAndOverflowBeforeGeneratingTheSequence() {
        for (bad in listOf(
            """<S d="3" r="-1"/>""",
            """<S d="3" r="-1"/><S d="3"/>""",
            """<S d="3" r="-1"/><S t="5" d="2"/>""",
            """<S d="3" r="1"/><S t="5" d="2"/>""",
            """<S t="10" d="3"/><S t="10" d="3"/>""",
            """<S d="1" r="-2"/>""", """<S d="0"/>""", """<S t="4"/>""",
            """<S d="1" r="19999"/>""", """<S d="2" r="9223372036854775807"/>""",
            """<S t="9223372036854775807" d="100"/>""",
            """<S d="864000000000000" r="10000"/>""",
            """<S d="1" n="4"/>"""
        )) invalid(xml("""timescale="1000000000" """, timeline(bad)))
        for (bad in listOf(
            """duration="0" endNumber="4" """, """duration="2" startNumber="4" endNumber="3" """,
            """duration="1" endNumber="20000" """, """duration="1" timescale="0" endNumber="1" """,
            """duration="1" timescale="1000000001" endNumber="1" """,
            """duration="1" startNumber="18446744073709551615" """, """duration="2" """
        )) invalid(xml(bad))
    }

    @Test fun invalidPeriodBoundsNeverFallBackToTheOverallDuration() {
        val mpd = """mediaPresentationDuration="PT3S" """
        for (value in listOf("""duration="PT0S" """, """duration="P1M" """, """duration="bad" """,
                """start="PT3S" """, """start="PT2S" duration="PT2S" """, """start="PT-1S" """)) {
            invalid(xml("""duration="1" """, mpd = mpd, period = value))
        }
        for (duration in listOf("PT0S", "P11D", "PT-3S", "PT9223372036854775807S"))
            invalid(xml("""duration="1" """, mpd = """mediaPresentationDuration="$duration" """))
        invalid(xml("""duration="1" """, mpd = mpd).replace("</MPD>", "<Period/></MPD>"))
    }
}
