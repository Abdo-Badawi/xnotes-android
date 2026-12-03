package com.xnotes.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xnotes.canvas.Ruler
import com.xnotes.canvas.RulerButton
import com.xnotes.canvas.RulerMath
import com.xnotes.canvas.GeometryGuide
import com.xnotes.canvas.GeometryToolKind
import com.xnotes.ui.theme.LocalPalette
import com.xnotes.ui.theme.toComposeColor
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.min

/**
 * Draws the canvas's straightedge over the GL surface. The band, ticks, rotation handles and lock
 * buttons are the same geometry the paged ruler uses; input is handled by the canvas interaction
 * layer, so this overlay never takes a touch.
 */
@Composable
fun CanvasRulerOverlay(canvas: com.xnotes.ui.InfiniteEditor) {
    // Read the revisions so a move or turn repaints the overlay.
    @Suppress("UNUSED_VARIABLE")
    val rulerTick = canvas.rulerTick
    @Suppress("UNUSED_VARIABLE")
    val geometryTick = canvas.geometryTick
    val guides = listOf(canvas.compass, canvas.protractor, canvas.setSquare)
    if (!canvas.rulerVisible && guides.none { it.visible }) return
    val ruler = canvas.ruler
    val palette = LocalPalette.current
    val dpi = canvas.document.dpi
    val zoom = canvas.viewport.zoom
    val density = androidx.compose.ui.platform.LocalDensity.current.density
    val labelPaint = androidx.compose.runtime.remember {
        android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = android.graphics.Paint.Align.CENTER
        }
    }
    labelPaint.color = palette.textDim.toComposeColor().toArgb()
    labelPaint.textSize = 5f * density

    Canvas(Modifier.fillMaxSize()) {
        for (guide in guides) if (guide.visible) drawGeometryGuide(guide, dpi, zoom, density, palette, labelPaint)
        if (!canvas.rulerVisible) return@Canvas
        val vw = size.width.toDouble()
        val vh = size.height.toDouble()
        val d = ruler.direction()
        var sMin = Double.MAX_VALUE
        var sMax = -Double.MAX_VALUE
        for (c in listOf(
            Offset(0f, 0f), Offset(vw.toFloat(), 0f),
            Offset(0f, vh.toFloat()), Offset(vw.toFloat(), vh.toFloat()),
        )) {
            val s = (c.x - ruler.center.x) * d.x + (c.y - ruler.center.y) * d.y
            if (s < sMin) sMin = s
            if (s > sMax) sMax = s
        }
        val pad = 4.0 * density
        sMin -= pad
        sMax += pad
        val quad = ruler.bodyQuad(sMin, sMax)

        val body = Path().apply {
            moveTo(quad[0].x.toFloat(), quad[0].y.toFloat())
            lineTo(quad[1].x.toFloat(), quad[1].y.toFloat())
            lineTo(quad[2].x.toFloat(), quad[2].y.toFloat())
            lineTo(quad[3].x.toFloat(), quad[3].y.toFloat())
            close()
        }
        drawPath(body, palette.panel.toComposeColor().copy(alpha = if (palette.isDark) 0.60f else 0.50f))
        drawLine(palette.textDim.toComposeColor(), quad[0].let { Offset(it.x.toFloat(), it.y.toFloat()) }, quad[1].let { Offset(it.x.toFloat(), it.y.toFloat()) }, 1.2f)
        drawLine(palette.textDim.toComposeColor(), quad[3].let { Offset(it.x.toFloat(), it.y.toFloat()) }, quad[2].let { Offset(it.x.toFloat(), it.y.toFloat()) }, 1.2f)

        drawTicks(ruler, dpi, zoom, density, palette.text.toComposeColor(), sMin, sMax, labelPaint)
        drawHandles(ruler, density, palette.text.toComposeColor(), palette.textDim.toComposeColor(), palette.menuBg.toComposeColor())
        drawButtons(ruler, density, palette.text.toComposeColor(), palette.textDim.toComposeColor(), palette.menuBg.toComposeColor(), palette.border.toComposeColor())
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawTicks(
    ruler: Ruler,
    dpi: Int,
    zoom: Double,
    density: Float,
    ink: Color,
    sMin: Double,
    sMax: Double,
    labelPaint: android.graphics.Paint,
) {
    val cmPx = RulerMath.contentPxPerCm(dpi) * zoom
    if (cmPx <= 0.0) return
    val d = ruler.direction()
    val n = ruler.normal()
    val half = ruler.thicknessPx / 2.0
    val showMinor = cmPx >= 46.0
    val showLabels = cmPx >= 26.0
    val unit = if (showMinor) cmPx / 10.0 else cmPx
    val unitsPerLabel = if (showMinor) 10 else 1
    val step = if (showMinor || cmPx >= 12.0) 1 else 5
    var j = ceil(sMin / unit).toInt()
    val last = floor(sMax / unit).toInt()
    while (j <= last) {
        if (step == 1 || j % step == 0) {
            val mid = ruler.center + d * (j * unit)
            val top = mid + n * half
            val bottom = mid - n * half
            val len = when {
                !showMinor || j % 10 == 0 -> half * 0.46
                j % 5 == 0 -> half * 0.30
                else -> half * 0.18
            }
            drawLine(ink, top.offset(), (top - n * len).offset(), 1f * density)
            drawLine(ink, bottom.offset(), (bottom + n * len).offset(), 1f * density)
            if (showLabels && j % unitsPerLabel == 0) {
                val label = (kotlin.math.abs(j) / unitsPerLabel).toString()
                drawIntoCanvas { canvas ->
                    canvas.nativeCanvas.drawText(label, mid.x.toFloat(), mid.y.toFloat() + labelPaint.textSize * 0.35f, labelPaint)
                }
            }
        }
        j++
    }
    // A hairline down the middle keeps the band reading as one straightedge at any zoom.
    drawLine(ink.copy(alpha = 0.5f), (ruler.center + d * sMin).offset(), (ruler.center + d * sMax).offset(), 1f)
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawHandles(
    ruler: Ruler,
    density: Float,
    ink: Color,
    dim: Color,
    fill: Color,
) {
    val dist = 0.30 * min(size.width, size.height).toDouble()
    val radius = ruler.handleRadiusPx().toFloat()
    for (h in ruler.handleCenters(dist)) {
        val o = h.offset()
        drawCircle(fill.copy(alpha = 0.95f), radius, o)
        drawCircle(ink, radius, o, style = Stroke(width = 1.4f * density))
        val r = radius * 0.5f
        drawArc(dim, 25f, 130f, false, o - Offset(r, r), androidx.compose.ui.geometry.Size(r * 2, r * 2), style = Stroke(1.3f * density))
        drawArc(dim, 205f, 130f, false, o - Offset(r, r), androidx.compose.ui.geometry.Size(r * 2, r * 2), style = Stroke(1.3f * density))
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawButtons(
    ruler: Ruler,
    density: Float,
    ink: Color,
    dim: Color,
    fill: Color,
    border: Color,
) {
    val radius = ruler.buttonRadiusPx().toFloat()
    for ((button, center) in ruler.buttonCenters()) {
        val o = center.offset()
        drawCircle(fill.copy(alpha = 0.95f), radius, o)
        drawCircle(if (if (button == RulerButton.LOCK_POS) ruler.lockPosition else ruler.lockAngle) ink else border, radius, o, style = Stroke(1.3f * density))
        val s = radius * 0.5f
        if (button == RulerButton.LOCK_POS) {
            drawCircle(dim, s * 0.45f, o, style = Stroke(1.4f * density))
            drawLine(dim, o + Offset(0f, -s), o + Offset(0f, -s * 0.5f), 1.4f * density)
            drawLine(dim, o + Offset(0f, s * 0.5f), o + Offset(0f, s), 1.4f * density)
            drawLine(dim, o + Offset(-s, 0f), o + Offset(-s * 0.5f, 0f), 1.4f * density)
            drawLine(dim, o + Offset(s * 0.5f, 0f), o + Offset(s, 0f), 1.4f * density)
        } else {
            val v = o + Offset(-s, s)
            drawLine(dim, v, o + Offset(s, s), 1.4f * density)
            drawLine(dim, v, o + Offset(s, -s), 1.4f * density)
            drawArc(dim, 0f, 315f, false, v - Offset(s * 0.9f, s * 0.9f), androidx.compose.ui.geometry.Size(s * 1.8f, s * 1.8f), style = Stroke(1.4f * density))
        }
    }
}


private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawGeometryGuide(
    guide: GeometryGuide,
    dpi: Int,
    zoom: Double,
    density: Float,
    palette: com.xnotes.ui.theme.Palette,
    labelPaint: android.graphics.Paint,
) {
    val edge = palette.textDim.toComposeColor()
    val accent = palette.accent.toComposeColor()
    val ink = palette.text.toComposeColor()
    val body = palette.panel.toComposeColor().copy(alpha = if (palette.isDark) 0.30f else 0.24f)
    val edgeWidth = 1.4f * density
    val d = guide.direction()
    val n = guide.normal()
    val r = guide.sizePx
    val c = guide.center.offset()
    when (guide.kind) {
        GeometryToolKind.COMPASS -> {
            drawCircle(body, r.toFloat(), c)
            drawCircle(edge, r.toFloat(), c, style = Stroke(edgeWidth))
            drawLine(accent, c, guide.radiusHandle().offset(), 1.2f * density)
            val s = 8f * density
            drawLine(edge, Offset(c.x - s, c.y), Offset(c.x + s, c.y), edgeWidth)
            drawLine(edge, Offset(c.x, c.y - s), Offset(c.x, c.y + s), edgeWidth)
        }
        GeometryToolKind.PROTRACTOR -> {
            val path = Path()
            guide.protractorArc(56).forEachIndexed { i, p ->
                if (i == 0) path.moveTo(p.x.toFloat(), p.y.toFloat()) else path.lineTo(p.x.toFloat(), p.y.toFloat())
            }
            path.lineTo(c.x, c.y)
            path.close()
            drawPath(path, body)
            drawPath(path, edge, style = Stroke(edgeWidth))
            drawLine(edge, (guide.center - d * r).offset(), (guide.center + d * r).offset(), edgeWidth)
            val small = android.graphics.Paint(labelPaint)
            for (deg in 0..180 step 5) {
                val a = guide.angleRad + Math.PI + Math.PI * deg / 180.0
                val dir = Offset(kotlin.math.cos(a).toFloat(), kotlin.math.sin(a).toFloat())
                val outer = Offset(c.x + dir.x * r.toFloat(), c.y + dir.y * r.toFloat())
                val len = if (deg % 10 == 0) 13f * density else 7f * density
                drawLine(edge, outer, Offset(outer.x - dir.x * len, outer.y - dir.y * len), 1f * density)
                if (deg % 30 == 0) {
                    val at = Offset(c.x + dir.x * (r.toFloat() - 24f * density), c.y + dir.y * (r.toFloat() - 24f * density))
                    drawIntoCanvas { canvas -> canvas.nativeCanvas.drawText(deg.toString(), at.x, at.y, small) }
                }
            }
        }
        GeometryToolKind.SET_SQUARE -> {
            val corners = guide.setSquareCorners().map { it.offset() }
            val path = Path().apply {
                moveTo(corners[0].x, corners[0].y)
                lineTo(corners[1].x, corners[1].y)
                lineTo(corners[2].x, corners[2].y)
                close()
            }
            drawPath(path, body)
            drawPath(path, edge, style = Stroke(edgeWidth))
            val cm = RulerMath.contentPxPerCm(dpi) * zoom
            if (cm > 0.0) {
                val step = if (cm < 6.0 * density) kotlin.math.ceil(6.0 * density / cm).toInt() else 1
                for (leg in listOf(corners[1] - corners[0], corners[2] - corners[0])) {
                    val len = kotlin.math.hypot(leg.x.toDouble(), leg.y.toDouble())
                    if (len < 1e-6) continue
                    val ux = (leg.x / len).toFloat()
                    val uy = (leg.y / len).toFloat()
                    var k = step
                    while (k * cm <= len) {
                        val px = corners[0].x + ux * (k * cm).toFloat()
                        val py = corners[0].y + uy * (k * cm).toFloat()
                        val major = k % (5 * step) == 0
                        val tick = if (major) 10f * density else 5f * density
                        drawLine(edge, Offset(px, py), Offset(px - uy * tick, py + ux * tick), 1f * density)
                        k += step
                    }
                }
            }
        }
        GeometryToolKind.RULER -> Unit
    }
    drawGuideHandle(guide.center, density, palette, centre = true)
    drawGuideHandle(guide.radiusHandle(), density, palette, centre = false)
    if (guide.hasRotateHandle()) drawGuideHandle(guide.rotateHandle(), density, palette, centre = false, rotate = true)
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawGuideHandle(
    at: com.xnotes.core.geometry.Pt,
    density: Float,
    palette: com.xnotes.ui.theme.Palette,
    centre: Boolean,
    rotate: Boolean = false,
) {
    val o = at.offset()
    val radius = 9f * density
    val ink = palette.text.toComposeColor()
    val dim = palette.textDim.toComposeColor()
    drawCircle(palette.menuBg.toComposeColor().copy(alpha = 0.95f), radius, o)
    drawCircle(ink, radius, o, style = Stroke(1.3f * density))
    if (centre) {
        val s = radius * 0.55f
        drawLine(dim, Offset(o.x - s, o.y), Offset(o.x + s, o.y), 1.3f * density)
        drawLine(dim, Offset(o.x, o.y - s), Offset(o.x, o.y + s), 1.3f * density)
    } else if (rotate) {
        val s = radius * 0.55f
        drawArc(dim, 20f, 280f, false, Offset(o.x - s, o.y - s), androidx.compose.ui.geometry.Size(s * 2, s * 2), style = Stroke(1.3f * density))
        val tip = Offset(o.x + s, o.y - s * 1.05f)
        drawLine(dim, Offset(o.x + s * 0.55f, o.y - s * 0.55f), tip, 1.3f * density)
        drawLine(dim, tip, Offset(o.x + s * 1.05f, o.y - s * 0.4f), 1.3f * density)
    } else {
        drawCircle(dim, radius * 0.36f, o)
    }
}

private fun com.xnotes.core.geometry.Pt.offset(): Offset = Offset(x.toFloat(), y.toFloat())
