package org.snapseal.nativeapp

import java.util.UUID
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LibraryLinksTest {
    private val tree = "content://com.android.externalstorage.documents/tree/primary%3ADownload%2FCanci%C3%B3n"
    private val content = "$tree/document/primary%3ADownload%2FCanci%C3%B3n%2F01%20Archivo.m4a"
    private val secret = "fixture-private-value"
    private val origin = "https://example.invalid/private?token=$secret"

    private fun source() = Transfer(
        UUID.randomUUID().toString(), "Música · 1", origin,
        Format(secret, secret, true, playlistIndex = 72, pageSource = secret, audioLanguage = secret,
            selectedAudio = secret, conversion = secret, subtitle = secret),
        stage = Stage.DONE, error = origin, uri = content, size = 4_291_234_920L, extension = "m4a",
        destination = origin, automaticName = true, unread = true, previewCover = origin
    )

    @Test fun onlySixLocalFieldsCanReachStorageOrReturnFromAnOlderRecord() {
        val item = source()
        val expected = Transfer(item.id, item.title, "", Format("M4A", "local", true),
            stage = Stage.DONE, progress = 100, uri = content, size = item.size, extension = "m4a")
        assertEquals(expected, item.asLocalLink())
        val legacy = item.encode()
        assertTrue(legacy.toString().contains(secret))
        assertEquals(expected, readLocalLink(legacy))
        val encoded = expected.encodeLocalLink()
        assertEquals(setOf("id", "name", "size", "ext", "audio", "uri"), encoded.keys().asSequence().toSet())
        assertFalse(encoded.toString().contains(secret))
        assertEquals(expected, readLocalLink(JSONObject(encoded.toString())))
    }

    @Test fun localOutputsGetANewCleanRecordEvenIfTheyCameFromAVaultOrAWebPage() {
        val item = source().copy(privateDownload = true, sealedInput = secret, title = origin)
        val id = UUID.randomUUID().toString()
        val created = item.localRecord(id, 24, content, "wav", tree)
        assertEquals(Transfer(id, "Archivo local", "", Format("WAV", "local", true), stage = Stage.DONE,
            progress = 100, uri = content, size = 24, extension = "wav", destination = tree), created)
        assertFalse(created.encode().toString().contains(secret))
        assertEquals("", item.localRecord(id, 24).destination)
        assertEquals("", item.localRecord(id, 24, extension = origin).extension)
    }

    @Test fun noPendingPrivateEncryptedOrRemoteReferencesSurviveMigration() {
        val row = source()
        val invalid = Stage.entries.filter { it != Stage.DONE }.map { row.copy(stage = it) } +
            listOf(row.copy(privateDownload = true), row.copy(sealedInput = secret)) +
            listOf(origin, "file:///data/0/test", "content://", "content:///relative",
                "content://user:password@documents/file", "content://user%40docs/file",
                "content://documents:123/path", "$content?token=$secret", "$content#$secret",
                "content://docs/document/https%3A%2F%2Fexample.invalid%2Ftest",
                "content://docs/document/https%253A%252F%252Fexample.invalid%252Ftest",
                "content://docs/document/line%00break"
            ).map { row.copy(uri = it) }
        for (bad in invalid) {
            assertNull(bad.uri, bad.asLocalLink())
            assertNull(bad.uri, readLocalLink(bad.encode()))
        }
        assertTrue(localDocumentUri(tree, tree = true))
        assertTrue(localDocumentUri(content))
        assertFalse(localDocumentUri(content, tree = true))
        assertFalse(localDocumentUri("content://docs/tree/", tree = true))
        assertFalse(localDocumentUri("content://docs/document/not-a-tree", tree = true))
    }

    @Test fun aProviderReturningAUrlAsTheDisplayNameCannotSmuggleItIntoTheLibrary() {
        val item = source().copy(title = origin, extension = origin, size = -1L)
        val safe = checkNotNull(item.asLocalLink())
        assertEquals("Archivo local", safe.title)
        assertEquals("", safe.extension)
        assertEquals(0L, safe.size)
        assertFalse(safe.encodeLocalLink().toString().contains(secret))
        assertEquals("01 ¿Dónde estás? · 2020", "01 ¿Dónde estás? · 2020".localDisplayName())
    }
}
