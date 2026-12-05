package com.xnotes.canvas.geometry

import com.xnotes.core.geometry.Pt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

class CompassDrawingTest {

    private val center = Pt(100.0, 100.0)
    private val radius = 80.0

    private fun pointer(angle: Double): Pt =
        center + Pt(cos(angle), sin(angle)) * radius

    private fun sweep(start: Double, vararg angles: Double): List<Double> {
        val drawing = CompassDrawing(center, radius, start)
        val out = ArrayList<Double>()
        for (a in angles) out.addAll(drawing.update(pointer(a)))
        return out
    }

    @Test fun clockwiseFullCircle() {
        val drawing = CompassDrawing(center, radius, 0.0)
        for (deg in listOf(90.0, 180.0, 270.0, 360.0)) {
            drawing.update(pointer(Math.toRadians(deg)))
        }
        assertEquals(2.0 * PI, drawing.sweepRad, 1e-6)
        assertTrue(drawing.hasArc())
        assertEquals(2.0 * PI, drawing.angleRad, 1e-6)
    }

    @Test fun counterClockwiseFullCircle() {
        val drawing = CompassDrawing(center, radius, 0.0)
        for (deg in listOf(-90.0, -180.0, -270.0, -360.0)) {
            drawing.update(pointer(Math.toRadians(deg)))
        }
        assertEquals(-2.0 * PI, drawing.sweepRad, 1e-6)
        assertEquals(-2.0 * PI, drawing.angleRad, 1e-6)
    }

    @Test fun differentStartAnglesAndPartialSweeps() {
        val start = Math.toRadians(137.0)
        val drawing = CompassDrawing(center, radius, start)
        drawing.update(pointer(start + Math.toRadians(90.0)))
        assertEquals(Math.toRadians(90.0), drawing.sweepRad, 1e-6)
        assertEquals(start + Math.toRadians(90.0), drawing.angleRad, 1e-6)
    }

    @Test fun emittedPointsAreSmoothDistinctAndKeepTheRadius() {
        val drawing = CompassDrawing(center, radius, 0.0)
        val emitted = ArrayList<Double>()
        for (deg in listOf(15.0, 70.0, 160.0, 250.0, 340.0)) {
            emitted.addAll(drawing.update(pointer(Math.toRadians(deg))))
        }
        assertTrue(emitted.size > 10)
        val step = CompassDrawing.angularStep(radius, 0.5)
        var previous = 0.0
        for (a in emitted) {
            val gap = abs(a - previous)
            assertTrue(gap > 1e-9)
            assertTrue(gap <= step + 1e-6)
            val p = center + Pt(cos(a), sin(a)) * radius
            assertEquals(radius, p.distanceTo(center), 1e-6)
            previous = a
        }
    }

    @Test fun reversalAndOverrunDoNotDrawOverTheSameArcAgain() {
        val drawing = CompassDrawing(center, radius, 0.0)
        drawing.update(pointer(Math.toRadians(120.0)))
        val before = drawing.sweepRad
        assertTrue(drawing.update(pointer(Math.toRadians(90.0))).isEmpty())
        assertEquals(before, drawing.sweepRad, 1e-9)
        for (deg in listOf(240.0, 360.0, 540.0, 720.0, 900.0)) {
            drawing.update(pointer(Math.toRadians(deg)))
        }
        assertEquals(2.0 * PI, drawing.sweepRad, 1e-6)
    }

    @Test fun aTapIsNotAnArc() {
        val drawing = CompassDrawing(center, radius, 0.0)
        assertFalse(drawing.hasArc())
        assertTrue(drawing.update(pointer(0.0)).isEmpty())
        assertFalse(drawing.hasArc())
    }
}
