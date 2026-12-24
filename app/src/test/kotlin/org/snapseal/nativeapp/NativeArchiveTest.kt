package org.snapseal.nativeapp

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** A new file may be added while a download is paused. The saved position must never
 * cause a replacement with another recording. All server documents here are synthetic. */
class NativeArchiveTest {
    private val id = "FlowerDemo"
    private val url = "https://archive.org/details/$id"
    private val article = "https://www.bola.com/video/123456/flowers"
    private val resolver = NativeResolver(false, false)

    private fun file(name: String, original: String = "", height: Int = 720) =
        JSONObject().put("name", name).put("height", height).put("size", "123456")
            .apply { if (original.isNotBlank()) put("original", original) }
    private fun document(vararg files: JSONObject) = JSONObject().put("metadata",
        JSONObject().put("identifier", id).put("title", "Flowers")
            .put("creator", JSONArray().put("Museum").put("Centre")))
        .put("files", JSONArray(files.toList()))
    private fun album(vararg files: JSONObject) = requireNotNull(NativeArchive.read(id, document(*files)))
    private suspend fun media(data: JSONObject, choice: Format? = null, link: String = url): Media? {
        val position = choice?.playlistIndex ?: 0
        val entry = data.archiveSelection(choice?.pageSource.orEmpty(), position) ?: return null
        return resolver.normalize(link, entry, if (link == article) "native-embed" else "native-public", position)
    }
    private fun selected(media: Media): Format {
        val original = media.formats.first { !it.audio && it.label.startsWith("720p") }.forClip(media.clip)
        val task = Transfer("71581251-cf1b-4631-a5ae-4051cdb01234", media.clip.title, media.clip.url, original)
        return Transfer.decode(task.encode()).format
    }

    @Test fun articleAndFrameReadTheSameCheckedMetadataOnlyOnce() = runBlocking {
        for (address in listOf(url, "https://www.archive.org/embed/$id", "https://archive.org/embed/$id?autoplay=1")) {
            val target = checkNotNull(embedTarget(address))
            assertEquals(EmbedService.ARCHIVE, target.service)
            assertEquals(url, target.url)
            val reads = mutableListOf<String>()
            val item = NativeProviders.publicFiles(address) { api, _, headers, accepts ->
                reads += api
                assertEquals(mapOf("Accept" to "application/json"), headers)
                assertTrue(accepts(api))
                assertFalse(accepts(api.replace(id, "different")))
                assertFalse(accepts("https://archive.org/login"))
                assertFalse(accepts("https://unrelated.invalid/metadata/$id"))
                document(file("flower.mp4")).toString()
            }
            assertEquals(listOf("https://archive.org/metadata/$id"), reads)
            assertEquals("Flowers", item?.text("title"))
        }
        for (bad in listOf("https://archive.org/embed/..", "https://archive.org/details/$id/other",
            "https://archive.org/users/sample", "https://archive.org.evil.invalid/embed/$id",
            "https://archive.org:444/details/$id", "$url?access_key=private")) {
            assertNull(bad, NativeProviders.publicFiles(bad) { _, _, _, _ -> error("Unexpected request") })
        }
    }

    @Test fun variantsShareOneSourceWhileAudioAndFolderNamesRemainIntact() = runBlocking {
        val first = file("folder/spring bloom#.mp4").put("length", "1:04.350")
        val smaller = file("folder/bloom-360.mp4", "folder/spring bloom#.mp4", 360)
        val item = checkNotNull(media(album(first, smaller, file("song.flac", height = 0))))
        val video = item.parts.first()
        assertEquals(2, item.parts.size)
        assertEquals("Museum", video.clip.author)
        assertEquals(64, video.clip.seconds)
        assertEquals(setOf(720, 360), video.nativeStreams.values.map { it.height }.toSet())
        val plan = requireNotNull(video.nativePlan(selected(video), false))
        assertEquals("https://archive.org/download/$id/folder/spring%20bloom%23.mp4", plan.primary.source.url)
        assertEquals(123456L, plan.primary.size)
        val song = item.parts.last()
        assertTrue(song.formats.all { it.audio })
        assertTrue(song.nativeStreams.values.single().audio)
        assertNotEquals(video.clip.pageSource, song.clip.pageSource)
    }

    @Test fun anInsertedTrackAndReorderedQualitiesCannotMoveAQueuedVideo() = runBlocking {
        val first = file("first.mp4")
        val second = file("second.mp4")
        val low = file("small.mp4", "second.mp4", 360)
        val before = checkNotNull(media(album(first, second, low)))
        val saved = selected(before.parts[1])
        assertEquals(2, saved.playlistIndex)
        assertTrue(saved.pageSource.matches(Regex("""native-archive-[0-9a-f]{16}""")))
        val refreshed = album(file("inserted.mp4"), first, low, second)
        val current = checkNotNull(media(refreshed))
        assertEquals(listOf(1, 2, 3), current.parts.map { it.clip.itemIndex })
        assertEquals(saved.pageSource, current.parts.last().clip.pageSource)
        assertNull(current.parts[1].nativePlan(saved, false))
        val restored = checkNotNull(media(refreshed, saved))
        assertEquals(2, restored.clip.itemIndex)
        assertEquals(saved.pageSource, restored.clip.pageSource)
        assertEquals("https://archive.org/download/$id/second.mp4",
            restored.nativePlan(saved, false)?.primary?.source?.url)
        assertEquals(3, refreshed.getJSONArray("entries").getJSONObject(2).getInt("playlist_index"))
        assertNull(media(album(first, file("replacement.mp4")), saved))
        assertNull(media(album(first, low), saved)?.nativePlan(saved, false))
    }

    @Test fun shrinkAndExpansionPreservePositionsZeroOneAndTwo() = runBlocking {
        val first = file("first.mp4")
        val second = file("second.mp4")
        val single = album(first)
        val singleChoice = selected(checkNotNull(media(single)))
        assertEquals(0, singleChoice.playlistIndex)
        val multiple = album(second, first)
        val refreshed = checkNotNull(media(multiple, singleChoice))
        assertEquals(0, refreshed.clip.itemIndex)
        assertTrue(checkNotNull(refreshed.nativePlan(singleChoice, false)).primary.source.url.endsWith("/first.mp4"))
        for (child in checkNotNull(media(multiple)).parts) {
            val choice = selected(child)
            val only = if (choice.playlistIndex == 1) album(second) else single
            val remaining = checkNotNull(media(only, choice))
            assertEquals(choice.playlistIndex, remaining.clip.itemIndex)
            assertEquals(child.clip.pageSource, remaining.clip.pageSource)
            assertNotNull(remaining.nativePlan(choice, false))
        }
    }

    @Test fun oneArchivePlayerKeepsTheArticleAsItsAddressAcrossRenewal() = runBlocking {
        val document = checkNotNull(NativeEmbed.inspect(article, """<iframe src="https://archive.org/embed/$id"></iframe>"""))
        suspend fun resolve(body: JSONObject) = checkNotNull(NativeEmbed.resolve(document, false) { _, _ -> body })
        val item = checkNotNull(media(resolve(album(file("one.mp4"), file("two.mp4"))), link = article))
        val choice = selected(item.parts.last())
        val later = resolve(album(file("two.mp4"), file("other.mp4")))
        val selected = checkNotNull(media(later, choice, article))
        assertEquals(article, selected.clip.url)
        assertEquals(2, selected.clip.itemIndex)
        assertTrue(checkNotNull(selected.nativePlan(choice, false)).primary.source.url.endsWith("/two.mp4"))
    }

    @Test fun aMissingOrDuplicatedTargetNeverFallsBackToTheFirstMember() {
        val first = album(file("first.mp4"))
        val key = first.text("id")
        val duplicates = JSONObject().put("entries", JSONArray().put(first).put(first))
        assertNull(duplicates.archiveSelection(key, 1))
        assertNull(first.archiveSelection(key, -1))
        assertNull(first.archiveSelection("native-archive-000", 0))
        assertNull(first.archiveSelection("native-archive-0000000000000000", 1))
        assertSame(first, first.archiveSelection("native-embed", 0))
        first.put("extractor", "NativeWix")
        assertNull(first.archiveSelection(key, 0))
    }

    @Test fun loginCollectionsPrivateOriginalsAndInvalidNamesDoNotExposeDerivatives() {
        val first = file("first.mp4")
        assertNull(NativeArchive.read("Another", document(first)))
        for (field in listOf("access-restricted-item", "is_dark", "no_download", "stream_only")) {
            val locked = document(first)
            locked.getJSONObject("metadata").put(field, "1")
            assertThrows(ProtectedMedia::class.java) { NativeArchive.read(id, locked) }
        }
        val blocked = document(first)
        blocked.getJSONObject("metadata").put("collection", JSONArray().put("video").put("loggedin"))
        assertThrows(ProtectedMedia::class.java) { NativeArchive.read(id, blocked) }
        val restricted = file("restricted.mxf").put("private", true)
        val copy = file("copy.mp4", "restricted.mxf")
        assertThrows(ProtectedMedia::class.java) { NativeArchive.read(id, document(restricted, copy)) }
        val filtered = album(first, restricted, copy, file("bad.mp4").put("virus", "true"),
            file("folder/../outside.mp4"), file("folder//bad.mp4"), file("folder\\bad.mp4"))
        assertEquals(1, filtered.getJSONArray("formats").length())
        assertTrue(filtered.getJSONArray("formats").getJSONObject(0).text("url").endsWith("/first.mp4"))
    }
}
