package org.snapseal.nativeapp

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NativeYouTubeAudioTest {
    private val id = NativeYouTubeDocumentSamples.ID
    private val page = NativeYouTubeDocumentSamples.WATCH
    private val visual get() = JSONObject().put("itag", 137).put("mimeType", "video/mp4")
        .put("height", 1080).put("url", "https://media.googlevideo.com/image.mp4")

    private fun sound(code: String, primary: String, rate: Long = 128_000) = JSONObject()
        .put("itag", 140).put("mimeType", """audio/mp4; codecs="mp4a.40.2"""")
        .put("audioChannels", 2).put("audioSampleRate", 48_000)
        .put("averageBitrate", rate).put("contentLength", "101000")
        .put("audioTrack", JSONObject().put("languageCode", code).put("audioIsDefault", primary == code))
        .put("url", "https://media.googlevideo.com/sound/$code.m4a")

    private fun player(vararg tracks: JSONObject): String {
        val items = JSONArray()
        tracks.forEach { items.put(it) }
        return """<script>var ytInitialPlayerResponse={
            "videoDetails":{"videoId":"$id","lengthSeconds":"8","title":"Sample"},
            "playabilityStatus":{"status":"OK"},
            "streamingData":{"adaptiveFormats":$items}
        };</script>"""
    }

    private suspend fun media(primary: String, other: String, rate: Long = 128_140): Media {
        val html = player(visual, sound(other, primary, rate), sound(primary, primary, 127_920))
        val data = checkNotNull(NativeYouTube.inspect(page, html))
        return checkNotNull(NativeResolver(true, false).normalize(page, data, "native-youtube", 0))
    }

    @Test fun defaultTrackWinsOverHigherBitrateAndEveryLanguageRemainsSelectable() = runBlocking {
        val media = media("en", "es")
        assertEquals(listOf("en", "es"), media.tracks.map { it.language })
        val default = media.tracks.single { it.language == "en" }
        val alternate = media.tracks.single { it.language == "es" }
        assertEquals("140", default.id)
        assertEquals("140-es", alternate.id)
        val video = media.formats.single { !it.audio }
        val sound = media.formats.single { it.audio && !it.mp3 }
        assertEquals("137+140", video.selector)
        assertEquals("140", sound.selector)
        assertEquals(default.source, media.nativePlan(sound, true)?.primary?.source)
        assertEquals(default.source, media.nativePlan(video, true)?.second?.source)
        val dubbed = checkNotNull(sound.withOptions(alternate, null))
        assertEquals("140-es", dubbed.selector)
        assertEquals("es", dubbed.audioLanguage)
        assertEquals(0L, dubbed.bytes)
        assertEquals(alternate.source, media.nativePlan(dubbed, true)?.primary?.source)
        val selected = checkNotNull(video.withOptions(alternate, null))
        assertEquals(alternate.source, media.nativePlan(selected, true)?.second?.source)
    }

    @Test fun anExplicitDubSurvivesDefaultChangesButCannotBecomeAnotherLanguage() = runBlocking {
        val old = media("en", "es")
        val song = old.formats.single { it.audio && !it.mp3 }
        val choice = checkNotNull(song.withOptions(old.tracks.single { it.language == "es" }, null))
        val task = Transfer(java.util.UUID.randomUUID().toString(), "Sample", page, choice)
        val restored = Transfer.decode(task.encode()).format
        val changed = media("es", "en")
        val target = checkNotNull(changed.nativePlan(restored, true))
        assertEquals("https://media.googlevideo.com/sound/es.m4a", target.primary.source.url)
        assertNull(media("en", "de").nativePlan(restored, true))
        assertNull(media("en", "de").nativePlan(restored.copy(selectedAudio = "140-de"), true))
        assertEquals("140", old.nativePlan(song, true)?.primary?.id)
    }

    @Test fun aDistinctBitrateIsItsOwnChoiceAndCannotBeRenamedAsAnother() = runBlocking {
        val data = media("en", "pt-BR", 192_000)
        val main = data.formats.single { it.audio && !it.mp3 }
        assertEquals("M4A · 128 kbps", main.label)
        val other = data.tracks.single { it.language == "pt-BR" }
        assertNull(main.withOptions(other, null))
        val separate = data.additional.single { it.label == "M4A · 192 kbps" }
        assertEquals(other.id, separate.selector)
        assertEquals(other.source, data.nativePlan(separate, true)?.primary?.source)
    }

    @Test fun theEstimateUsesTheSameTrackClockAndIsNeverADeclaredLength() {
        val audio = sound("fr", "fr").put("contentLength", Long.MAX_VALUE).put("approxDurationMs", "8250")
        val bytes = mutableListOf<Long>()
        val data = checkNotNull(NativeYouTube.parseDocument(
            checkNotNull(NativeYouTube.page(page)), player(audio).reader(), false, NativeYouTube.Purpose.PLAYBACK
        ) { bytes.add(it.audioBytes) })
        val media = Metadata.read(data, page, true)
        val track = media.nativeStreams.getValue("140")
        assertFalse(track.declaredLength)
        assertEquals(132000L, track.size)
        assertEquals(track.size, bytes.single())
        val nominal = sound("fr", "fr").put("contentLength", "bad").put("bitrate", 96_000)
        nominal.remove("averageBitrate")
        val descriptor = checkNotNull(NativeYouTube.inspect(page, player(nominal)))
        val raw = descriptor.getJSONArray("formats").items().single()
        assertEquals(96000L, raw.optLong("filesize_approx"))
        assertFalse(raw.has("filesize"))
    }
}
