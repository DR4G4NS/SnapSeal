package org.snapseal.nativeapp

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerMemoryTest {
    private fun track(id: Int) = PlayEntry(
        clip = Clip("https://music.youtube.com/watch?v=art$id", "Canción $id", "Autor",
            "https://cdn.example.org/image.jpg?signature=PRIVATE", 220,
            "https://youtube.com/@private-author", description = "PRIVATE"),
        music = true
    )

    @Test fun queueRoundTripPreservesOrderIndexPositionAndPublicPostIndexOnly() {
        val active = PlayEntry(clip = track(5).clip!!.copy(itemIndex = 3), music = true)
        val original = listOf(track(2), active, track(1))
        val snapshot = checkNotNull(SavedMusic.capture(original, active, 17))
        val raw = snapshot.encode()
        assertFalse(raw.contains("PRIVATE"))
        assertFalse(raw.contains("image.jpg"))
        assertFalse(raw.contains("private-author"))
        assertFalse(raw.contains("Autor"))
        val decoded = checkNotNull(SavedMusic.decode(raw, 56_300L, 17))
        assertEquals(original.map { it.clip!!.identity }, decoded.clips.map { it.identity })
        assertEquals(1, decoded.selected)
        assertEquals(3, decoded.entry.clip?.itemIndex)
        assertEquals(56_300L, decoded.positionMs)
        assertEquals(17L, decoded.generation)
        assertEquals("Canción 5", decoded.entry.title)
        assertTrue(decoded.entry.music)
    }

    @Test fun noLiveStreamOrMovingWindowPositionIsEverRemembered() {
        val explicit = PlayEntry(clip = track(1).clip!!.copy(live = true), music = true)
        val detected = track(2)
        detected.markLive()
        assertTrue(detected.displayClip()?.live == true)
        assertTrue(detected.displayClip(Clip("https://example.org/a", "Resuelto"))?.live == true)
        val track = track(3)
        val queue = listOf(explicit, detected, track)
        assertNull(SavedMusic.capture(queue, explicit, 4))
        assertNull(SavedMusic.capture(queue, detected, 4))
        val listed = checkNotNull(SavedMusic.capture(queue, track, 4))
        assertEquals(listOf(track.clip?.identity), listed.clips.map { it.identity })
        assertEquals(0, listed.selected)
    }

    @Test fun privateLocalShortAndTemporaryUrlsAreNeverRemembered() {
        val active = track(10)
        val excluded = listOf(
            PlayEntry(clip = track(9).clip, recordHistory = false, music = true),
            PlayEntry(clip = track(2).clip, short = true, music = true),
            PlayEntry(clip = Clip("content://vault/private-music", "Privado"), music = true),
            PlayEntry(clip = Clip("file:///test.mp3", "Privado"), music = true),
            PlayEntry(clip = Clip("https://cdn.example.org/song.mp3", "MP3"), music = true),
            PlayEntry(clip = Clip("https://example.org/play?token=123", "Temporal"), music = true),
            PlayEntry(clip = Clip("https://example.org/item?sig=abc", "Firmado"), music = true),
            PlayEntry(clip = Clip("https://example.org/login", "Acceso"), music = true),
            PlayEntry(clip = Clip("https://example.org/list", "Lista", playlist = true), music = true),
            PlayEntry(clip = Clip("https://127.0.0.1/file", "Local"), music = true)
        )
        val entries = excluded + active
        val saved = checkNotNull(SavedMusic.capture(entries, active, 4))
        assertEquals(1, saved.clips.size)
        assertEquals(0, saved.selected)
        for (other in excluded) assertNull(SavedMusic.capture(entries, other, 4))
    }

    @Test fun restoredRowsAreRevalidatedAndCorruptOrExpiredAddressesAreRejected() {
        val active = track(1)
        val raw = checkNotNull(SavedMusic.capture(listOf(active), active, 4)).encode()
        assertNull(SavedMusic.decode(raw.replace("?v=", "?expires="), 0L, 4))
        assertNull(SavedMusic.decode(raw.replace("https:", "http:"), 0L, 4))
        assertNull(SavedMusic.decode(JSONObject(raw).put("selected", 4).toString(), 0L, 4))
        assertNull(SavedMusic.decode(JSONObject(raw).put("version", 5).toString(), 0L, 4))
        assertNull(SavedMusic.decode("invalid", 0L, 4))
        assertEquals(0L, SavedMusic.decode(raw, 219_000, 4)?.positionMs)
        assertEquals(0L, SavedMusic.decode(raw, -100, 4)?.positionMs)
    }

    @Test fun aSensitiveFragmentAndAUrlInTheDisplayTitleAreBothRedacted() {
        val active = PlayEntry(clip = Clip("https://example.org/art#token=PRIVATE",
            "https://example.org/art?credential=PRIVATE"), music = true)
        val saved = checkNotNull(SavedMusic.capture(listOf(active), active, 1))
        assertFalse(saved.encode().contains("PRIVATE"))
        assertEquals("https://example.org/art", saved.entry.clip?.url)
        assertEquals("example.org", saved.entry.title)
    }

    @Test fun adultDomainsRemainPrivateEvenIfOpenedOutsideTheDirectory() {
        for (url in NativeMature.homes.values) {
            val item = Clip(url + "test", "Privado", author = "Autor", itemIndex = 2)
            val entry = PlayEntry(clip = item, music = true)
            assertFalse(entry.recordHistory)
            assertNull(entry.publicPage())
            assertNull(entry.listItem(item))
            assertNull(PlayEntry(clip = item).positionKey())
            assertNull(SavedMusic.capture(listOf(entry), entry, 3))
            assertEquals("SnapSeal" to null, entry.sessionLabel())
            assertNull(item.watchedClip())
        }
    }

    @Test fun historyKeepsOnlySafePageMetadataAndStripsTemporaryAssets() {
        val base = "https://example.org/post"
        val clip = Clip("$base#section", "Vídeo", "https://private.example.org?token=HIDDEN",
            "https://example.org/thumb?Signature=HIDDEN", 10, "https://example.org/private/channel",
            33L, "HIDDEN", "20260305", itemIndex = 2, avatar = "HIDDEN", pageSource = "spotlight-HIDDEN")
        val safe = checkNotNull(clip.watchedClip())
        assertEquals(Clip(base, "Vídeo", seconds = 10, views = 33, published = "20260305", itemIndex = 2), safe)
        assertFalse(safe.encodeClip().toString().contains("HIDDEN"))
        assertEquals("example.org", clip.copy(title = "$base?cookie=HIDDEN").watchedClip()?.title)
        assertEquals(safe, safe.watchedClip())
        val invalid = listOf("content://media/external/video/media/2", "$base?token=HIDDEN", "$base?expires=0",
            "$base/master.m3u8", "$base/file.mp4", "$base/song.mp3", "$base/audio.mpd", "$base/settings")
        for (url in invalid) assertNull(url, clip.copy(url = url).watchedClip())
    }

    @Test fun restoringAnOlderQueueRevalidatesAdultAndDirectFileLinks() {
        val active = track(0)
        val base = checkNotNull(SavedMusic.capture(listOf(active), active, 1)).encode()
        for (url in NativeMature.homes.values + "https://example.org/song.mp3") {
            val unsafe = JSONObject(base)
            unsafe.getJSONArray("clips").getJSONObject(0).put("url", url)
            assertNull(SavedMusic.decode(unsafe.toString(), 0L, 1))
        }
    }

    @Test fun aLongQueueRetainsTheSelectedSongWithinTheBoundedWindow() {
        val queue = List(1002, ::track)
        for (index in listOf(0, 320, 500, 1001)) {
            val snapshot = checkNotNull(SavedMusic.capture(queue, queue[index], 1))
            assertEquals(250, snapshot.clips.size)
            assertEquals(index.toString(), snapshot.entry.title.substringAfter(' '))
        }
    }
}
