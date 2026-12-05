package com.xnotes.canvas.geometry

import com.xnotes.canvas.GeometryGuide
import com.xnotes.canvas.GeometryToolKind
import com.xnotes.core.geometry.Pt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI

class GeometrySessionTest {

    private fun guide(kind: GeometryToolKind = GeometryToolKind.PROTRACTOR) =
        GeometryGuide(kind).apply {
            placeDefault(1000.0, 800.0, 1.0)
            visible = true
        }

    @Test fun rotateGripTracksTheFingerFromItsOwnOffset() {
        val g = guide()
        val session = GeometrySession()
        val grab = g.rotateHandle()
        assertTrue(session.down(listOf(g), grab, 1.0))
        assertEquals(GeometryDrag.ROTATE, session.drag)
        val target = g.center + Pt(60.0, 60.0)
        session.move(target, 1.0)
        // The grip stays under the finger even though it sits 90 degrees off direction().
        val gripDir = (g.rotateHandle() - g.center).normalized()
        val fingerDir = (target - g.center).normalized()
        assertEquals(fingerDir.x, gripDir.x, 1e-9)
        assertEquals(fingerDir.y, gripDir.y, 1e-9)
    }

    @Test fun moveAndResizeDoNotMoveTheCentreWhenResizing() {
        val g = guide(GeometryToolKind.COMPASS)
        val session = GeometrySession()
        assertTrue(session.down(listOf(g), g.radiusHandle(), 1.0))
        val center = g.center
        session.move(center + Pt(300.0, 0.0), 1.0)
        assertEquals(center, g.center)
        assertEquals(300.0, g.sizePx, 1e-9)
    }

    @Test fun closeGripIsRecognisedBesideRotate() {
        val g = guide(GeometryToolKind.PROTRACTOR)
        val session = GeometrySession()
        assertTrue(session.down(listOf(g), g.closeHandle(1.0), 1.0))
        assertEquals(GeometryDrag.CLOSE, session.drag)
        session.up()
        assertNull(session.active)
    }

    @Test fun measureArmReportsTheAngleToTheBaseline() {
        val g = guide()
        val session = GeometrySession()
        session.down(listOf(g), g.measureHandle(), 1.0)
        assertEquals(GeometryDrag.MEASURE, session.drag)
        session.move(g.center + Pt(100.0, 100.0), 1.0)
        assertEquals(45.0, g.measuredDegrees(), 1e-6)
        session.up()
        assertNull(session.active)
    }

    @Test fun twoFingerTransformsTranslationRotationAndScale() {
        val g = guide(GeometryToolKind.COMPASS)
        g.angleRad = 0.0
        g.measureAngleRad = 0.0
        val session = GeometrySession()
        session.down(listOf(g), g.center, 1.0)
        session.beginTwoFinger(Pt(200.0, 400.0), Pt(400.0, 400.0))
        // Translate to centroid (500,550), rotate 90 degrees, double the finger span.
        session.updateTwoFinger(Pt(500.0, 350.0), Pt(500.0, 750.0), 1.0)
        assertEquals(700.0, g.center.x, 1e-9)
        assertEquals(550.0, g.center.y, 1e-9)
        assertEquals(PI / 2.0, g.angleRad, 1e-9)
        assertEquals(260.0, g.sizePx, 1e-6)
    }

    @Test fun locksStopTheCorrespondingComponent() {
        val g = guide(GeometryToolKind.COMPASS)
        g.lockPosition = true
        g.lockAngle = true
        g.lockSize = true
        val center = g.center
        val size = g.sizePx
        val session = GeometrySession()
        session.down(listOf(g), g.center, 1.0)
        session.beginTwoFinger(Pt(200.0, 400.0), Pt(400.0, 400.0))
        session.updateTwoFinger(Pt(0.0, 0.0), Pt(800.0, 0.0), 1.0)
        assertEquals(center, g.center)
        assertEquals(0.0, g.angleRad, 1e-9)
        assertEquals(size, g.sizePx, 1e-9)
    }

    @Test fun invisibleGuidesAndEmptySpaceDoNotGrab() {
        val g = guide()
        val session = GeometrySession()
        g.visible = false
        assertFalse(session.down(listOf(g), g.center, 1.0))
        g.visible = true
        assertFalse(session.down(listOf(g), Pt(0.0, 0.0), 1.0))
        assertFalse(session.isActive())
    }

    @Test fun topmostGuideWinsAnOverlappingHandle() {
        val lower = guide(GeometryToolKind.COMPASS)
        val upper = guide(GeometryToolKind.COMPASS)
        val session = GeometrySession()
        assertTrue(session.down(listOf(lower, upper), upper.center, 1.0))
        assertEquals(upper, session.active)
        assertNotNull(session.active)
    }
}
