package org.snapseal.nativeapp

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
import androidx.core.net.toUri
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ShareTest {
    private val inst get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = inst.targetContext
    private fun ActivityScenario<MainActivity>.waitFor(text: String) {
        val timeout = SystemClock.elapsedRealtime() + 8000
        var found = false
        while (!found && SystemClock.elapsedRealtime() < timeout) {
            SystemClock.sleep(80)
            onActivity { found = it.controlNamed(text) != null }
        }
        assertTrue(text, found)
    }

    @Test fun shareTextListAndClipDataInOneSelection() {
        val first = "https://example.org/video-a.mp4"
        val second = "https://example.org/video-b.mp4"
        val third = "https://example.org/video-c.mp4"
        val send = Intent(context, MainActivity::class.java).setAction(Intent.ACTION_SEND_MULTIPLE)
            .setType("text/plain").putCharSequenceArrayListExtra(Intent.EXTRA_TEXT,
                arrayListOf<CharSequence>("Uno $first", "Dos $second", "https://example.org/private/hidden"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        send.clipData = android.content.ClipData.newPlainText("SnapSeal", first).apply {
            addItem(android.content.ClipData.Item(Uri.parse("content://invalid/private")))
            addItem(android.content.ClipData.Item(Uri.parse(third)))
            addItem(android.content.ClipData.Item("https://example.org/x?access_token=sample"))
        }
        assertEquals(listOf(first, second, third), send.sharedLinks())
        val before = context.app.queue.items.value.map { it.id }
        ActivityScenario.launch<MainActivity>(send).use { s ->
            s.waitFor(context.getString(R.string.batch_count, 3, 3))
            s.onActivity { a ->
                a.press(a.uiText("Desmarcar todo"))
                assertNotNull(a.controlNamed(a.getString(R.string.batch_count, 0, 3)))
                a.press(a.uiText("Seleccionar todo"))
                a.press(a.uiText("Cancelar selección"))
                assertEquals(before, context.app.queue.items.value.map { it.id })
            }
        }
    }

    @Test fun textInputIsBoundedAndNeverReadsContentUris() {
        val payload = Intent(Intent.ACTION_SEND).setType("text/plain")
        payload.putExtra(Intent.EXTRA_TEXT, (0..290).joinToString(" ") { "https://example.org/$it" })
        assertEquals(250, payload.sharedLinks().size)
        payload.putExtra(Intent.EXTRA_TEXT, " ".repeat(65512) + "https://example.org/cropped.mp4")
        assertTrue(payload.sharedLinks().isEmpty())
        payload.putExtra(Intent.EXTRA_TEXT, "file:///bad https://example.org/login https://127.0.0.1/x")
        assertTrue(payload.sharedLinks().isEmpty())
        val url = "https://example.org/watch?v=123"
        assertEquals(listOf(url), Intent(Intent.ACTION_VIEW, url.toUri()).sharedLinks())
    }

    @Test fun viewAndShareMultipleTemporaryImages(): Unit = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("transfers") == "true")
        assumeTrue(context.prefs.getString("saveTree", "").isNullOrEmpty())
        val prefix = "SnapSeal-share-${UUID.randomUUID()}"
        val queue = context.app.queue
        val originalIds = queue.items.value.map { it.id }
        try {
            val photos = context.inScratch { dir ->
                listOf(yellow, blackInk).mapIndexed { i, color ->
                    val file = File(dir, "$i.png")
                    val image = Bitmap.createBitmap(120, 80, Bitmap.Config.ARGB_8888)
                    image.eraseColor(color)
                    file.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    image.recycle()
                    context.importOutput("$prefix-$i", file, false)
                }
            }
            val view = Intent(context, MainActivity::class.java).setAction(Intent.ACTION_VIEW)
                .setDataAndType(photos.first().uri.toUri(), "image/png")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            ActivityScenario.launch<MainActivity>(view).use { s ->
                s.waitFor(photos.first().title)
                s.onActivity {
                    assertNotNull(it.controlNamed("Compartir"))
                    assertNull(it.controlNamed("Imagen siguiente"))
                    it.back()
                }
            }
            val send = Intent(context, MainActivity::class.java).setAction(Intent.ACTION_SEND_MULTIPLE)
                .setType("image/png").putParcelableArrayListExtra(Intent.EXTRA_STREAM,
                    ArrayList(photos.map { it.uri.toUri() }))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            ActivityScenario.launch<MainActivity>(send).use { s ->
                s.waitFor("2 archivos")
                s.onActivity {
                    assertNotNull(it.controlNamed("Guardar en la bóveda"))
                    assertNotNull(it.controlNamed("Ver imágenes"))
                    assertNotNull(it.controlNamed("Guardar en Mis archivos"))
                    assertNull(it.controlNamed("Convertir y cortar audio"))
                    it.back()
                }
            }
            for (file in photos) {
                assertEquals(file.size, context.contentResolver.openInputStream(file.uri.toUri())!!.use { it.readBytes().size.toLong() })
            }
        } finally {
            for (task in queue.items.value.filter { it.title.startsWith(prefix) }) {
                val uri = task.uri.toUri()
                require(uri.scheme == "content" && uri.authority == "media")
                assertEquals(1, context.contentResolver.delete(uri, null, null))
                inst.runOnMainSync { queue.remove(task.id) }
            }
            assertEquals(originalIds, queue.items.value.map { it.id })
        }
    }

    @Test fun untrustedSharesAndBannerDoNotStartNetworkRequests() {
        val ctx = context
        val before = ctx.app.queue.items.value.map { it.id }
        val send = Intent(ctx, MainActivity::class.java).setAction(Intent.ACTION_SEND).setType("video/mp4")
            .putExtra(Intent.EXTRA_STREAM, Uri.parse("file:///sdcard/invalid.mp4"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ActivityScenario.launch<MainActivity>(send).use { s ->
            s.onActivity { owner ->
                assertNotNull(owner.controlNamed("SnapSeal"))
                assertNull(owner.controlNamed("Guardar en la bóveda"))
                val container = android.widget.FrameLayout(owner)
                val banner = ClipboardBanner(owner, container)
                banner.present("file:///sdcard/invalid.mp4")
                assertEquals(0, container.childCount)
                banner.present("https://example.org/login?access_token=sample")
                assertEquals(0, container.childCount)
                banner.present("https://example.org/video.mp4")
                assertEquals(1, container.childCount)
                banner.clear()
                assertEquals(0, container.childCount)
                assertEquals(before, ctx.app.queue.items.value.map { it.id })
            }
        }
    }
}
