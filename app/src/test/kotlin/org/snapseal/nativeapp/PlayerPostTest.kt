package org.snapseal.nativeapp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerPostTest {
    private val url = "https://example.org/post"
    private val first = Media(Clip(url, "Primero", itemIndex = 2), emptyList(), emptyList())
    private val second = Media(Clip(url, "Segundo", itemIndex = 4), emptyList(), emptyList())
    private val post = first.copy(parts = listOf(first, second, first))

    @Test fun eachPartUsesItsOriginalIndexAndMode() {
        val entry = PlayEntry(clip = Clip(url, "Publicación"), music = true)
        val items = entry.publicationItems(post)
        assertEquals(listOf(url to 2, url to 4), items.map { it.clip?.identity })
        assertEquals(2, items.distinctBy { it.key }.size)
        assertTrue(items.all { it.music })
    }

    @Test fun expansionKeepsOnlyThisPublicationOnTheCardAndNeverMergesOtherTaps() {
        val tap = PlayEntry(clip = Clip(url, "Publicación"))
        val secondTap = PlayEntry(clip = tap.clip)
        val parts = tap.publicationItems(post)
        assertEquals(listOf(2, 4), parts.map { it.clip?.itemIndex })
        assertTrue(parts.all { it.feedOwner === tap })
        assertTrue(secondTap.publicationItems(post).none { it.feedOwner === tap })
        assertTrue(parts.map { it.key }.distinct().size == 2)
        val explicit = PlayEntry(clip = first.clip)
        assertSame(explicit, explicit.feedOwner)
        assertSame(explicit, explicit.publicationItems(post).single().feedOwner)
    }

    @Test fun explicitSelectionAndPrivatePreviewsNeverExpand() {
        val selected = PlayEntry(clip = second.clip)
        assertSame(selected, selected.publicationItems(post).single())
        val preview = PlayEntry(clip = Clip(url, "Vista previa"), recordHistory = false)
        assertSame(preview, preview.publicationItems(post).single())
    }
}
