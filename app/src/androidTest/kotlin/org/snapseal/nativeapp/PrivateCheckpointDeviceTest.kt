package org.snapseal.nativeapp

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.core.content.edit
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.URL
import java.nio.file.Files
import java.security.KeyStore
import java.util.UUID
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Synthetic files, simulated HTTPS, disposable Keystore alias and a
 * separate vault. Never uses the app's queue, vault, PIN or real links. */
@RunWith(AndroidJUnit4::class)
class PrivateCheckpointDeviceTest {
    private val inst get() = InstrumentationRegistry.getInstrumentation()
    private val address = "https://media.example.org/clip.mp4"
    private val etag = "\"one-video\""
    private val bytes by lazy {
        ByteArrayOutputStream().use { output ->
            for (name in listOf("init-0.m4s", "frag-0-1.m4s", "frag-0-2.m4s", "frag-0-3.m4s"))
                inst.context.assets.open("segments/$name").use { it.copyTo(output) }
            output.toByteArray()
        }
    }

    private inner class Response(private val start: Int) : HttpsURLConnection(URL(address)) {
        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun usingProxy() = false
        override fun getCipherSuite() = "test"
        override fun getLocalCertificates() = null
        override fun getServerCertificates() = null
        override fun getResponseCode() = if (start == 0) 200 else 206
        override fun getContentType() = "video/mp4"
        override fun getHeaderField(name: String?) = when (name) {
            "Content-Range" -> if (start == 0) null else "bytes $start-${bytes.lastIndex}/${bytes.size}"
            "ETag" -> etag
            else -> null
        }
        override fun getContentLengthLong() = (bytes.size - start).toLong()
        override fun getInputStream() = ByteArrayInputStream(bytes, start, bytes.size - start)
    }

    private fun isolated(
        block: suspend (VaultStorage, File, Transfer, String) -> Unit
    ) = runBlocking {
        val alias = "SnapSeal.checkpoint.fixture.${UUID.randomUUID()}"
        val id = UUID.randomUUID().toString()
        try {
            inst.targetContext.inScratch { root ->
                val vault = VaultStorage(File(root, "fixture-vault"), alias)
                vault.create("314159".toCharArray())
                val input = Transfer(id, "Private fixture", address, Format("MP4", "best", false),
                    privateDownload = true)
                val work = File(root, "transfers/$id").also { check(it.mkdirs()) }
                val row = vault.protectTransfers(listOf(input)).single()
                block(vault, work, row, alias)
            }
        } finally {
            KeyStore.getInstance("AndroidKeyStore").apply {
                load(null)
                if (containsAlias(alias)) deleteEntry(alias)
            }
        }
    }

    @Test fun cancellationRestoresTheExactRangeBeforeResumingWithoutAnUnlockedSession() =
        isolated { store, folder, row, alias ->
            val calls = mutableListOf<Int>()
            val transfer = NativeFile { url, headers ->
                assertEquals(address, url)
                val offset = headers["Range"]?.removePrefix("bytes=")?.removeSuffix("-")?.toInt() ?: 0
                assertEquals(if (offset > 0) etag else null, headers["If-Range"])
                calls.add(offset)
                Response(offset)
            }
            val source = Source(address, emptyMap(), "https")
            val kind = NativeKind("mp4", false)
            val errors = mutableListOf<String>()
            var first = -1
            coroutineScope {
                val job = launch {
                    store.runPrivate(row, folder, { true }, { errors.add(it) }) { task ->
                        assertEquals(address, task.url)
                        val current = currentCoroutineContext().job
                        transfer.download(source, folder, "video", kind, 0) {
                            first = it.downloadedBytes.toInt()
                            current.cancel()
                        }
                    }
                }
                job.join()
                assertTrue(job.isCancelled)
            }
            assertTrue(errors.isEmpty())
            assertTrue(first in 12 until bytes.size)
            val encrypted = folder.listFiles()!!.single()
            assertFalse(encrypted.readBytes().toString(Charsets.ISO_8859_1).contains(etag))
            val snapshot = row.copy(stage = Stage.RUNNING).encode().toString()
            assertFalse(snapshot.contains(address))
            val pending = Transfer.decode(JSONObject(snapshot))
            assertEquals(Stage.PAUSED, pending.stage)
            val reopened = VaultStorage(File(folder.parentFile!!.parentFile!!, "fixture-vault"), alias)
            var keep = true
            reopened.runPrivate(pending, folder, { keep }, { errors.add(it) }) { task ->
                assertFalse(encrypted.exists())
                assertEquals(first.toLong(), File(folder, "video.mp4.part").length())
                val file = transfer.download(source, folder, "video", kind, 0) {}
                assertArrayEquals(bytes, file.readBytes())
                reopened.save(task.copy(extension = "mp4", size = file.length())) { file.inputStream() }
                keep = false
            }
            assertTrue(errors.isEmpty())
            assertEquals(listOf(0, first), calls)
            assertTrue(discardPrivateFolder(folder))
            val entry = reopened.list(reopened.unlock("314159".toCharArray())).entries.single()
            assertArrayEquals(bytes, entry.open().use { it.readBytes() })
        }

    @Test fun stoppedFailuresAreEncryptedAndCorruptedSnapshotsNeverReachTheWorker() =
        isolated { store, folder, row, _ ->
            val errors = mutableListOf<String>()
            val result = runCatching {
                store.runPrivate(row, folder, { true }, { errors.add(it) }) {
                    File(folder, "video.hls.part").writeBytes(bytes)
                    File(folder, "video.hls.state").writeText("2\nvalidator")
                    throw IOException("Synthetic interruption")
                }
            }
            assertTrue(result.exceptionOrNull() is IOException)
            assertTrue(errors.isEmpty())
            val archive = folder.listFiles()!!.single()
            val encrypted = archive.readBytes()
            archive.writeBytes(encrypted.copyOf(encrypted.lastIndex))
            var called = false
            store.runPrivate(row, folder, { true }, { errors.add(it) }) { called = true }
            assertFalse(called)
            assertEquals(listOf(PAUSE_UNREADABLE), errors)
            assertEquals(archive, folder.listFiles()!!.single())
            archive.writeBytes(encrypted)
            store.runPrivate(row, folder, { true }, { fail(it) }) {
                assertArrayEquals(bytes, File(folder, "video.hls.part").readBytes())
                assertEquals("2\nvalidator", File(folder, "video.hls.state").readText())
            }
            assertTrue(folder.listFiles()!!.single().isFile)
        }

    @Test fun restartedQueueProtectsInterruptedWorkAndOnlyRetiresExplicitCancellations() =
        isolated { store, folder, row, _ ->
            val base = inst.targetContext
            val prefix = "checkpoint-fixture-${row.id}-"
            val stores = setOf("downloads", "preferences")
            val context = object : ContextWrapper(base) {
                override fun getNoBackupFilesDir() = folder.parentFile!!.parentFile!!
                override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
                    check(name in stores)
                    return base.getSharedPreferences(prefix + name, mode)
                }
            }
            val plain = File(folder, "video.mp4.part").apply { writeBytes(bytes) }
            fun sibling(): File = File(folder.parentFile!!, UUID.randomUUID().toString()).also {
                check(it.mkdir())
                File(it, "video.mp4.part").writeBytes(bytes)
            }
            val retired = sibling()
            val unknown = sibling()
            val other = sibling()
            val public = Transfer(other.name, "Public fixture", address, Format("MP4", "best", false),
                stage = Stage.PAUSED)
            try {
                val prefs = context.getSharedPreferences("downloads", Context.MODE_PRIVATE)
                val saved = row.copy(stage = Stage.ERROR, error = PAUSE_UNPROTECTED)
                prefs.edit {
                    putString("items", JSONArray().put(saved.encode()).put(public.encode()).toString())
                    putStringSet("retiredPrivate", setOf(retired.name, row.id, ".."))
                }
                val queue = withContext(Dispatchers.Main) { Downloads(context) { store } }
                withTimeout(15_000) {
                    queue.items.first { it.first().stage == Stage.PAUSED && it.first().error.isEmpty() }
                }
                assertFalse(plain.exists())
                assertTrue(folder.listFiles()!!.single().isFile)
                assertFalse(retired.exists())
                assertTrue(prefs.getStringSet("retiredPrivate", null).orEmpty().isEmpty())
                withContext(Dispatchers.Main) {
                    // An old service waking after a status change must do nothing.
                    queue.runPrivate(row.id) { fail("Paused download started") }
                    queue.change(row.id) { it.copy(stage = Stage.RUNNING) }
                    var called = false
                    queue.runPrivate(row.id) { input ->
                        called = true
                        assertEquals(address, input.url)
                        assertArrayEquals(bytes, withContext(Dispatchers.IO) { plain.readBytes() })
                        queue.pause(row.id)
                    }
                    assertTrue(called)
                    assertEquals(Stage.PAUSED, queue.items.value.first().stage)
                }
                assertFalse(plain.exists())
                assertTrue(folder.listFiles()!!.single().isFile)
                assertArrayEquals(bytes, File(unknown, "video.mp4.part").readBytes())
                assertArrayEquals(bytes, File(other, "video.mp4.part").readBytes())
            } finally {
                stores.forEach { base.deleteSharedPreferences(prefix + it) }
            }
        }

    @Test fun checkpointAndCleanupNeverFollowLinksOutsideTheFixture() =
        isolated { store, folder, row, _ ->
            val other = File(folder.parentFile!!, "neighbour").apply { writeBytes(bytes) }
            val link = File(folder, "video.mp4.part")
            Files.createSymbolicLink(link.toPath(), other.toPath())
            val errors = mutableListOf<String>()
            store.checkpoint(row, folder).protectStopped({ true }) { errors.add(it) }
            assertEquals(listOf(PAUSE_UNPROTECTED), errors)
            assertArrayEquals(bytes, other.readBytes())
            assertTrue(discardPrivateFolder(folder))
            assertArrayEquals(bytes, other.readBytes())
        }
}
