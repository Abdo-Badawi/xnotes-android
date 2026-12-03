package com.xnotes.canvas

import com.xnotes.core.geometry.Pt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GeometryGuideTest {

    private fun guide(kind: GeometryToolKind) = GeometryGuide(kind).apply {
        placeDefault(1000.0, 800.0, 1.0)
    }

    @Test fun everyKindPlacesAtTheViewCentre() {
        for (kind in GeometryToolKind.entries) {
            val g = guide(kind)
            assertEquals(Pt(500.0, 400.0), g.center)
            assertTrue(g.sizePx > 0.0)
            assertTrue(g.initialized)
        }
    }

    @Test fun compassRadiusHandleSitsOnTheRim() {
        val g = guide(GeometryToolKind.COMPASS)
        val h = g.radiusHandle()
        assertEquals(g.sizePx, h.distanceTo(g.center), 1e-9)
        assertTrue(g.hitRadius(h, 1.0))
        assertTrue(g.hitCenter(g.center, 1.0))
        assertFalse(g.hasRotateHandle())
    }

    @Test fun resizeAndRotateFollowTheFinger() {
        val g = guide(GeometryToolKind.PROTRACTOR)
        g.resizeTo(g.center + Pt(200.0, 0.0), 10.0, 1000.0)
        assertEquals(200.0, g.sizePx, 1e-9)
        g.rotateTo(g.center + Pt(0.0, 80.0))
        assertEquals(Math.PI / 2.0, g.angleRad, 1e-9)
    }

    @Test fun protractorArcIsAHalfCircle() {
        val g = guide(GeometryToolKind.PROTRACTOR)
        val arc = g.protractorArc(16)
        assertEquals(17, arc.size)
        for (p in arc) assertEquals(g.sizePx, p.distanceTo(g.center), 1e-6)
    }

    @Test fun setSquareHasARightAngleAtTheCentre() {
        val g = guide(GeometryToolKind.SET_SQUARE)
        val c = g.setSquareCorners()
        val a = c[1] - c[0]
        val b = c[2] - c[0]
        assertEquals(0.0, a.x * b.x + a.y * b.y, 1e-9)
    }

    @Test fun deadKindsAreStableAcrossIds() {
        for (kind in GeometryToolKind.entries) assertEquals(kind, GeometryToolKind.fromId(kind.id))
    }
}
