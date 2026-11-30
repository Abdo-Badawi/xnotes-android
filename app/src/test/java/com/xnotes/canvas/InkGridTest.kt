package com.xnotes.canvas

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** The pure device-grid math the page and live cache blits both depend on. */
class InkGridTest {

    @Test
    fun snapIsWholeAndShiftUndoesIt() {
        val values = doubleArrayOf(0.0, 0.3, 0.5, 0.7, -0.3, -0.5, -0.7, 12.49, 12.51)
        for (v in values) {
            val s = InkGrid.snap(v)
            assertEquals(v + InkGrid.shift(v), s, 1e-12)
            assertTrue(InkGrid.isIntegral(s))
            assertTrue(abs(v - s) <= 0.5 + 1e-12)
        }
    }

    @Test
    fun surfacePxRoundsToWholePixels() {
        assertEquals(300, InkGrid.surfacePx(100.0, 3.0))
        assertEquals(3, InkGrid.surfacePx(1.0, 2.6))
        assertEquals(3, InkGrid.surfacePx(1.0, 3.4))
        assertEquals(1, InkGrid.surfacePx(0.4, 1.0))
        assertEquals(1, InkGrid.surfacePx(0.0, 4.0))
    }

    @Test
    fun exactOnlyForUprightCalmFullResolution() {
        assertTrue(InkGrid.exactEligible(0, false, false, 0.0, 2.0, 2.0))
        assertFalse(InkGrid.exactEligible(90, false, false, 0.0, 2.0, 2.0))
        assertFalse(InkGrid.exactEligible(0, true, false, 0.0, 2.0, 2.0))
        assertFalse(InkGrid.exactEligible(0, false, true, 0.0, 2.0, 2.0))
        assertFalse(InkGrid.exactEligible(0, false, false, 12.0, 2.0, 2.0))
        assertFalse(InkGrid.exactEligible(0, false, false, 0.0, 1.5, 2.0))
    }

    @Test
    fun integralToleratesFloatingNoise() {
        assertTrue(InkGrid.isIntegral(10.0))
        assertTrue(InkGrid.isIntegral(10.0 + 1e-9))
        assertFalse(InkGrid.isIntegral(10.01))
    }
}
