package com.xnotes.canvas.geometry

import com.xnotes.canvas.GeometryGuide
import com.xnotes.canvas.GeometryToolKind
import com.xnotes.canvas.RulerMath
import com.xnotes.canvas.SetSquareProfile
import com.xnotes.core.geometry.Pt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sqrt

class GeometryPaintModelTest {

    private fun guide(kind: GeometryToolKind) =
        GeometryGuide(kind).apply { placeDefault(1000.0, 800.0, 1.0) }

    @Test fun compassHasRingRadiusAndHandles() {
        val g = guide(GeometryToolKind.COMPASS)
        val model = g.paintModel(150, 1.0, 1.0)
        assertEquals(1, model.circles.size)
        assertEquals(g.sizePx, model.circles[0].radius, 1e-9)
        assertTrue(model.handles.any { it.kind == PaintHandleKind.MOVE })
        assertTrue(model.handles.any { it.kind == PaintHandleKind.RESIZE })
        assertTrue(model.handles.any { it.kind == PaintHandleKind.PENCIL })
        assertTrue(model.handles.any { it.kind == PaintHandleKind.ROTATE })
        assertTrue(model.handles.any { it.kind == PaintHandleKind.CLOSE })
        assertFalse(model.handles.any { it.kind == PaintHandleKind.MEASURE })
    }

    @Test fun protractorTicksLabelsAndMeasureGrip() {
        val g = guide(GeometryToolKind.PROTRACTOR)
        val model = g.paintModel(150, 1.0, 1.0)
        // 37 five-degree ticks (0..180 inclusive) plus the baseline.
        assertTrue(model.lines.size >= 38)
        // 0,30,60,90,120,150,180.
        assertEquals(7, model.labels.count { it.role == PaintRole.DIM })
        assertTrue(model.handles.any { it.kind == PaintHandleKind.MEASURE })
        assertTrue(model.handles.any { it.kind == PaintHandleKind.ROTATE })
    }

    @Test fun protractorReadoutAppearsWhenTheArmMoves() {
        val g = guide(GeometryToolKind.PROTRACTOR)
        g.measureAngleRad = g.angleRad + Math.PI / 4.0
        val model = g.paintModel(150, 1.0, 1.0)
        assertTrue(model.labels.any { it.text == "45°" })
    }

    @Test fun setSquareDefaultIs45AndThirtySixtyUsesTheLongFactor() {
        val g = guide(GeometryToolKind.SET_SQUARE)
        val c = g.setSquareCorners()
        val legA = (c[1] - c[0]).length()
        val legB = (c[2] - c[0]).length()
        assertEquals(legA, legB, 1e-9)
        assertEquals(g.sizePx * sqrt(2.0), (c[2] - c[1]).length(), 1e-9)

        g.profile = SetSquareProfile.TRIANGLE_30_60
        val t = g.setSquareCorners()
        assertEquals(g.sizePx, (t[1] - t[0]).length(), 1e-9)
        assertEquals(g.sizePx * sqrt(3.0), (t[2] - t[0]).length(), 1e-9)
        assertEquals(2.0 * g.sizePx, (t[2] - t[1]).length(), 1e-9)
    }

    @Test fun setSquareTicksIncludeTheHypotenuse() {
        val g = guide(GeometryToolKind.SET_SQUARE)
        val model = g.paintModel(150, 0.3, 1.0)
        assertTrue(model.polylines.any { it.points.size == 2 })
        assertTrue(model.labels.any { it.text.endsWith("cm") })
    }

    @Test fun compassRadiusLabelTracksSizeRotationAndCalibration() {
        val g = guide(GeometryToolKind.COMPASS)
        val firstCm = RulerMath.viewportLenToCm(g.sizePx, 1.0, 150)
        val first = g.paintModel(150, 1.0, 1.0)
        assertTrue(first.labels.any { it.text == "%.1f cm".format(firstCm) })

        g.sizePx = 300.0
        val secondCm = RulerMath.viewportLenToCm(300.0, 1.0, 150)
        val second = g.paintModel(150, 1.0, 1.0)
        assertTrue(second.labels.any { it.text == "%.1f cm".format(secondCm) })

        val labelBefore = second.labels.first { it.text.endsWith("cm") }.at
        g.angleRad = Math.PI / 2.0
        val rotated = g.paintModel(150, 1.0, 1.0)
        val labelAfter = rotated.labels.first { it.text.endsWith("cm") }.at
        assertTrue(labelBefore != labelAfter)
        assertTrue(rotated.labels.any { it.text == "%.1f cm".format(secondCm) })
    }

    @Test fun setSquareMarkingsScaleWithTheTriangle() {
        val g = guide(GeometryToolKind.SET_SQUARE)
        val cmPx = RulerMath.contentPxPerCm(150) * 1.0
        g.sizePx = 80.0
        val smallGrad = g.setSquareGraduation(cmPx, 1.0)
        val small = g.paintModel(150, 1.0, 1.0)
        g.sizePx = 400.0
        val largeGrad = g.setSquareGraduation(cmPx, 1.0)
        val large = g.paintModel(150, 1.0, 1.0)

        assertTrue(largeGrad.majorStepCm > smallGrad.majorStepCm)
        assertTrue(maxMajorTick(small) < maxMajorTick(large))
        assertTrue(maxCmLabelSize(small) < maxCmLabelSize(large))
    }

    @Test fun setSquareLabelsStayReadableAndOutsideTheTriangle() {
        val g = guide(GeometryToolKind.SET_SQUARE)
        for (size in listOf(g.minSizePx(1.0), 175.0, g.maxSizePx(1.0))) {
            g.sizePx = size
            val model = g.paintModel(150, 1.0, 1.0)
            val cmLabels = model.labels.filter { it.text.endsWith("cm") }
            assertTrue(cmLabels.isNotEmpty())
            for (label in cmLabels) {
                assertTrue(label.sizeDp in 4.0..9.0 + 1e-9)
                assertFalse(g.bodyContains(label.at, 1.0))
            }
        }
    }

    @Test fun bothSetSquareProfilesShowTheirAngleMarkings() {
        val g = guide(GeometryToolKind.SET_SQUARE)
        val square = g.paintModel(150, 1.0, 1.0).labels.map { it.text }
        assertTrue(square.contains("90°"))
        assertTrue(square.contains("45°"))

        g.profile = SetSquareProfile.TRIANGLE_30_60
        val triangle = g.paintModel(150, 1.0, 1.0).labels.map { it.text }
        assertTrue(triangle.contains("90°"))
        assertTrue(triangle.contains("60°"))
        assertTrue(triangle.contains("30°"))
    }

    @Test fun compassRadiusLabelSizeIsClampedAtExtremeSizes() {
        val g = guide(GeometryToolKind.COMPASS)
        for (size in listOf(g.minSizePx(1.0), g.maxSizePx(1.0))) {
            g.sizePx = size
            val label = g.paintModel(150, 1.0, 1.0).labels.first { it.text.endsWith("cm") }
            assertTrue(label.sizeDp in 4.5..8.0 + 1e-9)
        }
    }

    private fun maxMajorTick(model: GeometryPaintModel): Double =
        model.polylines
            .filter { it.points.size == 2 && it.widthDp == 1.0 }
            .maxOfOrNull { it.points[0].distanceTo(it.points[1]) } ?: 0.0

    private fun maxCmLabelSize(model: GeometryPaintModel): Double =
        model.labels.filter { it.text.endsWith("cm") }.maxOfOrNull { it.sizeDp } ?: 0.0

    @Test fun paintModelIsCachedUntilThePoseChanges() {
        val g = guide(GeometryToolKind.COMPASS)
        val first = g.paintModel(150, 1.0, 1.0)
        val second = g.paintModel(150, 1.0, 1.0)
        assertTrue(first === second)
        g.center = Pt(10.0, 10.0)
        val third = g.paintModel(150, 1.0, 1.0)
        assertFalse(first === third)
    }
}
