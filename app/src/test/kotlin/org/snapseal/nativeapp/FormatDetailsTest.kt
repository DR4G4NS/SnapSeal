package org.snapseal.nativeapp

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class FormatDetailsTest {
    private val page = "https://example.org/one"
    private val metadata = """{"duration": 91, "formats":[
        {"format_id":"v","width":1920,"height":1080,"ext":"mp4","vcodec":"avc1.64002a","acodec":"none",
            "filesize":1000000,"fps":59.94,"url":"https://example.org/v.mp4"},
        {"format_id":"a","ext":"m4a","vcodec":"none","acodec":"mp4a.40.2","filesize_approx":200000,
            "abr":128,"asr":44100,"audio_channels":2,"url":"https://example.org/a.m4a"}
    ]}"""

    @Test fun muxedChoicesDescribeBothCodecsAndApproximateSizes() {
        val item = Metadata.read(JSONObject(metadata), page, true)
        val video = item.formats.first()
        val note = item.details.getValue(video.label)
        assertEquals("FHD", note.badge)
        assertEquals("1920×1080 · 60 fps · H.264 · AAC", note.info)
        assertEquals("≈ 1.1 MB", note.sizeText(video.bytes))
        val audio = item.formats.first { it.audio }
        assertEquals("AAC · 44100 Hz · 2 ch", item.details.getValue(audio.label).info)
        val mp3 = item.formats.first { it.mp3 }
        assertTrue(item.details.getValue(mp3.label).estimated)
        assertEquals("", item.details.getValue(mp3.label).sizeText(0))
    }

    @Test fun sizeDoesNotFollowATrackReplacement() {
        val item = Metadata.read(JSONObject(metadata.replace("filesize_approx","filesize")), page, true)
        val video = item.formats.first()
        assertFalse(item.details.getValue(video.label).estimated)
        val track = AudioTrack("es", "Español", Source(page, emptyMap(), "https"), "es", "M4A")
        assertEquals(0L, video.withOptions(track, null)!!.bytes)
        assertEquals(video.bytes, video.withOptions(track.copy(id = "a"), null)!!.bytes)
    }

    @Test fun verticalAndUnknownDetailsDoNotClaimHdrOrAnUnsupportedQuality() {
        val info = JSONObject("""{"height":2160,"width":1080,"fps":0,"vcodec":"unknown",
            "acodec":"none","dynamic_range":"SDR","filesize":8400}""")
        val choice = Format("Original", "v", false, 8400)
        val details = formatDetails(choice, mapOf("v" to info))
        assertEquals("FHD", details.badge)
        assertEquals("1080×2160", details.info)
        assertEquals("9 KB", details.sizeText(choice.bytes))
        assertEquals(FormatDetails(), formatDetails(choice, emptyMap()))
    }
}
