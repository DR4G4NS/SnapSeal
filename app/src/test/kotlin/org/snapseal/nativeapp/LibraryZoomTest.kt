package org.snapseal.nativeapp

import org.junit.Assert.*
import org.junit.Test

class LibraryZoomTest {
    @Test fun fitKeepsAspectAndASecondTapRestoresTheWholePhoto() {
        val p = PhotoBounds()
        p.frame(1080, 1920, 4000, 2000)
        assertEquals(.27f, p.scale, .001f)
        assertEquals(0f, p.left, .001f)
        assertEquals(690f, p.top, .001f)
        p.zoom(2.5f, 820f, 960f)
        p.pan(400f, 300f)
        p.reset()
        assertEquals(0f, p.left, .001f)
        assertEquals(690f, p.top, .001f)
        assertFalse(p.canPan(1))
        assertFalse(p.canPan(-1))
    }

    @Test fun pinchAnchorsThePointUnderTheFingerAndConstrainsPanning() {
        val p = PhotoBounds()
        p.frame(400, 400, 1200, 1200)
        val sourceX = (275f - p.left) / p.scale
        val sourceY = (158f - p.top) / p.scale
        p.zoom(2f, 275f, 158f)
        assertEquals(275f, p.left + sourceX * p.scale, .01f)
        assertEquals(158f, p.top + sourceY * p.scale, .01f)
        assertTrue(p.canPan(1))
        assertTrue(p.canPan(-1))
        p.pan(-10000f, -10000f)
        assertFalse(p.canPan(1))
        assertEquals(-400f, p.left, .001f)
        assertEquals(-400f, p.top, .001f)
        p.pan(10000f, 10000f)
        assertFalse(p.canPan(-1))
        assertEquals(0f, p.left, .001f)
        assertEquals(0f, p.top, .001f)
    }

    @Test fun aspectChangeRecalculatesTheImageBoundariesAndClampsScale() {
        val p = PhotoBounds()
        p.frame(300, 500, 1000, 1000)
        p.zoom(15f, 300f, 500f)
        assertEquals(5f, p.factor, 0f)
        p.frame(500, 300, 1000, 1000)
        assertTrue(p.left >= -1000f)
        assertTrue(p.top >= -1200f)
        p.zoom(.01f, 200f, 200f)
        assertEquals(1f, p.factor, 0f)
        assertEquals(100f, p.left, .001f)
        assertEquals(0f, p.top, .001f)
    }
}
