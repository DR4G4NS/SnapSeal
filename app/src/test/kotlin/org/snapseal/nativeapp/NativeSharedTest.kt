package org.snapseal.nativeapp

import org.junit.Assert.*
import org.junit.Test

/** Offline documents in the two 4shared file layouts. */
class NativeSharedTest {
    private val track = "https://www.4shared.com/mp3/Audio123/Public.htm"
    private val video = "https://www.4shared.com/video/Video123/Public.htm"
    private val sample = "https://music.4shared.com/audio/preview.mp3"
    private val full = "https://music.4shared.com/audio/full.mp3"
    private val cover = "https://img.4shared.com/cover/photo.jpg"
    private val player = """<div id="html5Player"><audio src="$full"></audio></div>"""
    private val metadata = """<span id="d1_trackNameLabel">Museum concert</span>
        <img id="d1_smallCoverImg" data-default-bg="$cover">
        <input type="hidden" class="jsD1Duration" value="83250">"""
    private val preview = """<input type="hidden" class="jsD1PreviewUrl" value="$sample">"""
    private fun read(body: String, url: String = track) =
        checkNotNull(NativeEmbed.inspect(url, "<html><body>$body</body></html>")?.direct)

    @Test fun numericValueIsMillisecondsAndNamedPlayerWinsOverForeignAudio() {
        val row = read(metadata + preview + """<audio src="https://media.example.org/other.mp3"></audio>""" + player)
        assertEquals(83, row.getInt("duration"))
        assertEquals("Museum concert", row.text("title"))
        assertEquals(cover, row.text("thumbnail"))
        assertFalse(row.optBoolean("snap_preview"))
        assertEquals(full, row.getJSONArray("formats").items().single().text("url"))
    }

    @Test fun previewRetainsTheCoverButDoesNotBorrowDurationFromTheFullFile() {
        val row = read(metadata + preview)
        assertEquals(cover, row.text("thumbnail"))
        assertEquals(0, row.getInt("duration"))
        assertTrue(row.getBoolean("snap_preview"))
        assertEquals(sample, row.getJSONArray("formats").items().single().text("url"))
        assertEquals("Vista previa · Museum concert", row.text("title"))
    }

    @Test fun renderedClocksAndUnusableNumericFieldsAreHandledSeparately() {
        for ((value, seconds) in mapOf("1:02:03" to 3723, "04:30" to 270, "300" to 300,
                "12:99" to 0, "1:60:02" to 0, "-3" to 0, "999999999" to 0)) {
            val row = read("""<span class="jsD1Duration">$value</span>""" + player)
            assertEquals(value, seconds, row.getInt("duration"))
        }
        for (raw in listOf("500", "604801000", "-12500", "1000.50", "9999999999999999999")) {
            assertEquals(raw, 0, read(metadata.replace("83250", raw) + player).getInt("duration"))
        }
    }

    @Test fun coverOnlyUsesAnImagePublishedByTheService() {
        for (raw in listOf("https://img.4shared.com.example.org/cover.jpg", "https://example.org/x.jpg",
                "https://img.4shared.com/private/cover.jpg", "$cover?token=hidden", "$cover.exe",
                "https://img.4shared.com/x.mp4", "http://img.4shared.com/cover.jpg")) {
            assertEquals(raw, "", read(metadata.replace(cover, raw) + preview).text("thumbnail"))
        }
        assertEquals("https://www.4shared.com/img/cover.webp",
            read(metadata.replace(cover, "/img/cover.webp") + preview).text("thumbnail"))
    }

    @Test fun onlyATerminalVideoSuffixIsTrimmed() {
        val body = """<div class="fileName">Open.avi festival.AVI</div>
            <div id="html5Player"><video><source src="https://media.4shared.com/a/movie.mp4"></video></div>"""
        assertEquals("Open.avi festival", read(body, video).text("title"))
        assertEquals("Museum.avi", read(metadata.replace("Museum concert", "Museum.avi") + player).text("title"))
    }
}
