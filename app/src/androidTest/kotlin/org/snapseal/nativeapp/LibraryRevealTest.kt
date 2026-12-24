package org.snapseal.nativeapp

import android.graphics.Bitmap
import android.graphics.Color
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.ListView
import androidx.core.content.FileProvider
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LibraryRevealTest {
    @get:Rule val activity = ActivityScenarioRule(MainActivity::class.java)

    private fun list(view: View): ListView? {
        if (view is ListView) return view
        if (view is ViewGroup) for (i in 0 until view.childCount) {
            list(view.getChildAt(i))?.let { return it }
        }
        return null
    }

    @Test fun revealClearsFilterAndFindsTheExactUriEvenWithIdenticalNames() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.cacheDir, "sharing")
        val folder = File(root, "library-reveal-${UUID.randomUUID()}")
        check(folder.canonicalFile.parentFile == root.canonicalFile && folder.mkdirs())
        try {
            val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
            val rows = try {
                bitmap.eraseColor(Color.BLUE)
                (0 until 64).map { index ->
                    val file = File(folder, "sample-$index.png")
                    file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                    val uri = FileProvider.getUriForFile(context, "${context.packageName}.apk", file)
                    Transfer(UUID.randomUUID().toString(), "Mismo nombre", "", Format("PNG", "local", false),
                        stage = Stage.DONE, uri = uri.toString(), size = file.length(), extension = "png")
                }
            } finally { bitmap.recycle() }
            val target = rows[36]
            lateinit var screen: LibraryPage
            activity.scenario.onActivity { host ->
                // Exercise the same screen as Library.revealFile without writing a single real queue row.
                screen = LibraryPage(host.files, { "Fixture" }, { rows })
                screen.show()
                screen.selectKind(2)
                assertFalse(screen.revealFile(target.copy(stage = Stage.RUNNING)))
                assertFalse(screen.revealFile(target.copy(privateDownload = true)))
                assertFalse(screen.revealFile(target.copy(uri = "content://fixture/missing")))
                assertTrue(screen.revealFile(target))
            }
            var found = false
            val timeout = SystemClock.elapsedRealtime() + 5000L
            while (!found && SystemClock.elapsedRealtime() < timeout) {
                activity.scenario.onActivity {
                    val list = checkNotNull(list(screen.view))
                    val first = list.firstVisiblePosition
                    found = list.isShown && list.childCount > 0 && first > 0 &&
                        (list.getItemAtPosition(first) as? Transfer)?.uri == target.uri
                }
                if (!found) SystemClock.sleep(50)
            }
            assertTrue("The requested synthetic URI was not scrolled into view", found)
            activity.scenario.onActivity { it.back() }
            assertTrue(folder.listFiles().orEmpty().size == rows.size)
        } finally {
            folder.deleteRecursively()
        }
    }
}
