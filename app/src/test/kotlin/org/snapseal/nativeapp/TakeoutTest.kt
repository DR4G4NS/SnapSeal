package org.snapseal.nativeapp

import java.io.ByteArrayInputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class TakeoutTest {
    private val id = "UC" + "xZ3-5_".repeat(3) + "abcd"
    private val second = "UC" + "N".repeat(22)
    private val link = "https://www.youtube.com/channel/$id"
    private val header = "Channel Id,Channel Url,Channel Title\n"

    @Test fun handlesBomQuotesMultilineAndDuplicateSubscriptions() {
        val csv = "\uFEFF" + header + "$id,$link,\"Audio, \"\"two\"\"\nchannel\"\r\n" +
            "$id,$link,Repeated\n$second,http://youtube.com/channel/$second,Music"
        val data = runBlocking { ByteArrayInputStream(csv.toByteArray()).readTakeout() }
        assertTrue(data.subscriptions)
        assertEquals(1, data.discarded)
        assertEquals(2, data.entries.size)
        assertEquals("Audio, \"two\" channel", data.entries.first().title)
        assertEquals("https://www.youtube.com/channel/$second", data.entries.last().url)
        assertTrue(data.entries.all { it.playlist && isChannelUrl(it.url) })
    }

    @Test fun neverUsesArbitraryUrlsFromTheCsv() {
        val invalid = listOf("https://evil.example/channel/$id", "$link?secret=value",
            "https://www.youtube.com/channel/$second", "$link#token", "content://private", "file:///abc",
            "https://www.youtube.com.example.org/channel/$id", "")
        val csv = header + invalid.joinToString("\n") { "$id,$it,No" } + "\n$id,$link,Yes"
        val data = parseTakeout(csv)
        assertEquals("Yes", data.entries.single().title)
        assertEquals(invalid.size, data.discarded)
    }

    @Test fun localizedHeadersAndPlaylistIdsKeepTheOriginalOrder() {
        val csv = "ID del vídeo;Fecha y hora\nABCDEFGHI12;2026-11-05\nZ_2345678-X;2026-11-06\n" +
            "ABCDEFGHI12;2026-11-05\nhttps://example.org;now"
        val data = parseTakeout(csv)
        assertFalse(data.subscriptions)
        assertEquals(2, data.discarded)
        assertEquals(listOf("ABCDEFGHI12", "Z_2345678-X"), data.entries.map { it.url.substringAfter("v=") })
        assertTrue(data.entries.all { decodeClip(it.encodeClip()).automaticName })
        val local = "ID do canal,URL do canal,Título do canal\n$id,$link,Teste"
        assertEquals("Teste", parseTakeout(local).entries.single().title)
        val public = "Video ID,Playlist Video Creation Timestamp\nABCDEFGHI12,2025-01-01T00:00:00Z"
        assertEquals(1, parseTakeout(public).entries.size)
    }

    @Test fun rejectsOtherExportsAndBrokenRows() {
        for (bad in listOf("title,author\nTest,ABC", "Video ID,Comment\nABCDEFGHI12,hey",
            "Video ID,Time Added\ninvalid,now", header + "$id,$link,\"open", header + "wrong,link,test",
            "\u0000", header, header + "$id,$link,\"name\"other"))
            assertThrows(IllegalStateException::class.java) { parseTakeout(bad) }
        assertThrows(IllegalStateException::class.java) { runBlocking {
            ByteArrayInputStream(ByteArray(4 * 1024 * 1024 + 1)).readTakeout()
        } }
    }

    @Test fun limitsNewRowsWithoutDroppingExistingItems() {
        val current = List(LIST_CAPACITY - 1) { Clip("https://example.org/$it", "old") }
        val latest = listOf(current.first(), Clip(link, "one"), Clip(link, "two"), Clip("https://example.net/extra", "extra"))
        assertEquals("one", takeoutAdditions(current, latest).single().title)
    }
}
