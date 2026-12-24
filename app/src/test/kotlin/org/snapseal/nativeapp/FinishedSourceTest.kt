package org.snapseal.nativeapp

import org.junit.Assert.*
import org.junit.Test

class FinishedSourceTest {
    private val public = "https://example.org/media/clip"
    private val task = Transfer("id", "Item", public, Format("MP4", "video", false),
        stage = Stage.DONE, uri = "content://media/downloads/1", size = 500L)

    @Test fun removingLinksLeavesLocalFilesAndIncompleteTransfersUntouched() {
        assertEquals(task.copy(url = ""), task.withoutFinishedSource())
        val stripped = task.withoutFinishedSource()
        assertSame(stripped, stripped.withoutFinishedSource())
        for (stage in Stage.entries.filter { it != Stage.DONE }) {
            val active = task.copy(stage = stage)
            assertSame(active, active.withoutFinishedSource())
        }
    }

    @Test fun postIdentityIsRemovedEvenIfAnOlderRowAlreadyLostItsUrl() {
        val route = task.copy(format = task.format.copy(pageSource = "spotlight-1234", playlistIndex = 3))
        assertSame(route, route.withSourcePolicy(true))
        for (item in listOf(route, route.copy(url = ""), route.copy(url = "$public?sig=temporary"))) {
            val stripped = item.withoutFinishedSource()
            assertEquals(task.copy(url = ""), stripped)
            assertSame(stripped, stripped.withoutFinishedSource())
            assertEquals(stripped, item.withSourcePolicy(false))
            assertEquals(stripped, mergeLocalTransfers(emptyList(), listOf(item)).single().copy(id = "id", progress = -1))
            if (item !== route) assertEquals(stripped, item.withSourcePolicy(true))
            val paused = item.copy(stage = Stage.PAUSED)
            assertSame(paused, paused.withSourcePolicy(false))
        }
    }

    @Test fun localCopiesNeverPersistTrackIdsDerivedFromAPageOrPreviewUrls() {
        for (key in listOf("native-wix-abc-720", "ssm.0123456789abcdef.dash-1", "https://example.org/s.mp4")) {
            val prior = task.copy(previewCover = "$public/cover.jpg", sealedInput = "private",
                format = task.format.copy(selector = key, selectedAudio = key, pageSource = "spotlight-1234"))
            val saved = prior.withoutFinishedSource()
            assertEquals(task.copy(url = "", format = task.format.copy(selector = "local")), saved)
            assertFalse(saved.encode().toString().contains(key))
        }
    }

    @Test fun publicSourcesRespectPreferenceAndExcludePrivateTemporaryAndMatureLinks() {
        assertEquals(public, completedSource(public, true))
        assertEquals("", completedSource(public, false))
        assertEquals("https://example.org/movie.mp4", completedSource("https://example.org/movie.mp4", true))
        for (address in listOf("$public#access_token=a", "$public?token=x", "$public?sig=x",
            "https://example.org/private/item", "https://example.org/movie.mp4?expires=1000",
            "content://media/downloads/1") + NativeMature.homes.values)
            assertEquals("", completedSource(address, true))
    }
}
