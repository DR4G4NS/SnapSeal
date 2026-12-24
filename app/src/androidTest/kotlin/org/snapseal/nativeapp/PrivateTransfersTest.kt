package org.snapseal.nativeapp

import android.view.WindowManager
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PrivateTransfersTest {
    private val inst get() = InstrumentationRegistry.getInstrumentation()
    private val ctx get() = inst.targetContext
    private val flower = "https://interactive-examples.mdn.mozilla.net/media/cc0-videos/flower.mp4"

    private fun task() = Transfer(UUID.randomUUID().toString(), "Private flower", flower,
        batchFormats(true).first { it.label == "Hasta 720p" }, privateDownload = true)

    private fun isolated(run: suspend (VaultStorage, File, String) -> Unit) {
        val alias = "SnapSeal.pending.fixture.${UUID.randomUUID()}"
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            s.onActivity { it.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
            try {
                runBlocking {
                    ctx.inScratch { root ->
                        val store = VaultStorage(File(root, "fixture"), alias)
                        store.create("128304".toCharArray())
                        run(store, root, alias)
                    }
                }
            } finally {
                KeyStore.getInstance("AndroidKeyStore").apply {
                    load(null)
                    if (containsAlias(alias)) deleteEntry(alias)
                }
            }
        }
    }

    @Test fun queueOnlySeesTheProtectedInputs() = isolated { store, root, alias ->
        val draft = task().copy(automaticName = true)
        val second = task().copy(title = "Another title", format = Format("OPUS", "ba/b", true,
            conversion = "opus", playlistIndex = 3))
        val records = store.protectTransfers(listOf(draft, second))
        assertEquals(2, records.size)
        for ((i, row) in records.withIndex()) {
            val actual = if (i == 0) draft else second
            val value = row.encode().toString()
            assertTrue(row.url.isBlank() && row.title.isBlank() && row.format.selector.isBlank())
            assertFalse(value.contains(actual.title))
            assertFalse(value.contains("mozilla.net") || value.contains("flower.mp4"))
            assertFalse(value.contains("Hasta 720p"))
            val pending = Transfer.decode(JSONObject(value))
            assertEquals(Stage.PAUSED, pending.stage)
            val opened = VaultStorage(File(root, "fixture"), alias).pendingInput(pending)
            assertEquals(actual.copy(stage = Stage.PAUSED), opened)
        }
        // Moving one encrypted job to a different queue row must never start the wrong download.
        assertTrue(runCatching {
            store.pendingInput(records.first().copy(id = records.last().id))
        }.isFailure)
        assertTrue(runCatching { store.protectTransfers(listOf(draft.copy(privateDownload = false))) }.isFailure)
    }

    @Test fun interruptionDuringPrivatePublicationDoesNotLeaveADuplicate() = isolated { storage, _, _ ->
        val sample = ByteArray(32768) { (it % 250).toByte() }
        val record = task().copy(size = sample.size.toLong(), extension = "mp4")
        val session = storage.unlock("128304".toCharArray())
        coroutineScope {
            val job = launch {
                val current = coroutineContext.job
                storage.save(record, session, onVerified = { current.cancel() }) { sample.inputStream() }
            }
            job.join()
            assertTrue(job.isCancelled)
        }
        assertTrue(storage.list(session).entries.isEmpty())
        storage.save(record, session) { sample.inputStream() }
        assertArrayEquals(sample, storage.list(session).entries.single().open().use { it.readBytes() })
    }

    @Test fun resumeInNewSessionAndPublishOnlyToAnIsolatedVault() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("transfers") == "true")
        assumeTrue(ctx.app.queue.items.value.none { it.downloading })
        val original = ctx.app.queue.items.value.map { it.id }
        val prefs = ctx.prefs
        val rate = prefs.getInt("limitKiB", -1)
        val attach = if (prefs.contains("attachMetadata")) prefs.getBoolean("attachMetadata", false) else null
        try {
            prefs.edit().putInt("limitKiB", 64).putBoolean("attachMetadata", false).commit()
            isolated { storage, root, alias ->
                val queued = storage.protectTransfers(listOf(task())).single()
                val saved = queued.copy(stage = Stage.RUNNING).encode().toString()
                val work = File(root, "partial")
                val input = storage.pendingInput(queued)
                coroutineScope {
                    val started = CompletableDeferred<Unit>()
                    val job = launch {
                        ctx.app.engine.save(input.url, input.format, work) {
                            // The first callback can precede the first OS write.
                            if (it.downloadedBytes >= 16 * 1024 && it.percent < 98 &&
                                work.listFiles().orEmpty().any { file ->
                                    file.name.endsWith(".part") && file.length() > 0
                                }) started.complete(Unit)
                        }
                    }
                    try { withTimeout(30000) { started.await() } }
                    finally { job.cancelAndJoin() }
                }
                val partial = work.listFiles().orEmpty().single { it.name.endsWith(".part") && it.length() > 0 }
                val partialSize = partial.length()
                prefs.edit().putInt("limitKiB", 0).commit()
                val afterRestart = VaultStorage(File(root, "fixture"), alias)
                val record = Transfer.decode(JSONObject(saved))
                assertEquals(Stage.PAUSED, record.stage)
                val reopened = afterRestart.pendingInput(record.copy(stage = Stage.RUNNING))
                val file = ctx.app.engine.save(reopened.url, reopened.format, work) {}
                assertTrue(file.length() > partialSize && !partial.exists())
                afterRestart.save(reopened.copy(extension = file.extension, size = file.length())) {
                    file.inputStream()
                }
                val session = afterRestart.unlock("128304".toCharArray())
                val entry = afterRestart.list(session).entries.single()
                assertEquals("Private flower", entry.task.title)
                val digest = MessageDigest.getInstance("SHA-256").digest(entry.open().use { it.readBytes() })
                assertEquals("0cd83d944a6ca7822b4a8306cecc60a36e859b041f6702c6a1ad9ead78924451",
                    digest.joinToString("") { "%02x".format(it) })
            }
        } finally {
            val restore = prefs.edit()
            if (rate < 0) restore.remove("limitKiB") else restore.putInt("limitKiB", rate)
            if (attach == null) restore.remove("attachMetadata") else restore.putBoolean("attachMetadata", attach)
            restore.commit()
        }
        assertEquals(original, ctx.app.queue.items.value.map { it.id })
    }
}
