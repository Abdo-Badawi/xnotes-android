package com.xnotes.canvas.geometry

import com.xnotes.canvas.GeometryGuide
import com.xnotes.canvas.GeometryToolKind
import com.xnotes.canvas.RulerMath
import com.xnotes.core.geometry.Pt
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/** Which palette colour a paint primitive should use. */
enum class PaintRole { EDGE, ACCENT, INK, DIM }

/** Which grip a handle represents. */
enum class PaintHandleKind { MOVE, RESIZE, ROTATE, MEASURE, PENCIL, CLOSE }

data class PaintLine(val a: Pt, val b: Pt, val widthDp: Double, val role: PaintRole)

data class PaintPolyline(val points: List<Pt>, val widthDp: Double, val role: PaintRole)

data class PaintFillPolygon(val points: List<Pt>, val alpha: Float)

data class PaintFillCircle(val center: Pt, val radius: Double, val alpha: Float)

data class PaintCircle(val center: Pt, val radius: Double, val widthDp: Double, val role: PaintRole)

data class PaintLabel(val text: String, val at: Pt, val sizeDp: Double, val role: PaintRole)

data class PaintHandle(val at: Pt, val kind: PaintHandleKind)

/**
 * The surface-independent description of a finite geometry guide in viewport space. The paged
 * [com.xnotes.core.pal.Renderer] adapter and the Compose overlay both rasterise this same model, so
 * their labels, ticks and handle positions cannot drift apart.
 */
class GeometryPaintModel(
    val fillCircles: List<PaintFillCircle>,
    val circles: List<PaintCircle>,
    val fillPolygons: List<PaintFillPolygon>,
    val lines: List<PaintLine>,
    val polylines: List<PaintPolyline>,
    val labels: List<PaintLabel>,
    val handles: List<PaintHandle>,
) {
    companion object {
        private const val BODY_ALPHA = 0.14f
        private const val EDGE_DP = 1.4
        private const val INK_DP = 1.2

        fun build(guide: GeometryGuide, dpi: Int, zoom: Double, density: Double): GeometryPaintModel {
            val circles = ArrayList<PaintCircle>()
            val fillCircles = ArrayList<PaintFillCircle>()
            val polygons = ArrayList<PaintFillPolygon>()
            val lines = ArrayList<PaintLine>()
            val polylines = ArrayList<PaintPolyline>()
            val labels = ArrayList<PaintLabel>()
            val handles = ArrayList<PaintHandle>()

            when (guide.kind) {
                GeometryToolKind.COMPASS -> buildCompass(guide, dpi, zoom, density, circles, fillCircles, lines, labels, handles)
                GeometryToolKind.PROTRACTOR ->
                    buildProtractor(guide, density, polygons, polylines, lines, labels, handles)
                GeometryToolKind.SET_SQUARE ->
                    buildSetSquare(guide, dpi, zoom, density, polygons, polylines, labels, handles)
                GeometryToolKind.RULER -> Unit
            }

            return GeometryPaintModel(
                fillCircles = fillCircles,
                circles = circles,
                fillPolygons = polygons,
                lines = lines,
                polylines = polylines,
                labels = labels,
                handles = handles,
            )
        }

        private fun buildCompass(
            g: GeometryGuide,
            dpi: Int,
            zoom: Double,
            density: Double,
            circles: MutableList<PaintCircle>,
            fillCircles: MutableList<PaintFillCircle>,
            lines: MutableList<PaintLine>,
            labels: MutableList<PaintLabel>,
            handles: MutableList<PaintHandle>,
        ) {
            fillCircles.add(PaintFillCircle(g.center, g.sizePx, BODY_ALPHA))
            circles.add(PaintCircle(g.center, g.sizePx, EDGE_DP, PaintRole.EDGE))
            lines.add(PaintLine(g.center, g.radiusHandle(), INK_DP, PaintRole.ACCENT))
            lines.add(PaintLine(g.center, g.pencilHandle(), 1.0, PaintRole.DIM))
            val cross = 8.0 * density
            lines.add(PaintLine(g.center - Pt(cross, 0.0), g.center + Pt(cross, 0.0), 1.0, PaintRole.EDGE))
            lines.add(PaintLine(g.center - Pt(0.0, cross), g.center + Pt(0.0, cross), 1.0, PaintRole.EDGE))

            // Live radius in real content centimetres, using the same calibration as the ruler.
            val scale = (g.sizePx / (130.0 * density)).coerceIn(0.5, 2.0)
            val labelSize = (6.5 * scale).coerceIn(4.5, 8.0) * density
            val offset = (14.0 * scale).coerceIn(8.0, 20.0) * density
            val at = g.center + g.direction() * (g.sizePx * 0.58) + g.normal() * offset
            val cm = RulerMath.viewportLenToCm(g.sizePx, zoom, dpi)
            labels.add(PaintLabel("%.1f cm".format(cm), at, labelSize, PaintRole.INK))

            handles.add(PaintHandle(g.center, PaintHandleKind.MOVE))
            handles.add(PaintHandle(g.radiusHandle(), PaintHandleKind.RESIZE))
            handles.add(PaintHandle(g.pencilHandle(), PaintHandleKind.PENCIL))
            if (g.hasRotateHandle()) handles.add(PaintHandle(g.rotateHandle(), PaintHandleKind.ROTATE))
            if (g.hasCloseHandle()) handles.add(PaintHandle(g.closeHandle(density), PaintHandleKind.CLOSE))
        }

        private fun buildProtractor(
            g: GeometryGuide,
            density: Double,
            polygons: MutableList<PaintFillPolygon>,
            polylines: MutableList<PaintPolyline>,
            lines: MutableList<PaintLine>,
            labels: MutableList<PaintLabel>,
            handles: MutableList<PaintHandle>,
        ) {
            val arc = g.protractorArc(56)
            polygons.add(PaintFillPolygon(arc + g.center, BODY_ALPHA))
            polylines.add(PaintPolyline(arc, EDGE_DP, PaintRole.EDGE))
            val d = g.direction()
            lines.add(PaintLine(g.center - d * g.sizePx, g.center + d * g.sizePx, 1.0, PaintRole.EDGE))

            for (deg in 0..180 step 5) {
                val a = g.angleRad + Math.PI + Math.PI * deg / 180.0
                val dir = Pt(cos(a), sin(a))
                val major = deg % 10 == 0
                val len = if (major) 13.0 * density else 7.0 * density
                val outer = g.center + dir * g.sizePx
                lines.add(PaintLine(outer, outer - dir * len, 1.0, PaintRole.EDGE))
                if (deg % 30 == 0) {
                    val at = g.center + dir * (g.sizePx - 24.0 * density)
                    labels.add(PaintLabel(deg.toString(), at, 6.5 * density, PaintRole.DIM))
                }
            }

            // The measuring arm, skipped when it lies on the baseline so it does not double the line.
            val measured = g.measuredDegrees()
            if (measured > 0.5) {
                val armDir = g.measureDirection()
                val armEnd = g.center + armDir * g.sizePx
                lines.add(PaintLine(g.center, armEnd, INK_DP, PaintRole.ACCENT))
                val readoutAt = g.center + armDir * (g.sizePx * 0.78)
                labels.add(PaintLabel("%.0f°".format(measured), readoutAt, 8.0 * density, PaintRole.INK))
            }

            handles.add(PaintHandle(g.center, PaintHandleKind.MOVE))
            handles.add(PaintHandle(g.radiusHandle(), PaintHandleKind.RESIZE))
            if (g.hasMeasureHandle()) handles.add(PaintHandle(g.measureHandle(), PaintHandleKind.MEASURE))
            if (g.hasRotateHandle()) handles.add(PaintHandle(g.rotateHandle(), PaintHandleKind.ROTATE))
            if (g.hasCloseHandle()) handles.add(PaintHandle(g.closeHandle(density), PaintHandleKind.CLOSE))
        }

        private fun buildSetSquare(
            g: GeometryGuide,
            dpi: Int,
            zoom: Double,
            density: Double,
            polygons: MutableList<PaintFillPolygon>,
            polylines: MutableList<PaintPolyline>,
            labels: MutableList<PaintLabel>,
            handles: MutableList<PaintHandle>,
        ) {
            val corners = g.setSquareCorners()
            polygons.add(PaintFillPolygon(corners, BODY_ALPHA))
            polylines.add(PaintPolyline(corners + corners.first(), EDGE_DP, PaintRole.EDGE))

            val cmPx = RulerMath.contentPxPerCm(dpi) * zoom
            if (cmPx > 0.0) {
                val centroid = Pt(
                    (corners[0].x + corners[1].x + corners[2].x) / 3.0,
                    (corners[0].y + corners[1].y + corners[2].y) / 3.0,
                )
                // Visual weight follows the triangle; text and ticks have readable clamps.
                val scale = (g.sizePx / (175.0 * density)).coerceIn(0.35, 2.5)
                val majorLen = (10.0 * scale).coerceIn(3.5, 18.0) * density
                val minorLen = (5.0 * scale).coerceIn(2.0, 9.0) * density
                val labelSize = (6.0 * scale).coerceIn(4.0, 9.0) * density
                val labelPad = (8.0 * scale).coerceIn(3.0, 12.0) * density
                // Zoomed far out a centimetre is only a few pixels: mark every nth one instead.
                val graduation = g.setSquareGraduation(cmPx, density)
                for (i in corners.indices) {
                    drawEdgeTicks(
                        a = corners[i],
                        b = corners[(i + 1) % corners.size],
                        centroid = centroid,
                        cmPx = cmPx,
                        majorStepCm = graduation.majorStepCm,
                        minorStepCm = graduation.minorStepCm,
                        majorLen = majorLen,
                        minorLen = minorLen,
                        labelSize = labelSize,
                        labelPad = labelPad,
                        polylines = polylines,
                        labels = labels,
                    )
                }
                // Angle markings sit inside near each vertex, scaled with the triangle.
                val inset = (26.0 * scale).coerceIn(12.0, 34.0) * density
                val angleSize = (6.5 * scale).coerceIn(4.5, 9.0) * density
                for (i in corners.indices) {
                    val vertex = corners[i]
                    val toward = centroid - vertex
                    val offset = minOf(inset, toward.length() * 0.7)
                    val at = vertex + toward.normalized() * offset
                    val deg = angleAt(vertex, corners[(i + 1) % 3], corners[(i + 2) % 3]).roundToInt()
                    labels.add(PaintLabel("$deg°", at, angleSize, PaintRole.DIM))
                }
            }

            handles.add(PaintHandle(g.center, PaintHandleKind.MOVE))
            handles.add(PaintHandle(g.radiusHandle(), PaintHandleKind.RESIZE))
            if (g.hasRotateHandle()) handles.add(PaintHandle(g.rotateHandle(), PaintHandleKind.ROTATE))
            if (g.hasCloseHandle()) handles.add(PaintHandle(g.closeHandle(density), PaintHandleKind.CLOSE))
        }

        private fun drawEdgeTicks(
            a: Pt,
            b: Pt,
            centroid: Pt,
            cmPx: Double,
            majorStepCm: Double,
            minorStepCm: Double,
            majorLen: Double,
            minorLen: Double,
            labelSize: Double,
            labelPad: Double,
            polylines: MutableList<PaintPolyline>,
            labels: MutableList<PaintLabel>,
        ) {
            val leg = b - a
            val length = leg.length()
            if (length < 1e-6 || cmPx <= 0.0 || minorStepCm <= 0.0) return
            val u = leg.normalized()
            var n = u.perp()
            // n points into the triangle; ticks run inward, labels sit outside so they cannot cover it.
            if ((centroid - a).let { it.x * n.x + it.y * n.y } < 0.0) n = n * -1.0
            val majorEvery = (majorStepCm / minorStepCm).roundToInt().coerceAtLeast(1)
            var index = 1
            while (index * minorStepCm * cmPx <= length) {
                val cm = index * minorStepCm
                val p = a + u * (cm * cmPx)
                val major = index % majorEvery == 0
                val len = if (major) majorLen else minorLen
                polylines.add(
                    PaintPolyline(
                        listOf(p, p + n * len),
                        if (major) 1.0 else 0.8,
                        PaintRole.EDGE,
                    ),
                )
                if (major) {
                    labels.add(
                        PaintLabel(
                            formatCm(cm),
                            p - n * (len + labelPad),
                            labelSize,
                            PaintRole.DIM,
                        ),
                    )
                }
                index++
            }
        }

        private fun formatCm(cm: Double): String {
            val rounded = kotlin.math.round(cm)
            return if (kotlin.math.abs(cm - rounded) < 1e-6) "${rounded.toInt()} cm" else "%.1f cm".format(cm)
        }

        private fun angleAt(a: Pt, b: Pt, c: Pt): Double {
            val u = b - a
            val v = c - a
            val denom = u.length() * v.length()
            if (denom < 1e-12) return 0.0
            val cos = ((u.x * v.x + u.y * v.y) / denom).coerceIn(-1.0, 1.0)
            return Math.toDegrees(acos(cos))
        }
    }
}
