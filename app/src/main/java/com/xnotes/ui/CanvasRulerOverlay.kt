package com.xnotes.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import com.xnotes.canvas.Ruler
import com.xnotes.canvas.RulerButton
import com.xnotes.canvas.RulerMath
import com.xnotes.canvas.geometry.GeometryPaintModel
import com.xnotes.canvas.geometry.PaintHandleKind
import com.xnotes.canvas.geometry.PaintRole
import com.xnotes.core.geometry.Pt
import com.xnotes.ui.theme.LocalPalette
import com.xnotes.ui.theme.Palette
import com.xnotes.ui.theme.toComposeColor
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.min

/**
 * Draws the canvas's straightedge and finite geometry guides over the GL surface. Both the paged and
 * infinite canvases rasterise the same [GeometryPaintModel], so their labels, ticks and handles stay
 * in step; input is handled by the canvas interaction layer, so this overlay never takes a touch.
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
        for (guide in guides) {
            if (guide.visible) {
                drawGeometryGuide(guide.paintModel(dpi, zoom, density.toDouble()), palette, density, labelPaint)
            }
        }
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
        drawLine(palette.textDim.toComposeColor(), quad[0].offset(), quad[1].offset(), 1.2f)
        drawLine(palette.textDim.toComposeColor(), quad[3].offset(), quad[2].offset(), 1.2f)

        drawTicks(ruler, dpi, zoom, density, palette.text.toComposeColor(), sMin, sMax, labelPaint)
        drawHandles(ruler, density, palette.text.toComposeColor(), palette.textDim.toComposeColor(), palette.menuBg.toComposeColor())
        drawButtons(ruler, density, palette.text.toComposeColor(), palette.textDim.toComposeColor(), palette.menuBg.toComposeColor(), palette.border.toComposeColor())

        // Live length readout while a stroke rides the ruler edge, matching the paged canvas.
        val snap = canvas.interaction.rulerSnapPoints()
        if (snap != null) {
            val (a, b, pen) = snap
            val cm = RulerMath.viewportLenToCm(a.distanceTo(b), zoom, dpi)
            drawReadout("%.1f cm".format(cm), pen + Pt(30.0, -30.0) * density.toDouble(), density, palette, labelPaint)
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawGeometryGuide(
    model: GeometryPaintModel,
    palette: Palette,
    density: Float,
    labelPaint: android.graphics.Paint,
) {
    val panel = palette.panel.toComposeColor()
    for (f in model.fillCircles) {
        drawCircle(panel.copy(alpha = f.alpha), f.radius.toFloat(), f.center.offset())
    }
    for (f in model.fillPolygons) {
        val path = Path().apply {
            f.points.forEachIndexed { i, p ->
                if (i == 0) moveTo(p.x.toFloat(), p.y.toFloat()) else lineTo(p.x.toFloat(), p.y.toFloat())
            }
            close()
        }
        drawPath(path, panel.copy(alpha = f.alpha))
    }
    for (c in model.circles) {
        drawCircle(paintColor(c.role, palette), c.radius.toFloat(), c.center.offset(), style = Stroke(c.widthDp.toFloat() * density))
    }
    for (line in model.lines) {
        drawLine(paintColor(line.role, palette), line.a.offset(), line.b.offset(), line.widthDp.toFloat() * density)
    }
    for (line in model.polylines) {
        if (line.points.size < 2) continue
        val path = Path().apply {
            line.points.forEachIndexed { i, p ->
                if (i == 0) moveTo(p.x.toFloat(), p.y.toFloat()) else lineTo(p.x.toFloat(), p.y.toFloat())
            }
        }
        drawPath(path, paintColor(line.role, palette), style = Stroke(line.widthDp.toFloat() * density))
    }
    for (label in model.labels) {
        labelPaint.textSize = label.sizeDp.toFloat() * density
        labelPaint.color = paintColor(label.role, palette).toArgb()
        drawIntoCanvas { canvas ->
            canvas.nativeCanvas.drawText(
                label.text,
                label.at.x.toFloat(),
                label.at.y.toFloat() + labelPaint.textSize * 0.35f,
                labelPaint,
            )
        }
    }
    for (handle in model.handles) {
        drawGuideHandle(handle.at, density, palette, handle.kind)
    }
}

private fun paintColor(role: PaintRole, palette: Palette): Color = when (role) {
    PaintRole.EDGE -> palette.textDim.toComposeColor()
    PaintRole.ACCENT -> palette.accent.toComposeColor()
    PaintRole.INK -> palette.text.toComposeColor()
    PaintRole.DIM -> palette.textDim.toComposeColor()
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
        drawArc(dim, 25f, 130f, false, o - Offset(r, r), Size(r * 2, r * 2), style = Stroke(1.3f * density))
        drawArc(dim, 205f, 130f, false, o - Offset(r, r), Size(r * 2, r * 2), style = Stroke(1.3f * density))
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
        val active = when (button) {
            RulerButton.LOCK_POS -> ruler.lockPosition
            RulerButton.LOCK_ANGLE -> ruler.lockAngle
            RulerButton.CLOSE -> false
        }
        drawCircle(if (active) ink else border, radius, o, style = Stroke(1.3f * density))
        val s = radius * 0.5f
        when (button) {
            RulerButton.LOCK_POS -> {
                drawCircle(dim, s * 0.45f, o, style = Stroke(1.4f * density))
                drawLine(dim, o + Offset(0f, -s), o + Offset(0f, -s * 0.5f), 1.4f * density)
                drawLine(dim, o + Offset(0f, s * 0.5f), o + Offset(0f, s), 1.4f * density)
                drawLine(dim, o + Offset(-s, 0f), o + Offset(-s * 0.5f, 0f), 1.4f * density)
                drawLine(dim, o + Offset(s * 0.5f, 0f), o + Offset(s, 0f), 1.4f * density)
            }
            RulerButton.LOCK_ANGLE -> {
                val v = o + Offset(-s, s)
                drawLine(dim, v, o + Offset(s, s), 1.4f * density)
                drawLine(dim, v, o + Offset(s, -s), 1.4f * density)
                drawArc(dim, 0f, 315f, false, v - Offset(s * 0.9f, s * 0.9f), Size(s * 1.8f, s * 1.8f), style = Stroke(1.4f * density))
            }
            RulerButton.CLOSE -> {
                drawLine(dim, Offset(o.x - s, o.y - s), Offset(o.x + s, o.y + s), 1.5f * density)
                drawLine(dim, Offset(o.x - s, o.y + s), Offset(o.x + s, o.y - s), 1.5f * density)
            }
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawGuideHandle(
    at: Pt,
    density: Float,
    palette: Palette,
    kind: PaintHandleKind,
) {
    val o = at.offset()
    val radius = 9f * density
    val ink = palette.text.toComposeColor()
    val dim = palette.textDim.toComposeColor()
    drawCircle(palette.menuBg.toComposeColor().copy(alpha = 0.95f), radius, o)
    drawCircle(ink, radius, o, style = Stroke(1.3f * density))
    when (kind) {
        PaintHandleKind.MOVE -> {
            val s = radius * 0.55f
            drawLine(dim, Offset(o.x - s, o.y), Offset(o.x + s, o.y), 1.3f * density)
            drawLine(dim, Offset(o.x, o.y - s), Offset(o.x, o.y + s), 1.3f * density)
        }
        PaintHandleKind.ROTATE -> {
            val s = radius * 0.55f
            drawArc(dim, 20f, 280f, false, Offset(o.x - s, o.y - s), Size(s * 2, s * 2), style = Stroke(1.3f * density))
            val tip = Offset(o.x + s, o.y - s * 1.05f)
            drawLine(dim, Offset(o.x + s * 0.55f, o.y - s * 0.55f), tip, 1.3f * density)
            drawLine(dim, tip, Offset(o.x + s * 1.05f, o.y - s * 0.4f), 1.3f * density)
        }
        PaintHandleKind.MEASURE -> {
            val s = radius * 0.6f
            drawLine(dim, Offset(o.x - s, o.y + s * 0.7f), o, 1.3f * density)
            drawLine(dim, o, Offset(o.x + s, o.y + s * 0.7f), 1.3f * density)
            drawLine(dim, o, Offset(o.x + s * 0.55f, o.y - s * 0.75f), 1.3f * density)
        }
        PaintHandleKind.PENCIL -> {
            val s = radius * 0.6f
            drawLine(dim, Offset(o.x - s * 0.8f, o.y - s * 0.8f), Offset(o.x + s * 0.8f, o.y + s * 0.8f), 1.3f * density)
            drawCircle(dim, radius * 0.28f, Offset(o.x + s * 0.8f, o.y + s * 0.8f))
        }
        PaintHandleKind.CLOSE -> {
            val s = radius * 0.48f
            drawLine(dim, Offset(o.x - s, o.y - s), Offset(o.x + s, o.y + s), 1.4f * density)
            drawLine(dim, Offset(o.x - s, o.y + s), Offset(o.x + s, o.y - s), 1.4f * density)
        }
        PaintHandleKind.RESIZE -> drawCircle(dim, radius * 0.36f, o)
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawReadout(
    text: String,
    at: Pt,
    density: Float,
    palette: Palette,
    labelPaint: android.graphics.Paint,
) {
    labelPaint.textSize = 7f * density
    labelPaint.color = palette.text.toComposeColor().toArgb()
    val padX = 7f * density
    val padY = 4f * density
    val textW = labelPaint.measureText(text)
    val textH = labelPaint.textSize * 1.25f
    val w = textW + padX * 2
    val h = textH + padY * 2
    val left = (at.x.toFloat() - w / 2f).coerceIn(2f, (size.width - w - 2f).coerceAtLeast(2f))
    val top = (at.y.toFloat() - h / 2f).coerceIn(2f, (size.height - h - 2f).coerceAtLeast(2f))
    drawRoundRect(
        palette.menuBg.toComposeColor().copy(alpha = 0.92f),
        Offset(left, top),
        Size(w, h),
        CornerRadius(6f * density, 6f * density),
    )
    drawRoundRect(
        palette.textDim.toComposeColor(),
        Offset(left, top),
        Size(w, h),
        CornerRadius(6f * density, 6f * density),
        style = Stroke(1.2f * density),
    )
    drawIntoCanvas { canvas ->
        canvas.nativeCanvas.drawText(text, left + w / 2f, top + padY + textH * 0.78f, labelPaint)
    }
}

private fun Offset.offset(): Offset = this

private fun Pt.offset(): Offset = Offset(x.toFloat(), y.toFloat())

