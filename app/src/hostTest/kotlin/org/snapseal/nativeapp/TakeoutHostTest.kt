package org.snapseal.nativeapp

import android.view.View
import android.widget.EditText
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class TakeoutHostTest {
    private val channel = Clip("https://www.youtube.com/channel/UC" + "F".repeat(22), "First", playlist = true)
    private val video = Clip("https://www.youtube.com/watch?v=ABCDEFGHI12", "Example", automaticName = true)

    private fun MainActivity.tap(label: String) {
        var view: View = textView(label)
        while (!view.isClickable) view = view.parent as View
        assertTrue(label, view.performClick())
        render()
    }

    @Test fun cancelThenImportOnlySelectedNewChannels() = testScreen {
        val second = channel.copy(url = channel.url.dropLast(1) + "s", title = "Second")
        val third = channel.copy(url = channel.url.dropLast(1) + "t", title = "Third")
        writeOnline("subscriptions", listOf(channel))
        val data = Takeout(true, listOf(channel, second, third), 0)
        takeoutPreview(data, "subscriptions")
        render()
        back()
        assertEquals(listOf(channel), onlineItems("subscriptions"))
        takeoutPreview(data, "subscriptions")
        render()
        tap("Third")
        tap("Importar (1)")
        assertEquals(listOf(channel, second), onlineItems("subscriptions"))
    }

    @Test fun existingPlaylistIsNeverReplaced() = testScreen {
        writeOnline("list:Personal", listOf(video.copy(title = "Old")))
        takeoutPreview(Takeout(false, listOf(video), 0), "Personal")
        render()
        tap("Importar (1)")
        val name = window.decorView.nodes().filterIsInstance<EditText>().single { it.text.toString() == "Personal" }
        assertNotNull(name.error)
        assertEquals("Old", onlineItems("list:Personal").single().title)
        name.setText("New")
        tap("Importar (1)")
        assertEquals(video, onlineItems("list:New").single())
        assertEquals("Old", onlineItems("list:Personal").single().title)
    }
}
