package org.snapseal.nativeapp

import android.os.SystemClock
import android.widget.EditText
import android.widget.ListView
import android.widget.TextView
import androidx.core.content.FileProvider
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LibrarySearchDeviceTest {
    @get:Rule val activity = ActivityScenarioRule(MainActivity::class.java)

    private fun awaitResult(label: String, check: (MainActivity) -> Boolean) {
        val end = SystemClock.elapsedRealtime() + 5000
        var ready = false
        while (!ready && SystemClock.elapsedRealtime() < end) {
            activity.scenario.onActivity { ready = check(it) }
            if (!ready) SystemClock.sleep(50)
        }
        assertTrue(label, ready)
    }

    @Test fun rapidInputSectionsAndClearOnSyntheticSourcesOnly() {
        lateinit var screen: LibraryPage
        lateinit var search: EditText
        lateinit var files: List<Transfer>
        var reads = 0
        activity.scenario.onActivity { host ->
            val fixture = UUID.randomUUID().toString()
            fun file(index: Int, title: String, ext: String): Transfer {
                // Unique, absent files under the app's test-safe cache. No grants or personal data.
                val path = File(host.cacheDir, "sharing/$fixture-$index.$ext")
                val uri = FileProvider.getUriForFile(host, "${host.packageName}.apk", path)
                return Transfer("$fixture-$index", title, "", Format(ext, "local", ext == "mp3"),
                    stage = Stage.DONE, uri = uri.toString(), extension = ext)
            }
            files = listOf(file(0, "Canción A", "png"), file(1, "Canción B", "mp4"),
                file(2, "Canción C", "mp3"), file(3, "Canción D", "mp3").copy(privateDownload = true),
                file(4, "Anterior", "mp4"))
            screen = LibraryPage(host.files, { "Fixture" }, { reads++; files }, searching = true)
            screen.show()
            search = screen.view.match { it is EditText } as EditText
            assertEquals(0, reads)
            search.setText("Anterior")
            search.setText("CAN")
            search.setText("cancion")
        }
        awaitResult("Grouped list for latest query") {
            val list = screen.view.match { it is ListView } as? ListView ?: return@awaitResult false
            val adapter = list.adapter
            val positions = 0 until adapter.count
            val results = positions.mapNotNull { adapter.getItem(it) }
            if (results.size != 6) return@awaitResult false
            assertEquals(listOf("Música", "Vídeo", "Otros"), results.filterIsInstance<LibraryHeading>().map { it.name })
            assertEquals(listOf(files[2], files[1], files[0]), results.filterIsInstance<Transfer>())
            for (position in positions) if (adapter.getItem(position) is LibraryHeading)
                assertFalse(adapter.isEnabled(position))
            true
        }
        activity.scenario.onActivity { search.setText("inexistente") }
        awaitResult("Empty state with explicit online action") { host ->
            val expected = host.uiFormat("Sin resultados. Buscar «{0}» en línea", "inexistente")
            screen.view.match { it is TextView && it.text.toString() == expected && it.isClickable } != null
        }
        activity.scenario.onActivity { host ->
            val before = reads
            search.setText("")
            assertEquals(before, reads)
            assertNull(screen.view.match { it is ListView })
            assertNull(screen.view.match { it is TextView && it.text.toString().contains("inexistente") })
            host.back()
        }
    }
}
