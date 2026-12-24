package org.snapseal.nativeapp

import android.content.Context
import android.content.Intent
import android.widget.EditText
import android.widget.TextView
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.SystemClock
import androidx.core.net.toUri
import androidx.documentfile.provider.DocumentFile
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TransferTest {
    private val inst get() = InstrumentationRegistry.getInstrumentation()
    private val ctx get() = inst.targetContext
    private val queue get() = ctx.app.queue
    private val prefix = "SnapSeal-test-${UUID.randomUUID()}"
    private val flower = "https://interactive-examples.mdn.mozilla.net/media/cc0-videos/flower.mp4"
    private val expected = "0cd83d944a6ca7822b4a8306cecc60a36e859b041f6702c6a1ad9ead78924451"

    private fun eligible() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("transfers") == "true")
        assumeTrue(ctx.prefs.getString("saveTree", "").isNullOrBlank())
        assumeTrue(queue.items.value.none { it.stage == Stage.RUNNING || it.stage == Stage.WAITING })
    }

    private fun own() = queue.items.value.filter { it.title.startsWith(prefix) }

    private fun cleanup() {
        // Only delete the exact URIs returned for the unique fixtures created in this test.
        for (file in own()) {
            if (file.uri.isNotEmpty()) {
                val uri = file.uri.toUri()
                require(uri.scheme == "content" && uri.authority == "media")
                assertEquals(1, ctx.contentResolver.delete(uri, null, null))
            }
            inst.runOnMainSync {
                ctx.playlists.forget(setOf(file.uri))
                queue.remove(file.id)
            }
        }
        assertTrue(own().isEmpty())
        awaitQueueWrites()
    }

    private fun awaitQueueWrites() {
        // The runner may terminate its process immediately after the final
        // test. Flush any asynchronous apply() before yielding to the runner.
        assertTrue(ctx.getSharedPreferences("downloads", Context.MODE_PRIVATE).edit().commit())
    }

    /** Only for interrupted runs. The operator must explicitly pass this
     * test's UUIDs. Never delete a file or an arbitrary queue entry. */
    @Test fun discardMissingFixtures() {
        val input = InstrumentationRegistry.getArguments().getString("missingFixtures")
        assumeTrue(!input.isNullOrBlank())
        val names = input!!.split(',').map { value ->
            val uuid = UUID.fromString(value)
            require(uuid.toString() == value)
            "SnapSeal-test-$uuid-"
        }
        val targets = queue.items.value.filter { file ->
            names.any { file.title.startsWith(it) } && file.stage == Stage.DONE &&
                file.url == flower && file.size == 1_128_375L && !file.privateDownload
        }
        assertEquals(names.size, targets.size)
        for (row in targets) {
            val uri = row.uri.toUri()
            require(uri.scheme == "content" && uri.authority == "media")
            val count = ctx.contentResolver.query(uri, arrayOf("_id"), null, null, null)?.use { it.count }
            assertEquals(0, count)
        }
        inst.runOnMainSync {
            for (file in targets) {
                require(queue.items.value.single { it.id == file.id } == file)
                queue.remove(file.id)
            }
        }
        awaitQueueWrites()
    }

    private fun sha(uri: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        ctx.contentResolver.openInputStream(Uri.parse(uri))!!.use { input ->
            val buffer = ByteArray(65536)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private suspend fun until(file: Transfer, predicate: (Transfer) -> Boolean): Transfer = withTimeout(95000) {
        val task = queue.items.first { list ->
            list.any { it.id == file.id && (it.stage == Stage.ERROR || predicate(it)) }
        }.single { it.id == file.id }
        assertNotEquals(task.error, Stage.ERROR, task.stage)
        task
    }

    @Test fun downloadForSharingWaitsForFinalActionAndReusesTheFinishedCopy(): Unit = runBlocking {
        eligible()
        assumeTrue(ctx.publicFixtureWifi())
        val settings = ctx.prefs
        val keys = listOf("notifyComplete", "attachMetadata", "sourceHistory", "rememberQuality")
        val saved = keys.associateWith { if (settings.contains(it)) settings.getBoolean(it, false) else null }
        val chosen = "$prefix-share"
        try {
            settings.edit().putBoolean("notifyComplete", false).putBoolean("attachMetadata", false)
                .putBoolean("sourceHistory", true).putBoolean("rememberQuality", false).commit()
            val info = ctx.app.engine.inspect(flower)
            val post = info.clip.copy(title = chosen)
            ActivityScenario.launch(MainActivity::class.java).use { screen ->
                screen.onActivity { a ->
                    a.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    a.choose(flower, false, info.copy(clip = post), 0, true, ctx.app.engine::inspectWithPreview)
                    assertNotNull(a.controlNamed(chosen))
                    a.press(a.uiText("Descargar y compartir"))
                }
                val task = withTimeout(10000) { queue.items.first { own().isNotEmpty() }.first { it.title == chosen } }
                val result = until(task) { it.stage == Stage.DONE }
                assertEquals(expected, sha(result.uri))
                inst.waitForIdleSync()
                screen.onActivity { a ->
                    assertNotNull(a.controlNamed(a.uiText("Listo para compartir")))
                    assertNotNull(a.controlNamed(a.uiText("Compartir archivo")))
                    a.back()
                    a.onlineShare(post, false)
                    assertNotNull(a.controlNamed(a.uiText("Compartir archivo")))
                    assertNotNull(a.controlNamed(a.uiText("Compartir enlace")))
                    a.back()
                }
                assertEquals(1, own().size)
            }
        } finally {
            settings.edit().apply {
                saved.forEach { (key, value) -> if (value == null) remove(key) else putBoolean(key, value) }
            }.commit()
            cleanup()
        }
    }

    @Test fun batchResolvesPublicTitleWithoutReplacingEditedNames(): Unit = runBlocking {
        eligible()
        val settings = ctx.prefs
        val booleans = listOf("notifyComplete", "attachMetadata")
            .associateWith { if (settings.contains(it)) settings.getBoolean(it, false) else null }
        val last = settings.getString("batchQuality", null)
        val batch = batchFormats(ctx.app.engine.canConvert).first { it.label == "Hasta 720p" }
        val input = Clip(flower, "clip", automaticName = true)
        val name = "$prefix-batch"
        try {
            settings.edit().putBoolean("notifyComplete", false).putBoolean("attachMetadata", false).commit()
            ActivityScenario.launch(MainActivity::class.java).use { screen ->
                screen.onActivity { a ->
                    a.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    a.batchLinks(listOf(input))
                }
                ctx.inScratch { directory ->
                    var title: String? = null
                    val samples = mutableListOf<TransferProgress>()
                    val file = ctx.app.engine.save(flower, batch, directory, { title = it }) { samples.add(it) }
                    assertEquals(expected, MessageDigest.getInstance("SHA-256").digest(file.readBytes())
                        .joinToString("") { "%02x".format(it) })
                    assertTrue("Título del proveedor", title?.startsWith("flower", ignoreCase = true) == true)
                    assertTrue("Progreso del lote", samples.any { it.downloadedBytes > 0 })
                }
                screen.onActivity { a ->
                    a.press(a.uiFormat("Cambiar nombre de {0}", input.title))
                    val field = checkNotNull(a.window.decorView.match {
                        it is EditText && it.hint == a.uiText("Nombre del archivo")
                    } as? EditText)
                    field.setText(name)
                    a.press(a.uiText("Guardar"))
                }
                delay(350)
                screen.onActivity { a ->
                    assertNotNull(a.controlNamed(name))
                    a.press(a.uiText("Descargar (1)"))
                }
                delay(420)
                screen.onActivity { a ->
                    a.press(a.uiText(batch.label))
                }
                delay(250)
                screen.onActivity { a ->
                    assertTrue(checkNotNull(a.controlNamed(a.uiText(batch.label))).isLaidOut)
                    assertNotNull(a.controlNamed(a.uiText("1 elemento disponible")))
                    if (InstrumentationRegistry.getArguments().getString("screenshots") == "true")
                        a.captureTestView("batch_quality")
                    a.press(a.uiText("Descargar (1)"))
                }
                val task = withTimeout(6000) { queue.items.first { own().isNotEmpty() }.first { it.title == name } }
                val result = until(task) { it.stage == Stage.DONE }
                assertFalse(result.automaticName)
                assertEquals(name, result.title)
                assertEquals(expected, sha(result.uri))
                screen.onActivity { a -> a.select(1) }
            }
        } finally {
            val edit = settings.edit()
            for ((key, value) in booleans) if (value == null) edit.remove(key) else edit.putBoolean(key, value)
            if (last == null) edit.remove("batchQuality") else edit.putString("batchQuality", last)
            edit.commit()
            cleanup()
        }
    }

    @Test fun duplicateTitleAndFormatShowAnExplicitChoice(): Unit = runBlocking {
        eligible()
        val media = ctx.app.engine.inspect(flower)
        val format = media.formats.first { !it.audio }
        val clip = media.clip.copy(title = "$prefix-duplicate")
        val settings = ctx.prefs
        val notify = settings.getBoolean("notifyComplete", true)
        val hasNotify = settings.contains("notifyComplete")
        try {
            settings.edit().putBoolean("notifyComplete", false).commit()
            ActivityScenario.launch(MainActivity::class.java).use { screen ->
                screen.onActivity { queue.addAll(listOf(clip), format) }
                val completed = until(own().single()) { it.stage == Stage.DONE }
                assertEquals(expected, sha(completed.uri))
                screen.onActivity {
                    val confirm = it.pill("Comprobar") {}
                    it.sheet(it.column(), confirm)
                    it.requestTransfer(listOf(clip), format, false, confirm)
                }
                var visible = false
                val deadline = SystemClock.elapsedRealtime() + 6000
                while (!visible && SystemClock.elapsedRealtime() < deadline) {
                    delay(80)
                    screen.onActivity { visible = it.controlNamed("El archivo ya existe") != null }
                }
                assertTrue("No se mostró la decisión de duplicados", visible)
                screen.onActivity {
                    assertNotNull(it.controlNamed("Ver"))
                    assertNotNull(it.controlNamed("Descargar de nuevo"))
                    it.press(it.uiFormat("Mostrar {0} en Mis archivos", completed.title))
                }
                delay(400)
                screen.onActivity { assertNotNull(it.controlNamed(completed.title)) }
                assertEquals(listOf(completed.id), own().map { it.id })
            }
        } finally {
            cleanup()
            val edit = settings.edit()
            if (hasNotify) edit.putBoolean("notifyComplete", notify) else edit.remove("notifyComplete")
            edit.commit()
        }
    }

    @Test fun networkJobResumesPendingFileAndLeavesManualPauseIntact(): Unit = runBlocking {
        eligible()
        val policy = ctx.prefs
        val before = policy.getBoolean("notifyComplete", true)
        val hasNotify = policy.contains("notifyComplete")
        ActivityScenario.launch(MainActivity::class.java).use { screen ->
            val downloader = ctx.app.engine
            val video = downloader.inspect(flower).formats.first { !it.audio }
            val first = Transfer(UUID.randomUUID().toString(), "$prefix-paused", flower, video)
            val second = Transfer(UUID.randomUUID().toString(), "$prefix-scheduled", flower, video)
            try {
                policy.edit().putBoolean("notifyComplete", false).commit()
                screen.onActivity {
                    // Model a loss of network at enqueue time. Never change the phone's network.
                    queue.enqueue(listOf(first, second), "Esperando la red")
                    assertTrue(own().all { it.stage == Stage.WAITING && it.waitingForNetwork })
                    queue.pause(first.id)
                    assertFalse(own().first { it.id == first.id }.waitingForNetwork)
                }
                val completed = until(second) { it.stage == Stage.DONE }
                val paused = own().first { it.id == first.id }
                assertEquals(Stage.PAUSED, paused.stage)
                assertTrue(paused.error.isEmpty())
                assertFalse(completed.waitingForNetwork)
                assertEquals(expected, sha(completed.uri))
            } finally {
                cleanup()
                val restore = policy.edit()
                if (hasNotify) restore.putBoolean("notifyComplete", before) else restore.remove("notifyComplete")
                restore.commit()
            }
        }
    }

    @Test fun twoSimultaneousFilesPauseResumeAndVerifyHashes(): Unit = runBlocking {
        eligible()
        ActivityScenario.launch(MainActivity::class.java).use { activity ->
            val settings = ctx.prefs
            val previous = listOf("parallel", "limitKiB").associateWith { settings.getInt(it, -1) }
            val before = settings.getBoolean("notifyComplete", true)
            val hasNotify = settings.contains("notifyComplete")
            try {
                val media = ctx.app.engine.inspect(flower)
                val video = media.formats.first { !it.audio }
                val second = "$flower?fixture=2"
                settings.edit().putInt("parallel", 2).putInt("limitKiB", 256).putBoolean("notifyComplete", false).commit()
                activity.onActivity {
                    queue.addAll(listOf(Clip(flower, "$prefix-a"), Clip(second, "$prefix-b")), video)
                    it.select(1)
                }
                val tasks = own()
                assertEquals(2, tasks.size)
                withTimeout(30000) { queue.items.first { own().count { it.stage == Stage.RUNNING } == 2 } }
                val first = tasks.first()
                val live = until(first) { (it.sample?.downloadedBytes ?: 0) > 0 }
                val sample = checkNotNull(live.sample)
                assertTrue(sample.downloadedBytes <= sample.totalBytes || sample.totalBytes == 0L)
                activity.onActivity { queue.pause(first.id) }
                assertEquals(Stage.PAUSED, own().single { it.id == first.id }.stage)
                delay(400)
                activity.onActivity { queue.resume(first.id) }
                for (entry in tasks) {
                    val final = until(entry) { it.stage == Stage.DONE }
                    assertEquals(1128375L, final.size)
                    assertEquals("mp4", final.extension)
                    assertEquals(expected, sha(final.uri))
                }
                val file = own().first()
                val data = ctx.localMetadata(file)
                assertTrue(data.durationMs > 1000)
                assertTrue(data.dimensions.isNotBlank())
                val mp3 = ctx.convertAudio(file, "$prefix-c", "mp3", 192, Cut(500, 1700))
                assertTrue(ctx.localMetadata(mp3).durationMs in 1150L..1400L)
                assertEquals(expected, sha(file.uri))
            } finally {
                val restore = settings.edit()
                previous.forEach { (key, value) -> if (value < 0) restore.remove(key) else restore.putInt(key, value) }
                if (hasNotify) restore.putBoolean("notifyComplete", before) else restore.remove("notifyComplete")
                restore.commit()
                cleanup()
            }
        }
    }

    @Test fun shareToLibraryEndToEnd(): Unit = runBlocking {
        eligible()
        assumeTrue(queue.items.value.none { it.stage != Stage.DONE })
        assumeTrue(queue.unread.value == 0)
        var playerOccupied = true
        inst.runOnMainSync { playerOccupied = PlaybackService.instance?.current != null }
        assumeTrue(!playerOccupied)
        val settings = ctx.prefs
        val booleans = listOf("rememberQuality", "notifyComplete", "attachMetadata")
            .associateWith { if (settings.contains(it)) settings.getBoolean(it, false) else null }
        val rate = settings.getInt("limitKiB", -1)
        val title = "$prefix-ui"
        val share = Intent(ctx, MainActivity::class.java).setAction(Intent.ACTION_SEND)
            .setType("text/plain").putExtra(Intent.EXTRA_TEXT, flower)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            val edits = settings.edit().putInt("limitKiB", 128)
            booleans.keys.forEach { edits.putBoolean(it, false) }
            edits.commit()
            ActivityScenario.launch<MainActivity>(share).use { scenario ->
                suspend fun waitUi(label: String, check: (MainActivity) -> Boolean) {
                    val until = SystemClock.elapsedRealtime() + 35000L
                    var found = false
                    while (!found && SystemClock.elapsedRealtime() < until) {
                        delay(70)
                        scenario.onActivity { found = check(it) }
                    }
                    assertTrue("No apareció $label", found)
                }
                fun visible(label: String): (MainActivity) -> Boolean =
                    { activity -> activity.controlNamed(activity.uiText(label)) != null }
                try {
                    waitUi("formato", visible("Cambiar nombre"))
                    assertTrue(own().isEmpty())
                    scenario.onActivity {
                        it.press(it.uiText("Cambiar nombre"))
                        val input = it.window.decorView.match { v -> v is EditText &&
                            v.hint.toString() == it.uiText("Nombre del archivo") } as EditText
                        input.setText(title)
                        it.press(it.uiText("Guardar"))
                        assertNotNull(it.controlNamed(title))
                        val download = it.uiText("Descargar")
                        val button = it.window.decorView.match { v ->
                            v is TextView && v.isClickable && v.isEnabled &&
                                (v.text == download || v.text.startsWith("$download  ·"))
                        }
                        assertTrue(checkNotNull(button).performClick())
                    }
                    waitUi("cola", visible("Pausar"))
                    val item = own().single()
                    until(item) { (it.sample?.downloadedBytes ?: 0) in 1..800000 }
                    scenario.onActivity { it.press(it.uiText("Pausar")) }
                    waitUi("pausa", visible("Continuar"))
                    assertEquals(Stage.PAUSED, own().single().stage)
                    scenario.onActivity {
                        it.press(it.uiText("Continuar"))
                        it.back()
                        it.press(it.uiText("Descargar"))
                    }
                    val finished = until(item) { it.stage == Stage.DONE }
                    assertEquals(expected, sha(finished.uri))
                    waitUi("contador", visible("1 descarga nueva"))
                    scenario.onActivity { it.press(it.uiText("Reproducir")) }
                    waitUi("archivo") { it.controlNamed(title) != null && queue.unread.value == 0 }
                    scenario.onActivity { it.press(title) }
                    waitUi("reproducción del archivo") {
                        val service = PlaybackService.instance
                        service?.current?.local?.uri == finished.uri && service.player.currentPosition > 100L
                    }
                } finally {
                    scenario.onActivity {
                        if (PlaybackService.instance?.current?.local?.title == title) it.playback.stop()
                    }
                }
            }
        } finally {
            val restore = settings.edit()
            if (rate < 0) restore.remove("limitKiB") else restore.putInt("limitKiB", rate)
            for ((key, value) in booleans)
                if (value == null) restore.remove(key) else restore.putBoolean(key, value)
            restore.commit()
            cleanup()
        }
    }

    @Test fun savedStatusesUseOnlyTheSelectedDirectory(): Unit = runBlocking {
        eligible()
        ActivityScenario.launch(MainActivity::class.java).use {
            try {
                ctx.inScratch { dir ->
                    val media = File(dir, "Media").apply { mkdir() }
                    val root = File(media, ".Statuses").apply { mkdir() }
                    File(media, "outside.png").writeBytes(byteArrayOf(1, 2))
                    File(root, ".nomedia").writeText("")
                    File(root, "ignore.txt").writeText("Not media")
                    val file = File(root, "$prefix.png")
                    val bitmap = Bitmap.createBitmap(64, 40, Bitmap.Config.ARGB_8888)
                    bitmap.eraseColor(yellow)
                    file.outputStream().use { out -> bitmap.compress(Bitmap.CompressFormat.PNG, 100, out) }
                    bitmap.recycle()
                    assertTrue(DocumentFile.fromFile(dir).statusFolder() == null)
                    val items = statusItems(DocumentFile.fromFile(media))
                    assertEquals(1, items.size)
                    assertTrue(items.first().image)
                    val status = ctx.copySharedItem(items.first())
                    assertEquals(file.length(), status.size)
                    assertEquals(sha(items.first().uri), sha(status.uri))
                    assertTrue(file.exists())
                }
            } finally { cleanup() }
        }
    }

    @Test fun audioCutChecksAllEncoders(): Unit = runBlocking {
        eligible()
        ActivityScenario.launch(MainActivity::class.java).use {
            try {
                ctx.inScratch { dir ->
                    val file = File(dir, "silent.wav")
                    val n = 48000 * 2 * 4
                    file.writeBytes(ByteBuffer.allocate(44 + n).order(ByteOrder.LITTLE_ENDIAN)
                        .put("RIFF".toByteArray()).putInt(n + 36).put("WAVEfmt ".toByteArray()).putInt(16)
                        .putShort(1).putShort(1).putInt(48000).putInt(96000).putShort(2).putShort(16)
                        .put("data".toByteArray()).putInt(n).array())
                    val initial = file.readBytes()
                    val task = Transfer("silent", "Prueba", "", Format("WAV", "", true),
                        Stage.DONE, uri = Uri.fromFile(file).toString(), size = file.length(), extension = "wav")
                    val failures = mutableListOf<String>()
                    for (codec in listOf("mp3", "m4a", "opus")) {
                        try {
                            val output = ctx.convertAudio(task, "$prefix-$codec", codec, 128, Cut(700, 2700))
                            val duration = ctx.localMetadata(output).durationMs
                            if (duration !in 1920L..2150L) failures.add("$codec duration $duration")
                            if (output.extension != codec) failures.add("$codec container")
                        } catch (e: Exception) {
                            failures.add("$codec ${e.userMessage()}")
                        }
                    }
                    assertArrayEquals(initial, file.readBytes())
                    assertTrue(failures.joinToString(", "), failures.isEmpty())
                }
            } finally { cleanup() }
        }
    }
}
