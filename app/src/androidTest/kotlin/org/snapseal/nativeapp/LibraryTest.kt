package org.snapseal.nativeapp

import android.content.Context
import android.util.Log
import androidx.test.ext.junit.rules.ActivityScenarioRule
import android.media.MediaMetadataRetriever
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.TextView
import androidx.lifecycle.Lifecycle
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assume.assumeTrue
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.RandomAccessFile
import java.security.KeyStore
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.Rule
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LibraryTest {
    @get:Rule val activity = ActivityScenarioRule(MainActivity::class.java)

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun fixture() = Transfer(UUID.randomUUID().toString(), "Prueba de biblioteca", "",
        Format("WAV", "fixture", true), stage = Stage.DONE, progress = 100, uri = "content://fixture/song",
        extension = "wav")

    private fun wavBytes(seconds: Int = 1): ByteArray {
        val size = 44100 * 2 * seconds
        val wav = ByteBuffer.allocate(44 + size).order(ByteOrder.LITTLE_ENDIAN)
        wav.put("RIFF".toByteArray()).putInt(36 + size).put("WAVEfmt ".toByteArray())
            .putInt(16).putShort(1).putShort(1).putInt(44100).putInt(88200)
            .putShort(2).putShort(16).put("data".toByteArray()).putInt(size)
        return wav.array()
    }

    private fun View.textLabel(value: String): View? {
        if (visibility != View.VISIBLE) return null
        if (this is TextView && text.toString() == value) return this
        if (this is ViewGroup) for (index in childCount - 1 downTo 0)
            getChildAt(index).textLabel(value)?.let { return it }
        return null
    }

    @Test fun trashPreviewPlaysOnlyTheSyntheticWaveAndPausesBeforeConfirmation(): Unit = runBlocking {
        val audio = context.getSystemService(android.media.AudioManager::class.java)
        var idle = false
        activity.scenario.onActivity { idle = PlaybackService.instance?.current == null }
        assumeTrue("Hay otra reproducción en curso", idle && audio?.isMusicActive != true)
        val root = File(context.cacheDir, "preview-test-${UUID.randomUUID()}")
        check(root.mkdir())
        val bytes = wavBytes(seconds = 8)
        lateinit var preview: LibraryPreview
        var confirms = 0
        var attached = false
        try {
            val entry = RecycleBin(root).save(fixture().copy(size = bytes.size.toLong())) { bytes.inputStream() }
            assertEquals("0:08", entry.thumbnail(192).duration)
            activity.scenario.onActivity { screen ->
                preview = LibraryPreview(screen, entry.task, restore = { selected ->
                    assertTrue(screen.isTop(selected.view))
                    confirms++
                    screen.libraryConfirm("Restaurar", "Prueba", "Restaurar") { error("No se debe publicar") }
                }, delete = { error("No se debe eliminar") })
                screen.push(preview.view, preview::dispose)
                attached = true
                preview.start({ entry.data.inputStream() }, { entry.data.inputStream().channel })
            }
            val limit = android.os.SystemClock.elapsedRealtime() + 6_000L
            var playback = false
            while (!playback && android.os.SystemClock.elapsedRealtime() < limit) {
                activity.scenario.onActivity { screen ->
                    playback = preview.view.textLabel("0:08") != null &&
                        (preview.view.findNamed(screen.uiText("Pausar"))?.width ?: 0) > 0
                }
                if (!playback) android.os.SystemClock.sleep(50)
            }
            assertTrue("El WAV no se preparó", playback)
            activity.scenario.onActivity { screen ->
                val panel = preview.view
                val pause = checkNotNull(panel.findNamed(screen.uiText("Pausar")))
                assertEquals(screen.dp(66), pause.width)
                val restore = checkNotNull(panel.textLabel(screen.uiText("Restaurar")))
                assertTrue(restore.performClick())
                assertEquals(1, confirms)
                assertFalse(preview.closeForCommit())
                assertTrue(panel.findNamed(screen.uiText("Reproducir")) != null)
                screen.back()
                assertTrue(screen.isTop(panel))
                assertTrue(panel.findNamed(screen.uiText("Reproducir")) != null)
                assertTrue(PlaybackService.instance?.current == null)
                screen.back()
                assertFalse(preview.closeForCommit())
            }
            assertArrayEquals(bytes, entry.data.readBytes())
        } finally {
            activity.scenario.onActivity { if (attached && it.isTop(preview.view)) it.pop() }
            root.deleteRecursively()
        }
    }

    private fun View.findNamed(description: String): View? {
        if (visibility != View.VISIBLE) return null
        if (contentDescription == description) return this
        if (this is ViewGroup) for (index in childCount - 1 downTo 0)
            getChildAt(index).findNamed(description)?.let { return it }
        return null
    }

    @Test fun privateScreenHidesPinAndLocksOnStop() {
        val id = UUID.randomUUID().toString()
        val root = File(context.cacheDir, "vault-screen-test-$id")
        val alias = "${context.packageName}.vault.screen.test.$id"
        val prefs = "vault-test-tries-$id"
        check(root.mkdir())
        try {
            val config = context.getSharedPreferences(prefs, Context.MODE_PRIVATE)
            val secure = WindowManager.LayoutParams.FLAG_SECURE
            var previous = 0
            activity.scenario.onActivity { screen ->
                previous = screen.window.attributes.flags and secure
                VaultScreen(screen.files, VaultStorage(root, alias), config).show()
                val decor = screen.window.decorView
                assertEquals(secure, screen.window.attributes.flags and secure)
                assertTrue(decor.textLabel(screen.uiText("Crea un PIN de 6 cifras")) != null)
                for (digit in "102938") checkNotNull(decor.textLabel(digit.toString())).performClick()
                assertTrue(decor.textLabel(screen.uiText("Confirma el PIN")) != null)
                assertTrue(decor.textLabel("102938") == null)
            }
            activity.scenario.moveToState(Lifecycle.State.CREATED)
            activity.scenario.moveToState(Lifecycle.State.RESUMED)
            activity.scenario.onActivity { screen ->
                assertTrue(screen.window.decorView.textLabel(screen.uiText("Confirma el PIN")) == null)
                assertEquals(previous, screen.window.attributes.flags and secure)
            }
        } finally {
            root.deleteRecursively()
            context.deleteSharedPreferences(prefs)
            KeyStore.getInstance("AndroidKeyStore").apply {
                load(null)
                if (containsAlias(alias)) deleteEntry(alias)
            }
        }
    }

    @Test fun progressUsesMeasuredBytesAndHandlesMissingFields() {
        val known = checkNotNull(TransferProgress.parse("snap: 24.6%|246|1000|NA|81234.9|downloading"))
        assertEquals(24, known.percent)
        assertEquals(246L, known.downloadedBytes)
        assertEquals(1000L, known.totalBytes)
        assertEquals(81234L, known.bytesPerSecond)
        assertFalse(known.estimated)
        val estimated = checkNotNull(TransferProgress.parse("snap:NA|90|NA|180|NA|downloading"))
        assertEquals(50, estimated.percent)
        assertTrue(estimated.estimated)
        assertEquals(0L, estimated.bytesPerSecond)
        val unknown = checkNotNull(TransferProgress.parse("snap:NA|100|NA|NA|NA|downloading"))
        assertEquals(-1, unknown.percent)
        val finished = checkNotNull(TransferProgress.parse("snap:100%|100|100|NA|123|finished"))
        assertEquals(99, finished.percent)
        assertEquals(0L, finished.bytesPerSecond)
        assertTrue(TransferProgress.parse("arbitrary log") == null)
    }

    @Test fun playlistOrderHistoryAndIsolation() {
        val name = "library-test-${UUID.randomUUID()}"
        try {
            val store = PlaylistStore(context.getSharedPreferences(name, Context.MODE_PRIVATE))
            val a = "content://fixture/a"
            val b = "content://fixture/b"
            val list = store.create("Sesión local")
            assertFalse(store.validName("  sesión local "))
            assertEquals(2, store.add(list, listOf(a, a, b, "https://example.invalid", "file:///private")))
            assertEquals(0, store.add(list, listOf(b)))
            store.rename(list, "Canciones")
            assertEquals("Canciones", store.get(list)?.name)
            store.assign(list, listOf(b, a))
            store.add(FAVORITES, listOf(a))
            store.played(a)
            store.played(b)
            store.played(a)
            assertEquals(listOf(a, b), store.get(HISTORY)?.uris)
            val c = "content://fixture/c"
            store.replace(a, c)
            assertEquals(listOf(b, c), store.get(list)?.uris)
            store.recording = false
            store.played(c)
            assertTrue(store.get(HISTORY)!!.uris.isEmpty())
            store.forget(setOf(c))
            assertTrue(store.get(FAVORITES)!!.uris.isEmpty())
            assertEquals(listOf(b), store.get(list)?.uris)
            store.delete(list)
            assertTrue(store.get(list) == null)
            assertEquals(3, store.shelves().size)
        } finally { context.deleteSharedPreferences(name) }
    }

    @Test fun m3uRoundTripSkipsAmbiguousAndRemoteEntries() {
        val a = fixture().copy(title = "Canción uno", uri = "content://fixture/a")
        val b = fixture().copy(title = "#Tema dos", uri = "content://fixture/b")
        val hidden = fixture().copy(title = "Privada", uri = "content://fixture/private", privateDownload = true)
        val bytes = PlaylistCodec.encode(listOf(b.localName, a.localName))
        val lines = PlaylistCodec.parse(bytes.inputStream())
        val parsed = PlaylistCodec.match(lines + listOf("https://site.invalid/${a.localName}",
            hidden.uri, "content://other/unknown", b.uri), listOf(a, b, hidden))
        assertEquals(listOf(b, a), parsed.matches)
        assertEquals(3, parsed.missing)
        val dup = a.copy(uri = "content://fixture/another")
        assertTrue(PlaylistCodec.match(listOf(a.localName), listOf(a, dup)).matches.isEmpty())
        assertTrue(runCatching { PlaylistCodec.encode(listOf("bad\nname.mp3")) }.isFailure)
    }

    @Test fun ffmpegEditsTagsInScratchWithoutChangingSource(): Unit = runBlocking {
        val engine = context.app.engine
        assumeTrue(engine.canConvert)
        val root = File(context.cacheDir, "tags-test-${UUID.randomUUID()}")
        check(root.mkdir())
        try {
            val wave = File(root, "fixture.wav")
            wave.writeBytes(wavBytes())
            val original = engine.convert(wave, root, "mp3", 128, 0L, 0L)
            val before = original.readBytes()
            val cover = File(root, "cover.jpg")
            val bitmap = android.graphics.Bitmap.createBitmap(48, 48, android.graphics.Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(android.graphics.Color.YELLOW)
            cover.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, it) }
            bitmap.recycle()
            val tags = AudioTags("Prueba 01", "SnapSeal", "Sonido")
            val result = engine.tagAudio(root, original, "mp3", tags, cover, false)
            assertArrayEquals(before, original.readBytes())
            val reader = MediaMetadataRetriever()
            try {
                reader.setDataSource(result.path)
                assertEquals(tags.title, reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE))
                assertEquals(tags.artist, reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST))
                assertEquals(tags.album, reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM))
                assertTrue((reader.embeddedPicture?.size ?: 0) > 0)
            } finally { reader.release() }
        } finally { root.deleteRecursively() }
    }

    @Test fun recycleBinChecksWholeCopyAndRemovesOnlyItsFixture(): Unit = runBlocking {
        val root = File(context.cacheDir, "trash-test-${UUID.randomUUID()}")
        check(root.mkdir())
        try {
            val bin = RecycleBin(root)
            val bytes = ByteArray(170_013) { (it % 127).toByte() }
            val item = fixture().copy(size = bytes.size.toLong(), destination = "content://snapseal.fixture/tree/synthetic")
            val short = runCatching { bin.save(item) { bytes.copyOf(10).inputStream() } }
            assertTrue(short.isFailure)
            assertTrue(bin.list().isEmpty())
            bin.save(item) { bytes.inputStream() }
            val copy = bin.list().single()
            assertTrue(copy.proof().matches(bytes.inputStream().measureCopy(copy.task.size)))
            val corrupt = bytes.copyOf().also { it[45]++ }
            assertFalse(copy.proof().matches(corrupt.inputStream().measureCopy(copy.task.size)))
            assertEquals("", copy.task.uri)
            assertEquals("", copy.task.url)
            assertEquals(item.title, copy.task.title)
            assertEquals(item.destination, copy.task.destination)
            var read = false
            val missing = runCatching {
                context.publishLocal(copy.task, original = true) { read = true; copy.data.inputStream() }
            }
            assertTrue(missing.isFailure)
            assertFalse(read)
            assertEquals(1, bin.list().size)
            assertArrayEquals(bytes, copy.data.readBytes())
            copy.erase()
            assertTrue(bin.list().isEmpty())
        } finally { root.deleteRecursively() }
    }

    @Test fun vaultSealUnlockSeekRotateAndDetectTampering(): Unit = runBlocking {
        val id = UUID.randomUUID().toString()
        val alias = "${context.packageName}.vault.test.$id"
        val root = File(context.cacheDir, "vault-test-$id")
        check(root.mkdir())
        try {
            Log.i("VaultTest", "Creating isolated storage")
            val storage = VaultStorage(root, alias)
            val first = "123456".toCharArray()
            val next = "650948".toCharArray()
            assertFalse(storage.ready)
            storage.create(first)
            Log.i("VaultTest", "Created key and config")
            assertTrue(storage.ready)
            val bytes = ByteArray(1_090_001) { ((37 * it + 13) % 251).toByte() }
            val item = fixture().copy(size = bytes.size.toLong(), destination = "content://snapseal.fixture/tree/synthetic")
            // The downloader only has the public key and a stream, never a PIN or session.
            val writer = VaultStorage(root, alias)
            // Byte length, not the number of characters, determines whether inspect()
            // will accept an envelope. This writer has no session or private key.
            var verified = false
            val tooLong = item.copy(size = 8L, destination = "á".repeat(32_768))
            val invalid = runCatching {
                writer.save(tooLong, onVerified = { verified = true }) { bytes.inputStream(0, 8) }
            }
            assertTrue(invalid.exceptionOrNull() is IllegalStateException)
            assertFalse(verified)
            assertTrue(root.listFiles().orEmpty().none { it.isDirectory })
            val entryId = writer.save(item) { bytes.inputStream() }
            Log.i("VaultTest", "Stored authenticated stream")
            val directory = File(root, entryId)
            assertFalse(File(directory, "info").readBytes().decodeToString().contains(item.title))
            val ciphertext = File(directory, "data")
            assertFalse(ciphertext.readBytes().contentEquals(bytes))
            assertTrue(runCatching { storage.unlock("111111".toCharArray()) }.isFailure)
            Log.i("VaultTest", "Rejected incorrect PIN")
            val session = storage.unlock(first)
            Log.i("VaultTest", "Unlocked storage")
            val record = storage.list(session).entries.single()
            assertEquals(item.title, record.task.title)
            assertEquals(item.destination, record.task.destination)
            assertTrue(record.task.privateDownload)
            assertTrue(record.task.uri.isBlank())
            assertArrayEquals(bytes, record.open().use { it.readBytes() })
            Log.i("VaultTest", "Verified sequential stream")
            val output = ByteArray(128)
            StreamSource(record.seekable()).use { source ->
                Log.i("VaultTest", "Opened seekable channel")
                assertEquals(bytes.size.toLong(), source.getSize())
                Log.i("VaultTest", "Verified channel size")
                val offset = 1_058_112
                assertEquals(90, source.readAt(offset.toLong(), output, 5, 90))
                Log.i("VaultTest", "Read second segment")
                assertArrayEquals(bytes.copyOfRange(offset, offset + 90), output.copyOfRange(5, 95))
                assertEquals(-1, source.readAt(bytes.size.toLong(), output, 0, 1))
                assertEquals(80, source.readAt(10, output, 0, 80))
                assertArrayEquals(bytes.copyOfRange(10, 90), output.copyOfRange(0, 80))
            }
            Log.i("VaultTest", "Verified seeking and EOF")
            val audio = wavBytes()
            val audioId = storage.save(fixture().copy(size = audio.size.toLong()), session) { audio.inputStream() }
            val sample = storage.list(session).entries.single { it.task.id == audioId }
            StreamSource(sample.seekable()).use { stream ->
                val reader = MediaMetadataRetriever()
                try {
                    reader.setDataSource(stream)
                    assertEquals("1000", reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION))
                } finally { reader.release() }
            }
            val row = sample.thumbnail(192)
            assertEquals("0:01", row.duration)
            assertTrue(row.image == null)
            sample.erase()
            Log.i("VaultTest", "Android read a WAV directly from encrypted storage")
            storage.changePin(session, next)
            Log.i("VaultTest", "PIN changed")
            assertTrue(runCatching { storage.unlock(first) }.isFailure)
            val rotated = storage.unlock(next)
            Log.i("VaultTest", "Reopened after rotation")
            val reopened = storage.list(rotated).entries.single()
            assertArrayEquals(bytes, reopened.open().use { it.readBytes() })
            val original = ciphertext.readBytes()
            try {
                RandomAccessFile(ciphertext, "rw").use { it.setLength(bytes.size.toLong() / 2) }
                val truncated = storage.list(rotated)
                assertTrue(truncated.entries.isEmpty())
                assertEquals(1, truncated.unreadable)
                assertTrue(ciphertext.exists())
            } finally { ciphertext.writeBytes(original) }
            assertEquals(1, storage.list(rotated).entries.size)
            RandomAccessFile(ciphertext, "rw").use {
                it.seek(777)
                val value = it.read()
                it.seek(777)
                it.write(value xor 1)
            }
            assertTrue(runCatching { reopened.open().use { it.readBytes() } }.isFailure)
            assertTrue(runCatching { reopened.seekable().use { it.size() } }.isFailure)
            val metadata = File(directory, "info")
            metadata.writeBytes(metadata.readBytes().copyOf(8))
            val bad = storage.list(rotated)
            assertTrue(bad.entries.isEmpty())
            assertEquals(1, bad.unreadable)
            Log.i("VaultTest", "Tampered data and metadata rejected")
        } finally {
            root.deleteRecursively()
            KeyStore.getInstance("AndroidKeyStore").apply {
                load(null)
                if (containsAlias(alias)) deleteEntry(alias)
            }
            Log.i("VaultTest", "Removed test data and alias")
        }
    }
}
