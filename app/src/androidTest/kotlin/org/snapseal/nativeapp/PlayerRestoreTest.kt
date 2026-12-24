package org.snapseal.nativeapp

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.content.edit
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class PlayerRestoreTest {
    private fun View.control(label: String): View? {
        if (visibility != View.VISIBLE) return null
        if (this is TextView && text.toString() == label) return this
        if (this is ViewGroup) {
            for (i in childCount - 1 downTo 0) getChildAt(i).control(label)?.let { return it }
        }
        return null
    }

    @Test fun legacyHistoryQueueAndLinksAreRewrittenWithoutPrivateMetadata(): Unit = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val prefix = "synthetic-history-${UUID.randomUUID()}-"
        val stores = setOf("preferences", "community", "music_restore", "library-links")
        val isolated = object : ContextWrapper(app) {
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
                check(name in stores)
                return app.getSharedPreferences(prefix + name, mode)
            }
        }
        try {
            val secret = "test-marker-do-not-store"
            val signed = "https://example.invalid/video?token=$secret"
            val public = Clip("https://example.org/public", "Pista", seconds = 31, itemIndex = 2)
            val community = isolated.getSharedPreferences("community", Context.MODE_PRIVATE)
            val raw = org.json.JSONArray().put(public.encodeClip().put("headers", secret))
                .put(public.copy(url = signed).encodeClip()).put(secret)
            community.edit { putString("watched", raw.toString()) }
            assertEquals(listOf(public), isolated.onlineItems("watched"))
            assertFalse(community.getString("watched", null).orEmpty().contains(secret))
            // Even a row whose only non-public fields are ignored by the parser must migrate.
            community.edit {
                putString("watched", org.json.JSONArray().put(public.encodeClip().put("headers", secret)).toString())
            }
            assertEquals(listOf(public), isolated.onlineItems("watched"))
            assertFalse(community.getString("watched", null).orEmpty().contains(secret))
            val queue = SavedMusic(listOf(public), 0, 5000, 7)
            val old = org.json.JSONObject(queue.encode()).put("temporary", signed)
            isolated.musicRestore.edit {
                putString("queue", old.toString())
                putLong("generation", 7)
                putLong("position", 5000)
            }
            assertEquals(listOf(public), isolated.loadRememberedMusic()?.clips)
            assertEquals(queue.encode(), isolated.musicRestore.getString("queue", null))
            old.getJSONArray("clips").getJSONObject(0).put("url", signed)
            isolated.musicRestore.edit { putString("queue", old.toString()) }
            assertNull(isolated.loadRememberedMusic())
            assertFalse(isolated.musicRestore.contains("queue"))
            assertFalse(isolated.musicRestore.contains("position"))
            assertEquals(7L, isolated.musicRestore.getLong("generation", 0))
            val local = Transfer(UUID.randomUUID().toString(), "Pista", signed, Format(secret, secret, true),
                stage = Stage.DONE, uri = "content://fixture/document/wav", extension = "wav")
            val links = isolated.getSharedPreferences("library-links", Context.MODE_PRIVATE)
            links.edit { putString("linked", org.json.JSONArray().put(local.encode()).toString()) }
            LibraryFiles(isolated).scrubLocalLinks()
            assertEquals(listOf(local.asLocalLink()), LibraryFiles(isolated).linked)
            assertFalse(links.getString("linked", null).orEmpty().contains(secret))
        } finally {
            stores.forEach { app.deleteSharedPreferences(prefix + it) }
        }
    }

    /** Both stores are per-test files. No edits to real history, audio settings or the real queue. */
    @Test fun restorationRequiresConsentAndAnExplicitPlayAction() {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val prefix = "test-resume-${UUID.randomUUID()}-"
        val context = object : ContextWrapper(base) {
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
                base.getSharedPreferences(prefix + name, mode)
        }
        try {
            val songs = listOf("Uno", "Dos").mapIndexed { index, title ->
                PlayEntry(clip = Clip("https://example.org/song/$index", title, seconds = 200), music = true)
            }
            val encoded = checkNotNull(SavedMusic.capture(songs, songs.last(), 0)).encode()
            context.musicRestore.edit {
                putString("queue", encoded)
                putLong("position", 34_500)
            }
            context.prefs.edit { putBoolean(PLAY_REMEMBER, false) }
            assertNull(runBlocking { context.loadRememberedMusic() })
            context.prefs.edit { putBoolean(PLAY_REMEMBER, true); putBoolean("watchHistory", false) }
            assertNull(runBlocking { context.loadRememberedMusic() })
            context.prefs.edit { putBoolean("watchHistory", true) }
            val restored = checkNotNull(runBlocking { context.loadRememberedMusic() })
            assertTrue(restored.validFor(context))
            assertEquals(34_500L, restored.positionMs)
            var clicked: Int? = null
            var discarded = false
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    activity.savedMusicSheet(restored, { clicked = it }, { discarded = true })
                    assertNull(clicked)
                    assertFalse(discarded)
                    val button = activity.window.decorView.control(activity.uiText("Reanudar cola"))
                    assertTrue(checkNotNull(button).performClick())
                    assertEquals(1, clicked)
                    assertFalse(discarded)
                }
            }
            context.clearPlaybackQueue()
            assertFalse(restored.validFor(context))
            assertNull(runBlocking { context.loadRememberedMusic() })
            assertFalse(context.musicRestore.contains("queue"))
            assertFalse(context.musicRestore.contains("position"))
        } finally {
            base.deleteSharedPreferences(prefix + "music_restore")
            base.deleteSharedPreferences(prefix + "preferences")
        }
    }
}
