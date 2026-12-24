package org.snapseal.nativeapp

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.provider.MediaStore
import android.view.View
import android.widget.CheckBox
import android.widget.TextView
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver

/** Only runs inside Robolectric. The fake MediaStore has two synthetic URIs, and
 * all bytes are supplied from test memory. No providers from an Android device. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "es-w360dp-h792dp-port-night-xxhdpi")
class LibraryRecoveryHostTest {
    private val original = Uri.parse("content://media/external/downloads/67001")
    private val recovered = Uri.parse("content://media/external/downloads/67002")
    private val bytes = ByteArray(1027) { (it * 9).toByte() }
    private val copied = ByteArrayOutputStream()
    private val canonical = "https://www.youtube.com/watch?v=aBcDef12_34"
    private val shared = "https://youtu.be/aBcDef12_34?si=fixture"
    @Volatile private var removed = false
    @Volatile private var published = false

    private inner class TestMedia : ContentProvider() {
        override fun onCreate() = true
        override fun getType(uri: Uri) = "audio/mpeg"
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                           selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri {
            check(uri == MediaStore.Downloads.EXTERNAL_CONTENT_URI)
            check(values?.getAsInteger(MediaStore.MediaColumns.IS_PENDING) == 1)
            return recovered
        }
        override fun update(uri: Uri, values: ContentValues?, selection: String?,
                            selectionArgs: Array<out String>?): Int {
            check(uri == recovered && values?.getAsInteger(MediaStore.MediaColumns.IS_PENDING) == 0)
            published = true
            return 1
        }
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
            if (uri != original || removed) return 0
            removed = true
            return 1
        }
    }

    private fun MainActivity.find(caption: String): View? {
        val text = uiText(caption)
        return window.decorView.nodes().lastOrNull {
            it.contentDescription == text || it is TextView && it.text.toString() == text
        }
    }

    private fun MainActivity.click(caption: String) {
        val action = checkNotNull(find(caption)) { "Missing action $caption" }
        assertTrue("Inactive control $caption", action.performClick())
        render()
    }

    private fun MainActivity.awaitUi(label: String, ready: MainActivity.() -> Boolean) {
        // A paused Android clock can stay fixed when the fake provider fails.
        repeat(400) {
            render()
            if (ready()) return
            Thread.sleep(10)
        }
        fail("$label (removed=$removed, published=$published, copied=${copied.size()})")
    }

    private fun MainActivity.installFixture(changed: Boolean, image: Boolean = false): Transfer {
        clearDeletedSources()
        ShadowContentResolver.registerProviderInternal(MediaStore.AUTHORITY, TestMedia())
        val resolver = Shadows.shadowOf(contentResolver)
        var reads = 0
        resolver.registerInputStreamSupplier(original) {
            check(!removed)
            if (changed && ++reads > 1) bytes.copyOf().also { it[7]++ }.inputStream()
            else bytes.inputStream()
        }
        resolver.registerOutputStreamSupplier(recovered) { copied }
        resolver.registerInputStreamSupplier(recovered) { copied.toByteArray().inputStream() }
        val record = Transfer(UUID.randomUUID().toString(), "Synthetic", shared,
            Format(if (image) "PNG" else "MP3", "fixture", !image, playlistIndex = 3), stage = Stage.DONE, progress = 100,
            uri = original.toString(), size = bytes.size.toLong(), extension = if (image) "png" else "mp3")
        app.queue.registerLocal(record)
        // Simulate the origin recorded at successful public download completion.
        app.queue.change(record.id) { it.copy(url = shared, format = record.format) }
        return app.queue.items.value.single { it.id == record.id }
    }

    private fun MainActivity.trashFixture(
        consent: Boolean, changed: Boolean = false, image: Boolean = false
    ): Transfer {
        val record = installFixture(changed, image)
        var done = false
        files.confirmTrash(listOf(record)) { done = true }
        render()
        val box = find("Guardar enlaces para volver a descargar") as CheckBox
        assertFalse(box.isChecked)
        if (consent) box.performClick()
        assertEquals(consent, box.isChecked)
        click("Mover")
        awaitUi("complete simulated trash operation") { done }
        assertEquals(!changed, removed)
        assertEquals(changed, app.queue.items.value.any { it.id == record.id })
        return record
    }

    @Test fun verifiedTrashAndRestoreKeepLocalDataSeparateFromTheSavedPage() = testScreen {
        trashFixture(consent = true)
        val entry = RecycleBin(File(noBackupFilesDir, "recycle")).list().single()
        assertFalse(File(entry.dir, "record").readText().contains("https://"))
        assertEquals(0, entry.task.format.playlistIndex)
        assertEquals("", entry.task.format.pageSource)
        assertEquals(DeletedSource(entry.task.id, canonical, 3), deletedSources.entries().single())
        files.openTrash()
        awaitUi("trash controls") { find("Restaurar todo") != null && find("Ver historial de descargas") != null }
        click("Restaurar todo")
        click("Restaurar")
        awaitUi("the verified copy is registered before removing the original") {
            app.queue.items.value.any { it.uri == recovered.toString() } && !entry.dir.exists() &&
                find("La Papelera está vacía") != null
        }
        assertTrue(published)
        assertArrayEquals(bytes, copied.toByteArray())
        assertTrue(deletedSources.entries().isEmpty())
        assertNull(find("Ver historial de descargas"))
    }

    @Test fun removingRestoringAndClearingSourcesLeaveAPausedTransferUntouched() = testScreen {
        val pending = Transfer(UUID.randomUUID().toString(), "Pending", shared,
            Format("MP3", "fixture", true, playlistIndex = 6), stage = Stage.PAUSED,
            progress = 39, error = "Paused fixture")
        val queue = app.queue
        queue.registerLocal(pending.copy(uri = "content://media/external/downloads/67004"))
        queue.change(pending.id) { pending }
        trashFixture(consent = true)
        assertEquals(listOf(pending), queue.items.value)
        files.openTrash()
        awaitUi("trash commands") { find("Restaurar todo") != null }
        click("Restaurar todo")
        click("Restaurar")
        awaitUi("restored") {
            queue.items.value.any { it.uri == recovered.toString() } && find("La Papelera está vacía") != null
        }
        queue.clearSources()
        clearDeletedSources()
        assertEquals(pending, queue.items.value.single { it.id == pending.id })
        assertEquals(pending, Downloads(applicationContext).items.value.single { it.id == pending.id })
        assertArrayEquals(bytes, copied.toByteArray())
    }

    @Test fun aConfirmedUnlinkCannotTurnIntoADeleteIfOwnershipChanges() = testScreen {
        val record = installFixture(false)
        val queue = app.queue
        queue.forgetLocals(setOf(record.id))
        files.storage.link(listOf(record))
        val link = files.storage.linked.single()
        assertFalse(files.storage.owned(link))
        var done = false
        files.confirmTrash(listOf(link)) { done = true }
        render()
        assertNotNull(find("Desvincular"))
        // The same file is now a registered download. The old dialog only
        // proposed unlinking it, never removing this document from MediaStore.
        queue.registerLocal(link)
        assertTrue(files.storage.owned(link))
        click("Desvincular")
        awaitUi("unlink only") { done }
        assertFalse(removed)
        assertTrue(files.storage.owned(link))
        assertTrue(RecycleBin(File(noBackupFilesDir, "recycle")).list().isEmpty())
    }

    @Test fun anOldContextMenuCannotRecoverAnOriginAfterPolicyOrPositionChanges() = testScreen {
        val item = installFixture(false)
        assertEquals(shared, files.storage.origin(item))
        app.queue.change(item.id) { it.copy(format = it.format.copy(playlistIndex = 4)) }
        assertNull(files.storage.origin(item))
        val current = app.queue.items.value.single()
        assertEquals(shared, files.storage.origin(current))
        app.queue.clearSources()
        assertNull(files.storage.origin(current))
    }

    @Test fun changedOriginalCannotEnterHistoryEvenWhenChecked() = testScreen {
        trashFixture(consent = true, changed = true)
        assertFalse(removed)
        assertTrue(deletedSources.entries().isEmpty())
    }

    @Test fun trashPreviewRetainsSelectionOnCancelAndCanRestoreUndecodableContent() = testScreen {
        // Deliberately invalid pixels. Metadata and actions must remain available.
        trashFixture(consent = true, image = true)
        val entry = RecycleBin(File(noBackupFilesDir, "recycle")).list().single()
        files.openTrash()
        awaitUi("tap the thumbnail") { find("Vista previa") != null }
        val cover = checkNotNull(find("Vista previa"))
        assertEquals(dp(80), cover.width)
        assertEquals(dp(80), cover.height)
        assertEquals(dp(96), (cover.parent as View).height)
        click("Seleccionar")
        assertSame(cover, find("Vista previa"))
        assertNotNull(find("Quitar selección"))
        click("Vista previa")
        val restore = checkNotNull(find("Restaurar"))
        assertEquals(dp(44), restore.height)
        assertEquals(dp(76), (restore.parent as View).height)
        click("Eliminar")
        assertTrue(entry.data.isFile)
        click("Cancelar")
        assertSame(restore, find("Restaurar"))
        assertTrue(entry.data.isFile)
        back()
        render()
        assertNotNull(find("Quitar selección"))
        click("Vista previa")
        click("Restaurar")
        assertFalse(published)
        click("Restaurar")
        awaitUi("restored from preview") {
            published && find("La Papelera está vacía") != null && !entry.dir.exists()
        }
        assertArrayEquals(bytes, copied.toByteArray())
        assertTrue(deletedSources.entries().isEmpty())
    }

    @Test fun permanentRemovalFromThePreviewRequiresConfirmationAndLeavesTheSavedLink() = testScreen {
        trashFixture(consent = true, image = true)
        val entry = RecycleBin(File(noBackupFilesDir, "recycle")).list().single()
        files.openTrash()
        awaitUi("photo grid") { find("Foto") != null && find("Vista previa") != null }
        click("Foto")
        click("Vista previa")
        click("Eliminar")
        assertTrue(entry.data.isFile)
        click("Eliminar")
        awaitUi("removed from preview") { find("La Papelera está vacía") != null && !entry.dir.exists() }
        assertFalse(published)
        assertEquals(1, deletedSources.entries().size)
        assertNotNull(find("Ver historial de descargas"))
    }

    @Test fun noConsentStillPermitsOfflineRestore() = testScreen {
        trashFixture(consent = false)
        assertTrue(deletedSources.entries().isEmpty())
        files.openTrash()
        awaitUi("offline copy") { find("Restaurar todo") != null }
        assertNull(find("Ver historial de descargas"))
    }

    @Test fun emptyTrashLeadsToHistoryAndOnlySuccessfulMatchingPublicationForgetsThePage() = testScreen {
        trashFixture(consent = true)
        files.openTrash()
        awaitUi("remove stored copy") { find("Eliminar todo") != null }
        click("Eliminar todo")
        click("Eliminar")
        awaitUi("empty trash shortcut") {
            find("La Papelera está vacía") != null && find("Ver historial de descargas") != null
        }
        click("Ver historial de descargas")
        awaitUi("link with no downloaded metadata") { find(canonical) != null }
        assertNotNull(find("Descargar de nuevo"))
        assertNull(find("Synthetic"))
        assertTrue(app.queue.items.value.isEmpty())
        runBlocking { forgetRecoveredSource(shared, 2) }
        assertEquals(1, deletedSources.entries().size)
        runBlocking { forgetRecoveredSource(shared, 3) }
        awaitUi("matching publication removed") { find("No hay enlaces guardados") != null }
        assertTrue(deletedSources.entries().isEmpty())
    }
}
