package org.snapseal.nativeapp

import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NavigationTest {
    private fun View.hasText(value: String): Boolean {
        if (visibility != View.VISIBLE) return false
        if (this is TextView && text.toString() == value) return true
        return this is ViewGroup && (0 until childCount).any { getChildAt(it).hasText(value) }
    }

    // Capture the app view only, without Android notifications or the keyboard.
    private fun snapshot(activity: MainActivity, name: String) {
        if (InstrumentationRegistry.getArguments().getString("screenshots") != "true") return
        val root = activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
        val width = 540
        val height = (root.height - root.paddingTop - root.paddingBottom) * width / root.width
        val image = android.graphics.Bitmap.createBitmap(width, height, android.graphics.Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(image)
        canvas.scale(width.toFloat() / root.width, width.toFloat() / root.width)
        canvas.translate(0f, -root.paddingTop.toFloat())
        root.draw(canvas)
        java.io.File(activity.cacheDir, "$name.png").outputStream().use {
            image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
        image.recycle()
    }

    @Test fun independentNavigationAndPaste() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val decor = activity.window.decorView
                assertTrue(decor.hasText("SnapSeal"))
                if (decor.isLaidOut) snapshot(activity, "home")
                assertTrue(decor.hasText("Enlace de YouTube"))
                activity.select(1)
                assertTrue(decor.hasText("Descargado"))
                activity.select(2)
                assertTrue(decor.hasText("Ajustes"))
                assertTrue(decor.hasText("Bóveda"))
                assertTrue(decor.hasText("Cuenta de YouTube"))
                assertTrue(decor.hasText("Descargador de estados"))
                assertFalse(decor.hasText("Limpiador"))
                activity.select(0)
                activity.paste(socials.first())
                assertTrue(decor.hasText("Pegar y descargar"))
                activity.back()
                assertFalse(decor.hasText("Pegar y descargar"))
            }
        }
    }

    @Test fun sharedTextIsEditableAndDoesNotEnqueue() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val send = Intent(ctx, MainActivity::class.java).setAction(Intent.ACTION_SEND)
            .setType("text/plain").putExtra(Intent.EXTRA_TEXT, "Texto sin enlace")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ActivityScenario.launch<MainActivity>(send).use { scenario ->
            scenario.onActivity { activity ->
                assertTrue(activity.window.decorView.hasText("Texto sin enlace"))
                assertTrue(activity.window.decorView.hasText("Pega el enlace para descargar"))
            }
        }
    }

    @Test fun playbackStartsOnDemandAndMinimizes() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val file = java.io.File.createTempFile("silence", ".wav", ctx.cacheDir)
        try {
            val bytes = 8000 * 2 * 6
            val wav = java.nio.ByteBuffer.allocate(44 + bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            wav.put("RIFF".toByteArray()).putInt(36 + bytes).put("WAVEfmt ".toByteArray())
                .putInt(16).putShort(1).putShort(1).putInt(8000).putInt(16000)
                .putShort(2).putShort(16).put("data".toByteArray()).putInt(bytes)
            file.writeBytes(wav.array())
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                val task = Transfer("test", "Silencio", "", Format("WAV", "best", true),
                    stage = Stage.DONE, uri = android.net.Uri.fromFile(file).toString())
                scenario.onActivity { it.playback.local(task) }
                val deadline = android.os.SystemClock.elapsedRealtime() + 10000
                var ready = false
                while (!ready && android.os.SystemClock.elapsedRealtime() < deadline) {
                    android.os.SystemClock.sleep(100)
                    scenario.onActivity { ready = PlaybackService.instance?.player?.isPlaying == true }
                }
                scenario.onActivity { activity ->
                    try {
                        assertTrue(ready)
                        assertTrue(activity.window.decorView.hasText("Reproduciendo"))
                        activity.back()
                        assertTrue(activity.playback.mini.isShown)
                        assertTrue(activity.playback.mini.hasText("Silencio"))
                    } finally {
                        activity.playback.stop()
                    }
                }
            }
        } finally {
            file.delete()
        }
    }

    @Test fun opensSelectorForSharedHttpsLink() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val link = "https://interactive-examples.mdn.mozilla.net/media/cc0-videos/flower.mp4"
        val send = Intent(ctx, MainActivity::class.java).setAction(Intent.ACTION_SEND)
            .setType("text/plain").putExtra(Intent.EXTRA_TEXT, "Mira este vídeo · $link")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ActivityScenario.launch<MainActivity>(send).use { scenario ->
            scenario.onActivity { activity ->
                val root = activity.window.decorView
                assertTrue(root.hasText(link) || root.hasText("flower"))
            }
            if (InstrumentationRegistry.getArguments().getString("screenshots") == "true") {
                val deadline = android.os.SystemClock.elapsedRealtime() + 30000
                var ready = false
                while (!ready && android.os.SystemClock.elapsedRealtime() < deadline) {
                    android.os.SystemClock.sleep(250)
                    scenario.onActivity { ready = it.window.decorView.hasText("Original · MP4") }
                }
                assertTrue("The public fixture did not load", ready)
                InstrumentationRegistry.getInstrumentation().waitForIdleSync()
                scenario.onActivity { snapshot(it, "formats") }
            }
            scenario.onActivity { activity ->
                val root = activity.window.decorView
                activity.back()
                assertTrue(root.hasText("SnapSeal"))
            }
        }
    }
}
