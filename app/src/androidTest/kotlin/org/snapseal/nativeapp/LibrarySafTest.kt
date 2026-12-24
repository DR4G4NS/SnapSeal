package org.snapseal.nativeapp

import android.app.Activity
import android.content.Intent
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.SystemClock
import android.view.WindowManager
import android.provider.DocumentsContract
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.net.toUri
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyStore
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Opt in with -e safFixture true. The target process never receives a personal URI.
 * The provider, grants, SHA-256 checks, rollback and restore use real Android APIs.
 */
@RunWith(AndroidJUnit4::class)
class LibrarySafTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val ctx get() = instrumentation.targetContext
    private val resolver get() = ctx.contentResolver

    private fun command(scenario: ActivityScenario<MainActivity>, action: String, token: String) {
        val done = CountDownLatch(1)
        var code = Activity.RESULT_CANCELED
        var result: Intent? = null
        lateinit var launcher: ActivityResultLauncher<Intent>
        val request = Intent(action)
            .setClassName(instrumentation.context.packageName, SafTestGrant::class.java.name)
            .putExtra("token", token)
        scenario.onActivity { owner ->
            launcher = owner.activityResultRegistry.register("saf-fixture-$action-$token",
                ActivityResultContracts.StartActivityForResult()) {
                code = it.resultCode
                result = it.data
                done.countDown()
            }
            launcher.launch(request)
        }
        try {
            assertTrue("The SAF test activity did not return", done.await(20, TimeUnit.SECONDS))
            val error = result?.getStringExtra("error")
            assertEquals("Synthetic SAF command $action failed ($error)", Activity.RESULT_OK, code)
            if (action == SAF_TEST_CREATE) assertEquals(
                DocumentsContract.buildTreeDocumentUri(SAF_TEST_AUTHORITY, token), result?.data
            )
        } finally {
            instrumentation.runOnMainSync { launcher.unregister() }
        }
    }

    private fun audio(): ByteArray {
        val samples = 16000
        val wav = ByteBuffer.allocate(44 + samples).order(ByteOrder.LITTLE_ENDIAN)
        wav.put("RIFF".toByteArray()).putInt(36 + samples).put("WAVEfmt ".toByteArray())
            .putInt(16).putShort(1).putShort(1).putInt(8000).putInt(16000)
            .putShort(2).putShort(16).put("data".toByteArray()).putInt(samples)
        while (wav.hasRemaining()) wav.putShort((wav.position() % 123).toShort())
        return wav.array()
    }

    private fun ids(tree: Uri): Set<String> {
        val root = DocumentsContract.getTreeDocumentId(tree)
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, root)
        val ids = mutableSetOf<String>()
        checkNotNull(resolver.query(children, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID),
            null, null, null)).use { cursor ->
            while (cursor.moveToNext()) ids += cursor.getString(0)
        }
        return ids
    }

    private fun ownsGrant(tree: Uri) = resolver.persistedUriPermissions.any {
        it.uri == tree && it.isReadPermission && it.isWritePermission
    }

    private fun fixture(uri: Uri, tree: Uri): String {
        check(uri.scheme == "content" && uri.authority == SAF_TEST_AUTHORITY)
        check(DocumentsContract.getTreeDocumentId(uri) == DocumentsContract.getTreeDocumentId(tree))
        val id = DocumentsContract.getDocumentId(uri)
        check(id.startsWith(DocumentsContract.getTreeDocumentId(tree) + "_"))
        return id
    }

    private fun open(uri: Uri, tree: Uri): InputStream {
        fixture(uri, tree)
        return checkNotNull(resolver.openInputStream(uri))
    }

    private fun remove(uri: Uri, tree: Uri) {
        fixture(uri, tree)
        assertTrue(DocumentsContract.deleteDocument(resolver, uri))
    }

    @Test fun originalFolderRoundTrip(): Unit {
        assumeTrue(InstrumentationRegistry.getArguments().getString("safFixture") == "true")
        assertEquals(SAF_TEST_APP, ctx.packageName)
        assertEquals("$SAF_TEST_APP.test", instrumentation.context.packageName)
        assertEquals(PackageManager.PERMISSION_GRANTED,
            ctx.checkSelfPermission("$SAF_TEST_APP.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"))
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val token = UUID.randomUUID().toString()
            val tree = DocumentsContract.buildTreeDocumentUri(SAF_TEST_AUTHORITY, token)
            val root = File(ctx.cacheDir, "saf-test-$token")
            val alias = "$SAF_TEST_APP.vault.saf.test.$token"
            check(root.canonicalFile.parentFile == ctx.cacheDir.canonicalFile && root.mkdir())
            var granted = false
            try {
                command(scenario, SAF_TEST_CREATE, token)
                granted = true
                resolver.takePersistableUriPermission(tree, SAF_TEST_RW)
                assertTrue("Grant must survive beyond the provider callback", ownsGrant(tree))
                runBlocking { exercise(scenario, tree, root, alias) }
            } finally {
                try {
                    if (ownsGrant(tree)) resolver.releasePersistableUriPermission(tree, SAF_TEST_RW)
                } finally {
                    try {
                        if (granted) command(scenario, SAF_TEST_REMOVE, token)
                    } finally {
                        root.deleteRecursively()
                        KeyStore.getInstance("AndroidKeyStore").apply {
                            load(null)
                            if (containsAlias(alias)) deleteEntry(alias)
                        }
                    }
                }
            }
            assertFalse(ownsGrant(tree))
            assertEquals(PackageManager.PERMISSION_DENIED, ctx.checkUriPermission(tree,
                android.os.Process.myPid(), android.os.Process.myUid(), SAF_TEST_RW))
        }
    }

    private suspend fun exercise(
        scenario: ActivityScenario<MainActivity>, tree: Uri, root: File, alias: String
    ) {
        val payload = audio()
        val preserved = byteArrayOf(83, 65, 70, 33)
        val input = File(root, "silence.wav").apply { writeBytes(payload) }
        val other = File(root, "untouched.wav").apply { writeBytes(preserved) }
        val original = ctx.publishOutput("Sintetico", input, tree.toString()).toUri()
        val sibling = ctx.publishOutput("Sintetico", other, tree.toString()).toUri()
        val first = fixture(original, tree)
        val protectedId = fixture(sibling, tree)
        assertNotEquals(first, protectedId)
        assertEquals(setOf(first, protectedId), ids(tree))
        assertArrayEquals(payload, open(original, tree).use { it.readBytes() })
        val task = Transfer(UUID.randomUUID().toString(), "Sintetico", "", Format("WAV", "local", true),
            stage = Stage.DONE, progress = 100, uri = original.toString(), size = payload.size.toLong(),
            extension = "wav", destination = tree.toString())

        // This provider accepts duplicate display names. Rename must stop
        // before asking it to replace a sibling, including case-only aliases.
        val conflict = runCatching { ctx.renameTreeDownload(task, "SINTETICO") }
        assertTrue(conflict.exceptionOrNull() is LibraryNameConflict)
        val foreign = task.copy(destination = DocumentsContract.buildTreeDocumentUri(
            SAF_TEST_AUTHORITY, UUID.randomUUID().toString()).toString())
        assertTrue(runCatching { ctx.renameTreeDownload(foreign, "Outside") }.isFailure)
        assertEquals(setOf(first, protectedId), ids(tree))
        assertArrayEquals(payload, open(original, tree).use { it.readBytes() })
        assertArrayEquals(preserved, open(sibling, tree).use { it.readBytes() })

        // The folder picker and batch command use this same operation. A copy must
        // receive a new URI and must not replace the source or a namesake.
        val marker = "private-copy-marker"
        val supplied = task.copy(url = "https://example.invalid/$marker", previewCover = marker,
            format = Format(marker, marker, true, playlistIndex = 9, selectedAudio = marker, pageSource = marker))
        val (copy, proof) = ctx.copyToFolder(supplied, tree)
        assertFalse(copy.encode().toString().contains(marker))
        assertTrue(copy.previewCover.isEmpty())
        assertEquals(Format("WAV", "local", true), copy.format)
        val copyUri = copy.uri.toUri()
        val copyId = fixture(copyUri, tree)
        assertNotEquals(copy.id, task.id)
        assertNotEquals(copyId, protectedId)
        assertNotEquals(copyId, first)
        assertEquals(setOf(first, protectedId, copyId), ids(tree))
        assertArrayEquals(payload, open(copyUri, tree).use { it.readBytes() })
        assertArrayEquals(payload, open(original, tree).use { it.readBytes() })
        assertArrayEquals(preserved, open(sibling, tree).use { it.readBytes() })
        resolver.verifyCopy(copyUri, proof)
        remove(copyUri, tree)

        // A cancellation arriving after bytes were written must roll back the new URI only.
        val cancelled = runCatching {
            ctx.publishCheckedMedia("Sintetico.wav", "audio/wav", tree.toString(), payload.size.toLong()) {
                object : InputStream() {
                    var firstChunk = true
                    override fun read() = error("Only block reads are expected here")
                    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                        if (!firstChunk) throw kotlinx.coroutines.CancellationException("Test interruption")
                        firstChunk = false
                        payload.copyInto(buffer, offset, 0, 256)
                        return 256
                    }
                }
            }
        }
        assertTrue(cancelled.exceptionOrNull() is kotlinx.coroutines.CancellationException)
        assertEquals(setOf(first, protectedId), ids(tree))
        assertArrayEquals(payload, open(original, tree).use { it.readBytes() })
        assertArrayEquals(preserved, open(sibling, tree).use { it.readBytes() })

        val bin = RecycleBin(File(root, "recycle"))
        bin.save(task) { open(original, tree) }
        val trashed = bin.list().single()
        assertEquals(tree.toString(), trashed.task.destination)
        assertArrayEquals(payload, trashed.data.readBytes())
        remove(original, tree)
        assertEquals(setOf(protectedId), ids(tree))

        // A short read must remove only the partially created output, never its sibling or the backup.
        val failed = runCatching {
            ctx.publishLocal(trashed.task, original = true) { payload.copyOf(12).inputStream() }
        }
        assertTrue(failed.isFailure)
        assertEquals(setOf(protectedId), ids(tree))
        assertArrayEquals(payload, trashed.data.readBytes())
        val identicalLength = payload.clone().also { it[it.lastIndex]++ }
        val corrupt = runCatching {
            ctx.publishLocal(trashed.task, original = true, digest = trashed.savedHash) {
                identicalLength.inputStream()
            }
        }
        assertTrue("An equal-length changed copy was accepted", corrupt.isFailure)
        assertEquals(setOf(protectedId), ids(tree))
        assertArrayEquals(payload, trashed.data.readBytes())
        // A new URI after rename must be verified again before discarding the backup.
        val damagedOnRename = runCatching {
            ctx.publishLocal(trashed.task.copy(title = "FaultNewId"), original = true, digest = trashed.savedHash) {
                trashed.data.inputStream()
            }
        }
        assertTrue("A damaged renamed document was accepted", damagedOnRename.isFailure)
        assertEquals(setOf(protectedId), ids(tree))
        assertArrayEquals(preserved, open(sibling, tree).use { it.readBytes() })
        assertArrayEquals(payload, trashed.data.readBytes())
        val restored = ctx.publishLocal(trashed.task, original = true, digest = trashed.savedHash) {
            trashed.data.inputStream()
        }
        val visible = restored.uri.toUri()
        val second = fixture(visible, tree)
        assertNotEquals(first, second)
        assertEquals(setOf(second, protectedId), ids(tree))
        assertEquals(tree.toString(), restored.destination)
        assertArrayEquals(payload, open(visible, tree).use { it.readBytes() })
        trashed.erase()
        assertTrue(bin.list().isEmpty())

        val vault = VaultStorage(File(root, "private"), alias)
        val session = vault.create("931025".toCharArray())
        vault.save(restored, session) { open(visible, tree) }
        val privateFile = vault.list(session).entries.single()
        assertEquals(tree.toString(), privateFile.task.destination)
        assertArrayEquals(payload, privateFile.open().use { it.readBytes() })
        remove(visible, tree)
        val damagedAtSameUri = runCatching {
            ctx.publishLocal(privateFile.task.copy(title = "FaultSameId"), original = true, stream = privateFile::open)
        }
        assertTrue("A renamed file with a stable URI was not rechecked", damagedAtSameUri.isFailure)
        assertEquals(setOf(protectedId), ids(tree))
        assertArrayEquals(preserved, open(sibling, tree).use { it.readBytes() })
        assertArrayEquals(payload, privateFile.open().use { it.readBytes() })
        val unlocked = ctx.publishLocal(privateFile.task, original = true, stream = privateFile::open)
        assertEquals(Format("WAV", "local", true), unlocked.format)
        assertFalse(unlocked.privateDownload)
        assertTrue(unlocked.sealedInput.isEmpty())
        val finalUri = unlocked.uri.toUri()
        val third = fixture(finalUri, tree)
        assertNotEquals(second, third)
        assertEquals(setOf(third, protectedId), ids(tree))
        assertFalse(unlocked.privateDownload)
        assertArrayEquals(payload, open(finalUri, tree).use { it.readBytes() })
        assertArrayEquals(preserved, open(sibling, tree).use { it.readBytes() })
        privateFile.erase()
        assertTrue(vault.list(session).entries.isEmpty())
        val renamed = ctx.renameTreeDownload(unlocked, "AfterRestore")
        val last = fixture(renamed, tree)
        assertNotEquals(third, last)
        assertEquals(setOf(last, protectedId), ids(tree))
        assertArrayEquals(payload, open(renamed, tree).use { it.readBytes() })
        assertArrayEquals(preserved, open(sibling, tree).use { it.readBytes() })

        // Resume the direct vault picker with only a fixture URI. This must
        // reauthenticate and copy privately without taking a document grant.
        directImport(scenario, vault, session, tree, renamed, payload)
        assertEquals(setOf(last, protectedId), ids(tree))
        assertArrayEquals(preserved, open(sibling, tree).use { it.readBytes() })
    }

    private fun directImport(
        scenario: ActivityScenario<MainActivity>, vault: VaultStorage, session: VaultSession,
        tree: Uri, uri: Uri, expected: ByteArray
    ) {
        fixture(uri, tree)
        assertTrue(vault.list(session).entries.isEmpty())
        val name = "vault-saf-tries-${UUID.randomUUID()}"
        val settings = ctx.getSharedPreferences(name, Context.MODE_PRIVATE)
        val secure = WindowManager.LayoutParams.FLAG_SECURE
        fun waitFor(caption: String) {
            val end = SystemClock.elapsedRealtime() + 12_000
            while (SystemClock.elapsedRealtime() < end) {
                var found = false
                scenario.onActivity { found = it.controlNamed(it.uiText(caption)) != null }
                if (found) return
                SystemClock.sleep(40)
            }
            throw AssertionError("Missing direct vault import control $caption")
        }
        try {
            assertFalse(resolver.persistedUriPermissions.any { it.uri == uri })
            scenario.onActivity { screen ->
                VaultScreen(screen.files, vault, settings).show(documents = listOf(uri, uri))
                assertEquals(secure, screen.window.attributes.flags and secure)
                assertTrue(screen.controlNamed(screen.uiText("Introduce tu PIN")) != null)
                assertTrue(screen.controlNamed("Sintetico.wav") == null)
                for (digit in "931025") screen.press(digit.toString())
            }
            waitFor("¿Bloquear 1 archivo?")
            assertTrue(vault.list(session).entries.isEmpty())
            scenario.onActivity { it.press(it.uiText("Bloquear")) }
            waitFor("Ajustes de la Bóveda")
            scenario.onActivity { it.back() }
            val copied = vault.list(session).entries.single()
            assertTrue(copied.task.uri.isEmpty() && copied.task.destination.isEmpty())
            assertArrayEquals(expected, copied.open().use { it.readBytes() })
            assertArrayEquals(expected, open(uri, tree).use { it.readBytes() })
            assertFalse(resolver.persistedUriPermissions.any { it.uri == uri })
            copied.erase()
        } finally {
            ctx.deleteSharedPreferences(name)
        }
    }
}
