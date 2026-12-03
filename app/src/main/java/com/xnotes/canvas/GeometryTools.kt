package com.xnotes.canvas

import com.xnotes.core.geometry.Pt
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/** The drawing aids the Geometry Tools toolbar menu offers. */
enum class GeometryToolKind(val id: String) {
    RULER("ruler"),
    COMPASS("compass"),
    PROTRACTOR("protractor"),
    SET_SQUARE("set_square");

    companion object {
        fun fromId(id: String?): GeometryToolKind? = entries.firstOrNull { it.id == id }
    }
}

/**
 * A finite on-screen guide (the ruler keeps its own infinite-band class). All geometry is in
 * viewport pixels and radians: a [center], an orientation [angleRad] and a [sizePx] that means the
 * compass radius, the protractor radius or the set square's leg length. Like the ruler it does not
 * scroll with the page; its graduations are drawn in viewport space at the live zoom.
 *
 * Only its handles take touches, never its body, so ink can be written over or inside it without
 * the guide stealing the stroke.
 */
class GeometryGuide(val kind: GeometryToolKind) {
    var visible = false
    var initialized = false
    var center = Pt.ZERO
    var angleRad = 0.0
    var sizePx = 0.0

    fun direction(): Pt = Pt(cos(angleRad), sin(angleRad))
    fun normal(): Pt = direction().perp()

    /** Radius of the small centre handle, in viewport px. */
    fun handleRadiusPx(density: Double): Double = 9.0 * density

    /** Touch reach around a handle, in viewport px (larger so a fingertip can grab it). */
    fun handleHitRadiusPx(density: Double): Double = 22.0 * density

    fun radiusHandle(): Pt = center + direction() * sizePx

    /** Where the rotation grip sits, outside the body so it never covers the graduations. */
    fun rotateHandle(): Pt = when (kind) {
        GeometryToolKind.COMPASS -> center - direction() * (sizePx * 0.86)
        GeometryToolKind.PROTRACTOR -> center + normal() * (sizePx * 0.55)
        GeometryToolKind.SET_SQUARE -> center - direction() * (sizePx * 0.45) - normal() * (sizePx * 0.25)
        GeometryToolKind.RULER -> center
    }

    fun hasRotateHandle(): Boolean = kind != GeometryToolKind.COMPASS

    fun hitCenter(v: Pt, density: Double): Boolean = v.distanceTo(center) <= handleHitRadiusPx(density)

    fun hitRadius(v: Pt, density: Double): Boolean = v.distanceTo(radiusHandle()) <= handleHitRadiusPx(density)

    fun hitRotate(v: Pt, density: Double): Boolean =
        hasRotateHandle() && v.distanceTo(rotateHandle()) <= handleHitRadiusPx(density)

    /** Drag the radius grip: the distance from the centre becomes the new size. */
    fun resizeTo(v: Pt, minPx: Double, maxPx: Double) {
        sizePx = v.distanceTo(center).coerceIn(minPx, maxPx)
    }

    /** Drag the rotation grip: the guide turns to face the finger. */
    fun rotateTo(v: Pt) {
        val d = v - center
        if (d.length() < 1e-3) return
        angleRad = atan2(d.y, d.x)
    }

    /** Place a sensible guide the first time it is shown. */
    fun placeDefault(viewportW: Double, viewportH: Double, density: Double) {
        center = Pt(viewportW / 2.0, viewportH / 2.0)
        sizePx = when (kind) {
            GeometryToolKind.COMPASS -> 130.0 * density
            GeometryToolKind.PROTRACTOR -> 155.0 * density
            GeometryToolKind.SET_SQUARE -> 175.0 * density
            GeometryToolKind.RULER -> 130.0 * density
        }
        angleRad = 0.0
        initialized = true
    }

    fun minSizePx(density: Double): Double = 40.0 * density

    fun maxSizePx(density: Double): Double = 2400.0 * density

    /** The protractor's arc, from the +direction side round the top to the −direction side. */
    fun protractorArc(segments: Int = 48): List<Pt> {
        val out = ArrayList<Pt>(segments + 1)
        val start = angleRad + Math.PI
        for (i in 0..segments) {
            val a = start + Math.PI * i / segments
            out.add(center + Pt(cos(a), sin(a)) * sizePx)
        }
        return out
    }

    /** The set square's three corners: the right angle at [center], legs along +direction and +normal. */
    fun setSquareCorners(): List<Pt> = listOf(
        center,
        center + direction() * sizePx,
        center + normal() * sizePx,
    )
}
