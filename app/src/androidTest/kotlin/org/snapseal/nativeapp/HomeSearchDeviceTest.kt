package org.snapseal.nativeapp

import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.viewpager.widget.ViewPager
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Synthetic loaders only. No browser, remote search, history or preference writes. */
@RunWith(AndroidJUnit4::class)
class HomeSearchDeviceTest {
    @get:Rule val activity = ActivityScenarioRule(MainActivity::class.java)

    private fun MainActivity.pager() = window.decorView.match { it is ViewPager } as ViewPager

    @Test fun startupLeavesNeighboursEmptyAndRecreatesSelectedDirectory() {
        activity.scenario.onActivity { a ->
            val pager = a.pager()
            assertEquals(0, pager.currentItem)
            assertNotNull(a.controlNamed(a.uiText("Iniciar búsqueda")))
            a.files.refresh()
            a.files.updatePlayback()
            assertFalse(a.files.created)
            val frames = (0 until pager.childCount).mapNotNull { pager.getChildAt(it) as? FrameLayout }
            assertEquals(1, frames.count { it.childCount > 0 })
            assertTrue(frames.any { it.childCount == 0 })
            pager.setCurrentItem(3, false)
            assertNotNull(a.controlNamed(a.uiText("Cómo empezar")))
        }
        activity.scenario.recreate()
        activity.scenario.onActivity { a ->
            assertEquals(3, a.pager().currentItem)
            assertNotNull(a.controlNamed(a.uiText("Cómo empezar")))
            assertFalse(a.files.created)
            a.pager().setCurrentItem(0, false)
            assertNotNull(a.controlNamed(a.uiText("Iniciar búsqueda")))
        }
    }

    @Test fun directSearchAndEditedProviderUseOneSubmissionAtATime() {
        activity.scenario.onActivity { a ->
            val requests = ArrayList<Pair<String, QueryFilters>>()
            val saved = ArrayList<String>()
            val all = QueryFilters(Category.ALL)
            val music = QueryFilters(Category.MUSIC, provider = SearchProvider.SOUNDCLOUD)
            a.searchScreen("  first  ", false, all, true,
                { q, options, index ->
                    assertEquals(0, index)
                    requests.add(q to options)
                    emptyList()
                }, { _, _ -> error("Unexpected suggestions") }, { emptyList() }, { saved.add(it) })
            val input = a.window.decorView.match { it is EditText } as EditText
            assertEquals("first", input.text.toString())
            assertEquals(listOf("first" to all), requests)
            a.press("SoundCloud")
            assertEquals("first" to music, requests.last())
            input.setText("second")
            assertNull(a.controlNamed(a.uiText("Buscar en YouTube")))
            a.press(a.uiText("Buscar en SoundCloud"))
            assertEquals("second" to music, requests.last())
            a.press(a.uiText("Todos"))
            input.setText("third")
            assertNull(a.controlNamed(a.uiText("Buscar en SoundCloud")))
            a.press(a.uiText("Buscar en YouTube"))
            assertEquals("third" to all, requests.last())
            assertEquals(listOf("first", "second", "third"), saved)
            assertEquals(5, requests.size)
        }
    }

    @Test fun aTypedHostShowsBrowserActionsAndNeverStartsSuggestionsOrRecordsASearch() {
        activity.scenario.onActivity { a ->
            a.searchScreen("", false, QueryFilters(Category.ALL), false,
                { _, _, _ -> error("Unexpected search") }, { _, _ -> error("Unexpected suggestions") },
                { emptyList() }, { error("Unexpected history entry") })
            val input = a.window.decorView.match { it is EditText } as EditText
            for (term in listOf("example.org", "http://example.org/clip", "mañana.es/vídeo")) {
                input.setText(term)
                assertNotNull(a.controlNamed(a.uiText("Abrir enlace")))
                assertNull(a.controlNamed(a.uiText("Buscar en la web")))
                assertNotNull(a.controlNamed(browserInput(term)!!))
            }
        }
    }

    @Test fun ordinarySearchOnlyPrefillsAndPreservesTheCurrentCategory() {
        activity.scenario.onActivity { a ->
            val requests = ArrayList<QueryFilters>()
            val options = QueryFilters(Category.VIDEO, duration = 1, hd = true)
            a.searchScreen("fixture", false, options, false,
                { _, filters, _ -> requests.add(filters); emptyList() },
                { _, _ -> emptyList() }, { emptyList() }, {})
            assertTrue(requests.isEmpty())
            a.press(a.uiText("Buscar en YouTube"))
            assertEquals(listOf(options), requests)
        }
    }

    @Test fun feedPolicyChangesReloadOnlyTheSelectedTopicAndProvider() {
        activity.scenario.onActivity { a ->
            var policy = FeedPolicy("es", "es", false, true)
            val requests = ArrayList<Pair<String, QueryFilters>>()
            val feed = Feed(a, true, { query, options, _ ->
                requests.add(query to options)
                emptyList()
            }, { policy })
            a.push(feed.view)
            feed.start()
            feed.start()
            assertEquals(1, requests.size)
            a.press(a.uiText("Rock"))
            a.press("SoundCloud")
            assertEquals(3, requests.size)
            policy = policy.copy(language = "en")
            feed.invalidateIfChanged()
            assertEquals(3, requests.size)
            feed.start()
            feed.start()
            assertEquals(4, requests.size)
            val options = QueryFilters(Category.MUSIC, provider = SearchProvider.SOUNDCLOUD)
            assertEquals(discoveryTerm("Rock", true, "en", "es", options.provider) to options, requests.last())
            policy = policy.copy(restricted = true)
            feed.start()
            policy = policy.copy(compatibility = false)
            feed.start()
            policy = policy.copy(uiLanguage = "pt-BR")
            feed.start()
            assertEquals(7, requests.size)
            assertTrue(requests.takeLast(4).all { it.second == options })
            assertTrue(feed.view.match { it is TextView && it.text == a.uiText("Rock") }?.isSelected == true)
        }
    }

    @Test fun emptyLibraryAndQueueCreateTheirToolsOnlyWhenRequired() {
        activity.scenario.onActivity { a ->
            var items = emptyList<Transfer>()
            val page = LibraryPage(a.files, { "Fixture" }, { items }, main = true)
            page.render()
            assertNull(page.view.match { it is EditText })
            fun filter() = page.view.match { it.contentDescription == a.uiText("Filtrar archivos") }
            assertNull(filter())
            val transfer = Transfer("fixture", "Test", "", Format("mp3", "local", true),
                stage = Stage.DONE, uri = "content://example.invalid/sample", extension = "mp3")
            items = listOf(transfer)
            page.render()
            assertNotNull(filter())
            items = emptyList()
            page.render()
            assertNull(filter())
            page.selectKind(2)
            assertTrue(filter()?.isSelected == true)
            val feed = MutableStateFlow(emptyList<Transfer>())
            val queue = LibraryQueue(a, feed = feed,
                commands = LibraryQueueActions({}, {}, {}, {}, {}))
            queue.refresh()
            assertEquals(0, queue.header.childCount)
            feed.value = listOf(transfer.copy(stage = Stage.PAUSED, uri = ""))
            queue.refresh()
            assertEquals(View.VISIBLE, queue.header.visibility)
            val count = queue.header.childCount
            assertTrue(count > 0)
            feed.value = emptyList()
            queue.refresh()
            assertEquals(View.GONE, queue.header.visibility)
            feed.value = listOf(transfer.copy(stage = Stage.WAITING, uri = ""))
            queue.refresh()
            assertEquals(count, queue.header.childCount)
        }
    }
}
