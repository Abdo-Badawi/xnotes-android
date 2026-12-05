package com.xnotes.canvas.geometry

import com.xnotes.core.geometry.Pt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI

class GeometryMathTest {

    @Test fun rotateQuarterTurn() {
        val p = GeometryMath.rotate(Pt(10.0, 0.0), Pt(0.0, 0.0), PI / 2.0)
        assertEquals(0.0, p.x, 1e-9)
        assertEquals(10.0, p.y, 1e-9)
    }

    @Test fun normalizeAngleWraps() {
        assertEquals(0.0, GeometryMath.normalizeAngle(2.0 * PI), 1e-9)
        assertEquals(-PI / 2.0, GeometryMath.normalizeAngle(3.0 * PI / 2.0), 1e-9)
        assertEquals(-PI, GeometryMath.normalizeAngle(-PI), 1e-9)
    }

    @Test fun normalizeDegreesWraps() {
        assertEquals(0.0, GeometryMath.normalizeDegrees(360.0), 1e-9)
        assertEquals(270.0, GeometryMath.normalizeDegrees(-90.0), 1e-9)
        assertEquals(45.0, GeometryMath.normalizeDegrees(405.0), 1e-9)
    }

    @Test fun angleBetweenIsUndirected() {
        assertEquals(90.0, GeometryMath.angleBetweenDegrees(0.0, PI / 2.0), 1e-9)
        assertEquals(90.0, GeometryMath.angleBetweenDegrees(PI / 2.0, 0.0), 1e-9)
        assertEquals(180.0, GeometryMath.angleBetweenDegrees(0.0, PI), 1e-9)
        assertEquals(135.0, GeometryMath.angleBetweenDegrees(0.0, 3.0 * PI / 4.0), 1e-9)
    }

    @Test fun snapAngleOnlyWithinTolerance() {
        assertEquals(0.0, GeometryMath.snapAngle(Math.toRadians(2.0), 15.0, 3.0), 1e-9)
        assertEquals(Math.toRadians(20.0), GeometryMath.snapAngle(Math.toRadians(20.0), 15.0, 3.0), 1e-9)
    }

    @Test fun projections() {
        val a = Pt(0.0, 0.0)
        val b = Pt(10.0, 0.0)
        assertEquals(Pt(4.0, 0.0), GeometryMath.projectToInfiniteLine(Pt(4.0, 7.0), a, b))
        assertEquals(Pt(10.0, 0.0), GeometryMath.projectToSegment(Pt(14.0, 3.0), a, b))
        assertEquals(5.0, GeometryMath.distanceToSegment(Pt(0.0, 5.0), a, b), 1e-9)
    }

    @Test fun circleProjectionAndDistance() {
        val c = Pt(0.0, 0.0)
        assertEquals(2.0, GeometryMath.distanceToCircle(Pt(10.0, 0.0), c, 8.0), 1e-9)
        val p = GeometryMath.projectToCircle(Pt(10.0, 0.0), c, 8.0)
        assertNotNull(p)
        assertEquals(Pt(8.0, 0.0), p)
        assertNull(GeometryMath.projectToCircle(c, c, 8.0))
        assertTrue(GeometryMath.hitCircle(Pt(8.5, 0.0), c, 8.0, 1.0))
        assertFalse(GeometryMath.hitCircle(Pt(10.0, 0.0), c, 8.0, 1.0))
    }

    @Test fun arcSamplingKeepsRadius() {
        val c = Pt(3.0, -2.0)
        val arc = GeometryMath.arcPoints(c, 40.0, 0.0, PI, 0.25)
        assertTrue(arc.size >= 9)
        for (p in arc) assertEquals(40.0, p.distanceTo(c), 1e-6)
        assertEquals(40.0, arc.first().x - c.x, 1e-6)
        assertEquals(-40.0, arc.last().x - c.x, 1e-6)
    }
}
