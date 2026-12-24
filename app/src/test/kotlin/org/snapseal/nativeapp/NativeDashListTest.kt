package org.snapseal.nativeapp

import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

class NativeDashListTest {
    private val source = Source("https://cdn.example.org/root/film.mpd", emptyMap(), "dash")
    private val combined = """<MPD><Period>
        <SegmentList timescale="1000" duration="1300">
          <Initialization range="0-99"/>
          <SegmentURL mediaRange="100-399"/><SegmentURL mediaRange="400-799"/>
        </SegmentList>
        <AdaptationSet mimeType="audio/mp4">
          <SegmentList duration="1250"/>
          <Representation id="one"><BaseURL>audio.m4a</BaseURL></Representation>
          <Representation id="two"><BaseURL>other.m4a</BaseURL><SegmentList duration="2500">
            <SegmentURL mediaRange="100-999"/>
          </SegmentList></Representation>
        </AdaptationSet>
      </Period></MPD>"""
    private fun manifest(body: String) = """<MPD><Period><AdaptationSet mimeType="video/mp4">
        <Representation id="v">$body</Representation></AdaptationSet></Period></MPD>"""
    private fun parse(body: String) = NativeDash.parse(source, body)
    private fun invalid(body: String) = assertThrows(IOException::class.java) { parse(body) }

    @Test fun inheritedInitializationAndWholeChildListReplacementHaveExactByteCounts() {
        val (a, b) = parse(combined)
        assertEquals(listOf("bytes=0-99", "bytes=100-399", "bytes=400-799"), a.segments.map { it.range?.header })
        assertEquals(listOf(0.0, 1.25, 1.25), a.segments.map { it.duration })
        assertEquals(800, a.format.optInt("filesize"))
        assertEquals(listOf("bytes=0-99", "bytes=100-999"), b.segments.map { it.range?.header })
        assertEquals(listOf(0.0, 2.5), b.segments.map { it.duration })
        assertEquals(1000L, b.format.optLong("filesize"))
        assertTrue(b.segments.all { it.url == "https://cdn.example.org/root/other.m4a" })
    }

    @Test fun timelineAndPresentationOffsetAreAppliedToMatchingListEntries() {
        val document = manifest("""<SegmentList timescale="4" presentationTimeOffset="3">
            <Initialization sourceURL="init.mp4"/>
            <SegmentTimeline><S t="0" d="3"/><S d="4" r="-1"/></SegmentTimeline>
            <SegmentURL media="preroll.m4s"/><SegmentURL media="one.m4s"/><SegmentURL media="two.m4s"/>
          </SegmentList>""")
        val segments = parse(document).single().segments
        assertEquals(listOf("init.mp4", "one.m4s", "two.m4s"), segments.map { it.url.substringAfterLast('/') })
        assertEquals(listOf(0.0, 1.0, 1.0), segments.map { it.duration })
        invalid(document.replace("""r="-1"""", """r="0""""))
        invalid(document.replace("""r="-1"""", """r="2""""))
        invalid(document.replace("""timescale="4"""", """endNumber="1" timescale="4""""))
    }

    @Test fun aRangeRequiresAFiniteResourceAndNeverOverlapsAnotherSliceOfThatResource() {
        for (range in listOf("", "100-", "-299", "20-40", "99-399", "400-399", "100-399-499",
                "+100-399", "100-536871012", "9223372036854775807-9223372036854775807",
                "9223372036854775800-9223372036854775808")) {
            invalid(combined.replace("100-399", range))
        }
        invalid(combined.replace("400-799", "399-799"))
        invalid(combined.replace(" range=\"0-99\"", ""))
        invalid(combined.replace(" mediaRange=\"100-399\"", ""))
        invalid(combined.replace("<BaseURL>audio.m4a</BaseURL>", ""))
        invalid(combined.replace("audio.m4a", "directory/"))
        invalid(combined.replace("<Initialization range=\"0-99\"/>", ""))
        invalid(combined.replace("<Initialization", "<Initialization sourceURL=\"x\"/><Initialization"))
        invalid(combined.replace("mediaRange=\"100-399\"", "media=\"audio.m4a\""))
        invalid(manifest("""<SegmentList><Initialization sourceURL="a"/><SegmentURL media="b"/>
            <SegmentURL media="c"/><SegmentURL media="b"/></SegmentList>"""))
    }

    @Test fun queryOnlyReferencesDoNotChangeTheResourceAndDirectoryBasesDoNotLeakAQuery() {
        val doc = manifest("""<BaseURL>../parts/clip.mp4?edition=a&amp;rev=2</BaseURL>
            <SegmentList><Initialization sourceURL="?part=0"/>
             <SegmentURL media="?part=1&amp;lang=es"/><SegmentURL media="end.m4s"/>
            </SegmentList>""")
        val parts = parse(doc).single().segments
        assertEquals(listOf("clip.mp4?part=0", "clip.mp4?part=1&lang=es", "end.m4s"),
            parts.map { it.url.removePrefix("https://cdn.example.org/parts/") })
        val child = manifest("<BaseURL>track.mp4</BaseURL>")
            .replace("<MPD>", "<MPD><BaseURL>https://other.example.org/r/</BaseURL>")
            .replace("<Period>", "<Period><BaseURL>movie/</BaseURL>")
            .replace("<Representation", "<BaseURL>video/</BaseURL><Representation")
        assertEquals("https://other.example.org/r/movie/video/track.mp4", parse(child).single().format.text("url"))
        for (value in listOf("file:///private", "http://cdn.example.org/media", "https://localhost/video",
            "https://cdn.example.org/track?access_token=test", "https://user@cdn.example.org/",
            "video.mp4#part", "folder/%2e%2e/song", "a%0Ab", "")) invalid(child.replace("track.mp4", value))
        invalid(child.replace("track.mp4", "track.mp4</BaseURL><BaseURL>https://127.0.0.1/video.mp4"))
        invalid(child.replace("<Period>", """<Period xml:base="https://other.example.org/">"""))
    }

    @Test fun unambiguousRepresentationSelectorsKeepTheirExistingGroupIndexes() {
        val a = """<Representation id="x"><BaseURL>a.mp4</BaseURL></Representation>"""
        val b = """<Representation id="x"><BaseURL>b.mp4</BaseURL></Representation>"""
        fun doc(inside: String) = """<MPD><Period><AdaptationSet mimeType="text/plain"/>
            <AdaptationSet mimeType="video/mp4">$inside</AdaptationSet>
            <AdaptationSet mimeType="audio/mp4">$b</AdaptationSet></Period></MPD>"""
        assertEquals(listOf("dash-1-x", "dash-2-x"), parse(doc(a)).map { it.format.text("format_id") })
        invalid(doc(a + b))
        invalid(doc((a + b).replace("id=\"x\"", "id=\"invalid/name\"")))
        invalid(doc(a.replace("id=\"x\"", "id=\"1\"") + b.replace("id=\"x\"", "")))
        val many = (1..81).joinToString("") { a.replace("id=\"x\"", "id=\"$it\"") }
        invalid(doc(many))
    }

    @Test fun rejectsAmbiguousSegmentSchemesAndProtectedOrRemoteInputs() {
        invalid(combined.replace("<SegmentList duration=", "<SegmentBase/><SegmentList duration="))
        invalid(combined.replace("<SegmentList duration=", "<SegmentList/><SegmentList duration="))
        invalid(combined.replace("<Period>", """<Period xlink:href="https://cdn.example.org/period.xml">"""))
        invalid("<!doctype MPD>" + combined)
        invalid(combined + "<MPD/>")
        for (declaration in listOf("<m:ContentProtection/>", "<cenc:pssh/>", "<SegmentEncryption/>",
            """<Marker p:default_KID="dummy"/>""", """<Marker codecs="enca"/>""", """<Marker encrypted="true"/>""")) {
            assertThrows(ProtectedMedia::class.java) { parse(combined.replace("<Period>", "<Period>$declaration")) }
        }
    }

    @Test fun aPrefixedMpdCanDescribeStaticInitializationRangesAndSeparateSegments() {
        val prefixed = """<d:MPD xmlns:d="urn:mpeg:dash:schema:mpd:2011"><d:Period>
            <d:AdaptationSet mimeType="video/mp4"><d:Representation id="v">
            <d:SegmentTemplate duration="1" endNumber="2" media="part-@Number@.m4s">
            <d:Initialization sourceURL="header.mp4" range="10-119"/></d:SegmentTemplate>
            </d:Representation></d:AdaptationSet></d:Period></d:MPD>""".replace('@', '$')
        val track = parse(prefixed).single()
        assertEquals("bytes=10-119", track.segments.first().range?.header)
        assertEquals(listOf("header.mp4", "part-1.m4s", "part-2.m4s"),
            track.segments.map { it.url.substringAfterLast('/') })
        assertFalse(track.format.has("filesize"))
    }

    @Test fun byteBudgetsIncludeTheInitializationAndNeverWrapAtTheUpperOffset() {
        val rows = (1..128).joinToString("") {
            """<SegmentURL media="$it.m4s" mediaRange="0-536870911"/>"""
        }
        assertThrows(NativeLimit::class.java) {
            parse(manifest("""<SegmentList><Initialization sourceURL="init.mp4" range="0-1"/>$rows</SegmentList>"""))
        }
        val last = "9223372036854775806"
        val valid = manifest("""<SegmentList><Initialization sourceURL="init.mp4"/>
            <SegmentURL media="data.mp4" mediaRange="$last-$last"/></SegmentList>""")
        assertEquals("bytes=$last-$last", parse(valid).single().segments.last().range?.header)
        invalid(valid.replace("data.mp4", "archive.webm"))
        assertTrue(parse(manifest("<BaseURL>archive.mkv</BaseURL>")).isEmpty())
    }

    @Test fun equivalentHostsCannotRepeatAWholeResourceOrOverlapByteRanges() {
        val list = """<SegmentList><Initialization sourceURL="https://CDN.example.org/movie.mp4" range="0-89"/>
            <SegmentURL media="https://cdn.example.org/movie.mp4" mediaRange="89-120"/></SegmentList>"""
        invalid(manifest(list))
        invalid(manifest(list.replace("range=\"0-89\"", "")))
        invalid(manifest(list.replace("mediaRange=\"89-120\"", "")))
    }
}
