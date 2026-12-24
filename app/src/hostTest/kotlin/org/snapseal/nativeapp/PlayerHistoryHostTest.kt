package org.snapseal.nativeapp

import android.content.Context
import androidx.core.content.edit
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PlayerHistoryHostTest {
    private val public = Clip("https://example.org/post", "Vídeo", itemIndex = 3)
    private val direct = public.copy(url = "https://example.org/video.mp4")
    private val blocked = public.copy(url = "https://example.org/watch?token=PRIVATE", title = "HIDDEN")
    private val mature = public.copy(url = NativeMature.homes.values.first() + "test", title = "HIDDEN")

    @Test fun readsAndSanitizesLegacyRowsWithoutTouchingExplicitLists() = testScreen {
        val prefs = getSharedPreferences("community", Context.MODE_PRIVATE)
        val old = listOf(blocked, direct, mature,
            public.copy(cover = "https://example.org/image.jpg?token=PRIVATE", pageSource = "provider-HIDDEN"),
            public.copy(url = public.url + "#section"))
        prefs.edit { putString("watched", JSONArray(old.map { it.encodeClip() }).toString()) }
        writeOnline("later", listOf(direct))
        assertEquals(listOf(public), onlineItems("watched"))
        val raw = checkNotNull(prefs.getString("watched", null))
        assertEquals(1, JSONArray(raw).length())
        assertFalse(raw.contains("PRIVATE"))
        assertFalse(raw.contains("HIDDEN"))
        assertEquals(listOf(direct), onlineItems("later"))
    }

    @Test fun newEntriesHonorTheSettingAndNeverDemoteAValidRowForAnUnsafeLink() = testScreen {
        addHistory(public)
        addHistory(blocked)
        addHistory(direct)
        assertFalse(saveOnlineItem("watched", mature))
        assertEquals(listOf(public), onlineItems("watched"))
        val another = public.copy(itemIndex = 4)
        prefs.edit { putBoolean("watchHistory", false) }
        addHistory(another)
        assertEquals(listOf(public), onlineItems("watched"))
        prefs.edit { putBoolean("watchHistory", true) }
        addHistory(another)
        assertEquals(listOf(another, public), onlineItems("watched"))
        clearWatched()
        assertTrue(onlineItems("watched").isEmpty())
    }
}
