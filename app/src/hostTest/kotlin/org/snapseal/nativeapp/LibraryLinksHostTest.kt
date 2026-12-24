package org.snapseal.nativeapp

import android.content.Context
import androidx.core.content.edit
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** All preferences and queue records are isolated in Robolectric.
 * No Android provider or persisted grant is needed to validate migration. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "es-w360dp-h792dp-port-night-xxhdpi")
class LibraryLinksHostTest {
    private val tree = "content://example.invalid/tree/primary%3Afixture"
    private val secret = "transient-source-marker"
    private val address = "https://example.invalid/private?token=$secret"
    private fun linked(name: String) = Transfer(
        UUID.randomUUID().toString(), name, address,
        Format(secret, secret, true, playlistIndex = 3, selectedAudio = secret, pageSource = secret),
        uri = "$tree/document/primary%3Afixture%2Fmedia.mp3", stage = Stage.DONE,
        extension = "mp3", size = 1024, destination = tree
    )

    @Test fun staleReferencesArePurgedEvenBeforeVisitingTheLibrary() = testScreen {
        val storage = getSharedPreferences("library-links", Context.MODE_PRIVATE)
        val item = linked("Archivo")
        val paused = item.copy(stage = Stage.PAUSED)
        val links = JSONArray().put(item.encode()).put(item.encode())
            .put(paused.encode()).put(item.copy(uri = address).encode()).put("broken")
            .put(item.copy(uri = "$tree?token=$secret").encode())
        val folders = JSONArray().put(JSONObject().put("uri", tree).put("name", "Audios").put("url", address))
            .put(JSONObject().put("uri", address).put("name", secret))
        storage.edit { putString("linked", links.toString()); putString("trees", folders.toString()) }
        val files = LibraryFiles(this)
        files.scrubLocalLinks()
        assertEquals(listOf(item.asLocalLink()), files.linked)
        assertEquals(listOf(LocalFolder(tree, "Audios")), files.folders)
        for (key in listOf("linked", "trees")) {
            val raw = checkNotNull(storage.getString(key, null))
            assertEquals(1, JSONArray(raw).length())
            assertFalse(raw.contains(secret))
        }
        val reopened = LibraryFiles(this)
        assertEquals(files.linked, reopened.linked)
        assertEquals(files.folders, reopened.folders)
    }

    @Test fun aBadPreferenceTypeCannotBreakLibraryOrLeakOtherPreferences() = testScreen {
        val prefs = getSharedPreferences("library-links", Context.MODE_PRIVATE)
        prefs.edit { putInt("linked", 99); putStringSet("trees", setOf(secret)); putBoolean("unrelated", true) }
        val files = LibraryFiles(this)
        files.scrubLocalLinks()
        assertTrue(files.linked.isEmpty())
        assertTrue(files.folders.isEmpty())
        assertEquals(setOf("unrelated"), prefs.all.keys)
    }

    @Test fun aGenericOrMisleadingSuffixUsesTheMediaTypeReportedByTheProvider() = testScreen {
        val uri = android.net.Uri.parse("$tree/document/fixture")
        val photo = checkNotNull(document(uri, "Foto.bin", "IMAGE/PNG; charset=utf-8", 32))
        assertEquals("Foto", photo.title)
        assertTrue(photo.image)
        assertEquals("png", photo.extension)
        assertEquals("image/png", photo.mime)
        val audio = checkNotNull(document(uri, "Audio.png", "audio/mpeg", 44))
        assertTrue(audio.format.audio)
        assertFalse(audio.image)
        assertEquals("Audio", audio.title)
        val named = checkNotNull(document(uri, "Parte.final", "image/png", 44))
        assertEquals("Parte.final", named.title)
        assertTrue(named.image)
        assertTrue(checkNotNull(document(uri, "Foto.png", "application/octet-stream", 16)).image)
        assertNull(document(uri, "sospechoso.png", "application/pdf", 16))
    }

    @Test fun newLinksAreSanitizedBeforeAnyWriteAndOwnedFilesStayInTheQueue() = testScreen {
        val links = LibraryFiles(this)
        val item = linked("Pista")
        val own = linked("Descarga").copy(uri = "content://media/external/downloads/8111")
        app.queue.registerLocal(own)
        val record = app.queue.items.value.single { it.id == own.id }
        links.link(listOf(item, own, item.copy(uri = address), item.copy(privateDownload = true)))
        assertEquals(listOf(item.asLocalLink()), links.linked)
        assertEquals(record, app.queue.items.value.single { it.id == own.id })
        val stored = getSharedPreferences("library-links", Context.MODE_PRIVATE)
        val raw = checkNotNull(stored.getString("linked", null))
        assertFalse(raw.contains(secret))
        assertEquals(6, JSONArray(raw).getJSONObject(0).length())
        links.unlinkAll(setOf(item.uri))
        assertFalse(stored.contains("linked"))
        assertTrue(LibraryFiles(this).linked.isEmpty())
    }
}
