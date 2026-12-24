package org.snapseal.nativeapp

import android.util.TypedValue
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Detached views use only generated data. Neither the artwork loader nor the
 * player is attached, so this verifies layout and recycling without networking. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "es-w360dp-h792dp-port-night-xxhdpi")
class FeedLayoutHostTest {
    private val clip = Clip("https://example.invalid/watch/1", "Vídeo de prueba", "Canal A",
        seconds = 85, channelUrl = "https://www.youtube.com/@test", views = 3, published = "20230615")

    private fun View.drawAt(owner: MainActivity, widthDp: Int = 360) {
        val w = View.MeasureSpec.makeMeasureSpec(owner.dp(widthDp), View.MeasureSpec.EXACTLY)
        val h = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        measure(w, h)
        layout(0, 0, measuredWidth, measuredHeight)
    }

    private fun View.label(text: String) = nodes().filterIsInstance<TextView>().single { it.text.toString() == text }
    private fun View.actionNamed(text: String) = nodes().firstOrNull { it.contentDescription == text }
    private fun MainActivity.sp(value: Int) =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value.toFloat(), resources.displayMetrics)

    @Test fun largeCardsUseTheFullCoverAndKeepActionsOutsideTheTitle() = testScreen {
        val item = FeedVideoCard(this, { listOf(clip) })
        item.bind(clip)
        val root = item.view
        root.drawAt(this)
        val cover = root.nodes().filterIsInstance<FeedPlayerSlot>().single()
        assertEquals(dp(16), cover.left)
        assertEquals(dp(8), cover.top)
        assertEquals(dp(328), cover.width)
        assertEquals(cover.width * 9 / 16, cover.height)
        val play = checkNotNull(cover.actionNamed(uiFormat("Reproducir {0}", clip.title)))
        assertEquals(cover.width, play.width)
        assertEquals(cover.height, play.height)
        assertTrue(play.isClickable && play.isLongClickable)
        val title = root.label(clip.title)
        assertEquals(sp(14), title.textSize, .15f)
        assertEquals(2, title.maxLines)
        val badge = cover.label("1:25")
        val params = badge.layoutParams as FrameLayout.LayoutParams
        assertEquals(dp(8), params.bottomMargin)
        assertEquals(dp(8), params.rightMargin)
        assertEquals(sp(12), badge.textSize, .15f)
        assertEquals(dp(4), badge.paddingStart)
        assertEquals(dp(2), badge.paddingTop)
        val download = checkNotNull(root.actionNamed(uiFormat("Descargar {0}", clip.title)))
        assertEquals(dp(40), download.width)
        assertEquals(dp(40), download.height)
        assertNotNull(root.actionNamed(uiFormat("Escuchar {0}", clip.title)))
        val meta = root.nodes().filterIsInstance<TextView>().single { "15/06/2023" in it.text.toString() }
        assertTrue(meta.text.toString().contains(clip.author))
        assertEquals(2, meta.maxLines)
        assertEquals(sp(12), meta.textSize, .15f)
    }

    @Test fun cardMetadataReflowsAtLargeTypeAndReturnsToOneRowAfterResizing() = testScreen {
        val card = FeedVideoCard(this, { listOf(clip) })
        card.bind(clip)
        val root = card.view
        root.drawAt(this)
        val author = root.nodes().filterIsInstance<TextView>().single { "15/06/2023" in it.text.toString() }
        val meta = author.parent as LinearLayout
        val download = checkNotNull(root.actionNamed(uiFormat("Descargar {0}", clip.title)))
        val actions = download.parent as LinearLayout
        val cover = root.nodes().filterIsInstance<FeedPlayerSlot>().single()
        val generation = cover.generation
        assertEquals(LinearLayout.HORIZONTAL, meta.orientation)
        fun verifyStacked() {
            assertEquals(LinearLayout.VERTICAL, meta.orientation)
            assertEquals(meta.width, author.width)
            assertTrue(author.bottom <= actions.top)
            assertEquals(meta.width, actions.right)
            assertEquals(dp(40), download.width)
            assertEquals(dp(40), actions.getChildAt(2).width)
            assertTrue(download.isFocusable && download.isClickable)
            assertEquals(cover.width * 9 / 16, cover.height)
            assertEquals(generation, cover.generation)
        }
        root.drawAt(this, 248)
        verifyStacked()
        author.setTextSize(TypedValue.COMPLEX_UNIT_PX, sp(24))
        root.label(clip.title).setTextSize(TypedValue.COMPLEX_UNIT_PX, sp(28))
        root.drawAt(this)
        verifyStacked()
        root.drawAt(this, 520)
        assertEquals(LinearLayout.HORIZONTAL, meta.orientation)
        assertTrue(author.right <= actions.left)
        assertEquals(generation, cover.generation)
        assertSame(download, root.actionNamed(uiFormat("Descargar {0}", clip.title)))
    }

    @Test fun dataConsentKeepsBothActionsReachableOnANarrowCardWithLargeType() = testScreen {
        var cancel = 0
        var proceed = 0
        val prompt = videoDataConsent({ cancel++ }, { proceed++ })
        val left = prompt.label(uiText("Cancelar"))
        val right = prompt.label(uiText("Continuar"))
        prompt.nodes().filterIsInstance<TextView>().forEach { it.setTextSize(TypedValue.COMPLEX_UNIT_PX, sp(24)) }
        // Robolectric's legacy text renderer can fit the entire warning on one
        // line. Provide a deterministic tall label to exercise vertical overflow.
        val warning = prompt.label(getString(R.string.player_data_warning_video))
        assertTrue(warning.maxLines > 3)
        warning.minimumHeight = dp(120)
        val w = View.MeasureSpec.makeMeasureSpec(dp(208), View.MeasureSpec.EXACTLY)
        val h = View.MeasureSpec.makeMeasureSpec(dp(117), View.MeasureSpec.EXACTLY)
        prompt.measure(w, h)
        prompt.layout(0, 0, prompt.measuredWidth, prompt.measuredHeight)
        val actions = left.parent as LinearLayout
        assertTrue(actions.bottom > prompt.height)
        prompt.scrollTo(0, actions.bottom)
        assertTrue(prompt.scrollY > 0)
        assertTrue(actions.bottom <= prompt.scrollY + prompt.height)
        assertTrue(left.left >= 0 && left.right <= right.left)
        assertTrue(right.right <= actions.width && actions.width <= prompt.width)
        assertTrue(left.width >= dp(80) && right.width >= dp(80))
        assertTrue(left.isFocusable && right.isFocusable)
        assertEquals(0, proceed)
        assertTrue(left.performClick())
        assertEquals(1, cancel)
        assertEquals(0, proceed)
        assertTrue(right.performClick())
        assertEquals(1, proceed)
    }

    @Test fun localPreviewLeavesRoomForTheControlsInAShortPane() = testScreen {
        val width = dp(328)
        assertEquals(width * 9 / 16, videoPreviewHeight(width, dp(792), local = true, queue = true))
        assertEquals(dp(138), videoPreviewHeight(dp(640), dp(320), local = true, queue = true))
        assertEquals(dp(60), videoPreviewHeight(dp(640), dp(222), local = true, queue = true))
        assertEquals(dp(94), videoPreviewHeight(dp(640), dp(222), local = true, queue = false))
        assertEquals(dp(150), videoPreviewHeight(dp(212), dp(320), local = false, queue = false))
    }

    @Test fun liveIndicatorAndChannelCannotLeakIntoTheNextBinding() = testScreen {
        val card = FeedVideoCard(this, { listOf(clip) })
        val root = card.view
        val download = uiFormat("Descargar {0}", clip.title)
        val channel = uiFormat("Abrir canal de {0}", clip.author)
        card.bind(clip.copy(live = true))
        root.drawAt(this)
        assertNull(root.actionNamed(download))
        val label = root.label(uiText("EN DIRECTO"))
        assertNotNull(label.compoundDrawablesRelative[0])
        assertTrue(label.height >= dp(20))
        val avatar = checkNotNull(root.actionNamed(channel))
        assertTrue(avatar.isClickable)
        assertEquals(dp(32), avatar.width)
        assertEquals(dp(40), (avatar.parent as View).width)
        assertNotNull(root.actionNamed(uiText("EN DIRECTO")))
        card.bind(clip.copy(author = "", channelUrl = ""))
        root.drawAt(this)
        assertNotNull(root.actionNamed(download))
        assertNull(root.actionNamed(channel))
        assertNull(root.actionNamed(uiText("EN DIRECTO")))
        assertSame(label, root.label("1:25"))
        assertNull(label.compoundDrawablesRelative[0])
        assertEquals(0, label.minimumHeight)
    }

    @Test fun playerControlGapsFitTheAvailablePaneAndRecoverAfterRotation() = testScreen {
        fun controls(compact: Boolean, local: Boolean) = PlayerTransportRow(this, compact, local).apply {
            gravity = android.view.Gravity.CENTER
            put(View(context), skipSize, skipSize)
            put(View(context), playSize, playSize)
            put(View(context), skipSize, skipSize)
        }
        fun PlayerTransportRow.assertGap(width: Int, size: Int, gap: Int) {
            drawAt(this@testScreen, width)
            assertEquals(dp(size), getChildAt(1).width)
            assertEquals(dp(gap), getChildAt(1).left - getChildAt(0).right)
            assertEquals(dp(gap), getChildAt(2).left - getChildAt(1).right)
            assertEquals(getChildAt(0).left, this.width - getChildAt(2).right)
        }
        val local = controls(compact = true, local = true)
        local.assertGap(720, 40, 62)
        local.assertGap(288, 40, 28)
        assertTrue(local.getChildAt(0).left >= dp(56))
        local.assertGap(640, 40, 62)
        val full = controls(compact = false, local = false)
        full.assertGap(360, 66, 40)
        full.assertGap(196, 66, 25)
        full.assertGap(360, 66, 40)
        val online = controls(compact = true, local = false)
        online.assertGap(320, 60, 12)
        online.assertGap(196, 60, 8)
        online.reserveEdges = true
        online.measure(View.MeasureSpec.makeMeasureSpec(dp(240), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(dp(42), View.MeasureSpec.EXACTLY))
        online.layout(0, 0, online.measuredWidth, online.measuredHeight)
        assertEquals(dp(42), online.getChildAt(1).height)
        assertEquals(dp(42), online.getChildAt(1).width)
        assertEquals(dp(56), online.getChildAt(0).left)
        assertEquals(dp(56), online.width - online.getChildAt(2).right)
        online.reserveEdges = false
        online.assertGap(320, 60, 12)
    }

    @Test fun detailRecommendationsReuseTheLargeLayoutWithoutAnInlinePlayer() = testScreen {
        val root = relatedTile(clip, listOf(clip))
        root.drawAt(this, 284)
        val cover = root.nodes().filterIsInstance<FeedPlayerSlot>().single()
        assertEquals(dp(252), cover.width)
        assertEquals(cover.width * 9 / 16, cover.height)
        assertEquals(dp(8), cover.top)
        assertTrue(root.isClickable)
        assertNull(root.actionNamed(uiFormat("Reproducir {0}", clip.title)))
        assertNull(root.actionNamed(uiFormat("Escuchar {0}", clip.title)))
        assertNotNull(root.actionNamed(uiFormat("Descargar {0}", clip.title)))
        assertNotNull(root.actionNamed(uiFormat("Más opciones de {0}", clip.title)))
    }
}
