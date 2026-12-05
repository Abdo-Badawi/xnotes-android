package com.xnotes.canvas

import com.xnotes.canvas.geometry.GeometryMath
import com.xnotes.canvas.geometry.GeometryPaintModel
import com.xnotes.core.geometry.Geometry
import com.xnotes.core.geometry.Pt
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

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

/** The set-square profiles the instrument can draw. */
enum class SetSquareProfile(val id: String, val longLegFactor: Double) {
    /** The classic 45-45-90 set square: both legs are the same length. */
    SQUARE_45("45_45_90", 1.0),

    /** A 30-60-90 set square: the short leg is [sizePx], the long leg `sizePx * sqrt(3)`. */
    TRIANGLE_30_60("30_60_90", sqrt(3.0));

    val hypotenuseFactor: Double get() = sqrt(1.0 + longLegFactor * longLegFactor)

    companion object {
        fun fromId(id: String?): SetSquareProfile? = entries.firstOrNull { it.id == id }
    }
}

/** The projected point and engaged feature returned by [GeometryGuide.protect]. */
data class GuideProtection(val feature: Int, val point: Pt)

/** Graduation step for a set square: major labels every [majorStepCm], minor ticks below that. */
data class SetSquareGraduation(val majorStepCm: Double, val minorDivisions: Int) {
    val minorStepCm: Double get() = majorStepCm / minorDivisions
}

/**
 * A finite on-screen guide (the ruler keeps its own infinite-band class). All geometry is in
 * viewport pixels and radians: a [center], an orientation [angleRad] and a [sizePx] that means the
 * compass radius, the protractor radius or the set square's short leg. Like the ruler it does not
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
    var lockPosition = false
    var lockAngle = false
    var lockSize = false

    /** Absolute screen angle of a protractor's measuring arm (radians). */
    var measureAngleRad = 0.0

    /** Start angle of the compass arm / any future arc, in radians. */
    var arcStartRad = 0.0

    var profile: SetSquareProfile = SetSquareProfile.SQUARE_45

    private var rotationGrabOffsetRad = 0.0
    private var measureGrabOffsetRad = 0.0
    private var paintKey: PaintKey? = null
    private var paintCache: GeometryPaintModel? = null
    private var bodyKey: BodyKey? = null
    private var bodyCache: List<Pt>? = null

    fun direction(): Pt = Pt(cos(angleRad), sin(angleRad))
    fun normal(): Pt = direction().perp()

    fun measureDirection(): Pt = Pt(cos(measureAngleRad), sin(measureAngleRad))

    /** Radius of the small centre handle, in viewport px. */
    fun handleRadiusPx(density: Double): Double = 9.0 * density

    /** Touch reach around a handle, in viewport px (larger so a fingertip can grab it). */
    fun handleHitRadiusPx(density: Double): Double = 24.0 * density

    fun radiusHandle(): Pt = center + direction() * sizePx

    /** Where the measuring arm's grip sits, inside the protractor's rim. */
    fun measureHandle(): Pt = center + measureDirection() * (sizePx * 0.62)

    /** The compass's pencil-tip grip, on the drawing circumference. */
    fun pencilHandle(): Pt = center + Pt(cos(arcStartRad), sin(arcStartRad)) * sizePx

    /** Where the rotation grip sits, close enough to the body to read as part of the instrument. */
    fun rotateHandle(): Pt = when (kind) {
        GeometryToolKind.COMPASS -> center - direction() * (sizePx * 0.78)
        GeometryToolKind.PROTRACTOR -> center + normal() * (sizePx * 0.46)
        GeometryToolKind.SET_SQUARE -> center - direction() * (sizePx * 0.34) - normal() * (sizePx * 0.16)
        GeometryToolKind.RULER -> center
    }

    /** The close grip beside the rotation grip; tapping it hides the instrument. */
    fun closeHandle(density: Double): Pt = when (kind) {
        GeometryToolKind.COMPASS -> rotateHandle() + normal() * (34.0 * density)
        GeometryToolKind.PROTRACTOR -> rotateHandle() + direction() * (34.0 * density)
        GeometryToolKind.SET_SQUARE -> rotateHandle() + direction() * (34.0 * density)
        GeometryToolKind.RULER -> center
    }

    fun hasRotateHandle(): Boolean = kind != GeometryToolKind.RULER

    fun hasCloseHandle(): Boolean = kind != GeometryToolKind.RULER

    fun hasMeasureHandle(): Boolean = kind == GeometryToolKind.PROTRACTOR

    fun hasPencilHandle(): Boolean = kind == GeometryToolKind.COMPASS

    fun hitCenter(v: Pt, density: Double): Boolean = v.distanceTo(center) <= handleHitRadiusPx(density)

    fun hitRadius(v: Pt, density: Double): Boolean = v.distanceTo(radiusHandle()) <= handleHitRadiusPx(density)

    fun hitRotate(v: Pt, density: Double): Boolean =
        hasRotateHandle() && v.distanceTo(rotateHandle()) <= handleHitRadiusPx(density)

    fun hitClose(v: Pt, density: Double): Boolean =
        hasCloseHandle() && v.distanceTo(closeHandle(density)) <= 20.0 * density

    fun hitMeasure(v: Pt, density: Double): Boolean =
        hasMeasureHandle() && v.distanceTo(measureHandle()) <= handleHitRadiusPx(density)

    fun hitPencil(v: Pt, density: Double): Boolean =
        hasPencilHandle() && v.distanceTo(pencilHandle()) <= handleHitRadiusPx(density)

    /** Drag the radius grip: the distance from the centre becomes the new size. */
    fun resizeTo(v: Pt, minPx: Double, maxPx: Double) {
        if (lockSize) return
        sizePx = v.distanceTo(center).coerceIn(minPx, maxPx)
    }

    /**
     * Capture the finger's angular offset from the guide direction before a rotation drag. Without
     * this a rotate grip that does not sit on [direction] would jump to the pointer on first move.
     */
    fun beginRotate(v: Pt) {
        val d = v - center
        if (d.length() < 1e-3) return
        rotationGrabOffsetRad = angleRad - atan2(d.y, d.x)
    }

    /** Drag the rotation grip: the guide turns with the finger, preserving the grabbed offset. */
    fun rotateTo(v: Pt) {
        if (lockAngle) return
        val d = v - center
        if (d.length() < 1e-3) return
        val next = atan2(d.y, d.x) + rotationGrabOffsetRad
        val delta = next - angleRad
        angleRad = next
        measureAngleRad += delta
        arcStartRad += delta
    }

    fun endRotate() {
        rotationGrabOffsetRad = 0.0
    }

    fun beginMeasure(v: Pt) {
        val d = v - center
        if (d.length() < 1e-3) return
        measureGrabOffsetRad = measureAngleRad - atan2(d.y, d.x)
    }

    /** Drag the measuring arm; the readout is the angle between the baseline and this arm. */
    fun measureTo(v: Pt) {
        val d = v - center
        if (d.length() < 1e-3) return
        measureAngleRad = atan2(d.y, d.x) + measureGrabOffsetRad
    }

    fun endMeasure() {
        measureGrabOffsetRad = 0.0
    }

    /** Angle shown by the protractor, in `[0, 180]` degrees. */
    fun measuredDegrees(): Double = GeometryMath.angleBetweenDegrees(angleRad, measureAngleRad)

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
        measureAngleRad = angleRad
        // Keep the pencil grip distinct from the resize grip on first show.
        arcStartRad = angleRad + Math.PI
        initialized = true
        invalidatePaint()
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

    /**
     * The set square's three corners: the right angle at [center], the short leg along +direction
     * and the long leg along +normal.
     */
    fun setSquareCorners(): List<Pt> {
        val long = sizePx * profile.longLegFactor
        return listOf(
            center,
            center + direction() * sizePx,
            center + normal() * long,
        )
    }

    /** The three closed edges of the set square, in order. */
    fun setSquareEdges(): List<Pair<Pt, Pt>> {
        val c = setSquareCorners()
        return listOf(c[1] to c[2], c[2] to c[0], c[0] to c[1])
    }

    /**
     * True when [v] lies inside the part of the instrument that ink must not cross.
     *
     * The compass's transparent disc is deliberately not protected: only its centre pivot and
     * radius arm are physical body. The protractor protects its half-disc and the set square its
     * triangle. The ruler keeps its own band model.
     */
    fun bodyContains(v: Pt, density: Double): Boolean = when (kind) {
        GeometryToolKind.COMPASS -> compassArmDistance(v) <= compassArmHalfPx(density)
        GeometryToolKind.PROTRACTOR -> isInProtractorBody(v)
        GeometryToolKind.SET_SQUARE -> Geometry.pointInPolygon(setSquareCorners(), v)
        GeometryToolKind.RULER -> false
    }

    /**
     * The shared finite-guide magnet. It blocks ink from crossing the instrument body, while still
     * allowing it to ride an intended edge (compass ring, protractor baseline/arm, set-square edge).
     *
     * [activeFeature] is the feature engaged earlier in the same stroke, or -1. Keeping it makes the
     * behaviour sticky like the ruler: once ink is on an edge it stays there until the pen leaves
     * the body and retreats beyond [bandPx], instead of cutting through the instrument.
     */
    fun protect(v: Pt, bandPx: Double, activeFeature: Int, density: Double): GuideProtection? {
        if (!visible) return null
        // One geometry snapshot per sample: the set-square corners are reused by all three edges.
        val corners = if (kind == GeometryToolKind.SET_SQUARE) setSquareCorners() else null
        val bodyInside = when {
            corners != null -> Geometry.pointInPolygon(corners, v)
            else -> bodyContains(v, density)
        }
        if (activeFeature >= 0) {
            val hit = featureHit(v, activeFeature, density, bodyInside, corners) ?: return null
            return if (hit.insideBody || hit.distance <= bandPx) {
                GuideProtection(activeFeature, hit.point)
            } else {
                null
            }
        }
        // On the compass the circumference is the intended drawing edge, so its band wins over the
        // arm's rounded end-cap when both are close.
        if (kind == GeometryToolKind.COMPASS) {
            val ring = featureHit(v, 1, density, bodyInside, corners)
            if (ring != null && ring.distance <= bandPx) return GuideProtection(1, ring.point)
        }
        var best: FeatureHit? = null
        for (feature in featureIndices()) {
            val hit = featureHit(v, feature, density, bodyInside, corners) ?: continue
            if (!hit.insideBody && hit.distance > bandPx) continue
            if (best == null || hit.distance < best.distance) best = hit
        }
        return best?.let { GuideProtection(it.feature, it.point) }
    }

    private fun featureIndices(): IntRange = when (kind) {
        GeometryToolKind.COMPASS -> 0..1
        GeometryToolKind.PROTRACTOR -> 0..1
        GeometryToolKind.SET_SQUARE -> 0..2
        GeometryToolKind.RULER -> IntRange(0, -1)
    }

    private fun compassArmHalfPx(density: Double): Double = 6.0 * density

    private fun compassArmDistance(v: Pt): Double =
        GeometryMath.distanceToSegment(v, center, radiusHandle())

    private fun isInProtractorBody(v: Pt): Boolean {
        val d = v - center
        if (d.length() > sizePx + 1e-9) return false
        return d.x * normal().x + d.y * normal().y <= 1e-9
    }

    private fun featureHit(
        v: Pt,
        feature: Int,
        density: Double,
        bodyInside: Boolean,
        corners: List<Pt>?,
    ): FeatureHit? {
        return when (kind) {
            GeometryToolKind.COMPASS -> when (feature) {
                0 -> {
                    val a = center
                    val b = radiusHandle()
                    val q = GeometryMath.projectToSegment(v, a, b)
                    val away = v - q
                    val len = away.length()
                    val half = compassArmHalfPx(density)
                    val out = if (len < 1e-9) normal() else away / len
                    FeatureHit(feature, q + out * half, abs(len - half), len <= half)
                }
                1 -> {
                    val radius = v.distanceTo(center)
                    val p = GeometryMath.projectToCircle(v, center, sizePx) ?: radiusHandle()
                    FeatureHit(feature, p, abs(radius - sizePx), false)
                }
                else -> null
            }
            GeometryToolKind.PROTRACTOR -> when (feature) {
                0 -> {
                    val d = direction()
                    segmentHit(v, center - d * sizePx, center + d * sizePx, feature, bodyInside)
                }
                1 -> protractorArcHit(v, feature, bodyInside)
                2 -> segmentHit(v, center, center + measureDirection() * sizePx, feature, bodyInside)
                else -> null
            }
            GeometryToolKind.SET_SQUARE -> {
                val c = corners ?: setSquareCorners()
                if (feature !in 0..2) return null
                val a = c[(feature + 1) % 3]
                val b = c[(feature + 2) % 3]
                segmentHit(v, a, b, feature, bodyInside)
            }
            GeometryToolKind.RULER -> null
        }
    }

    private fun segmentHit(v: Pt, a: Pt, b: Pt, feature: Int, inside: Boolean): FeatureHit {
        val p = GeometryMath.projectToSegment(v, a, b)
        return FeatureHit(feature, p, p.distanceTo(v), inside)
    }

    private fun protractorArcHit(v: Pt, feature: Int, inside: Boolean): FeatureHit {
        val d = v - center
        val start = angleRad + Math.PI
        val rel = GeometryMath.normalizeAngle(GeometryMath.angleOf(d) - start)
        val t = if (rel < 0.0) rel + 2.0 * Math.PI else rel
        val p = if (t <= Math.PI) {
            GeometryMath.projectToCircle(v, center, sizePx) ?: (center + Pt(cos(start), sin(start)) * sizePx)
        } else {
            val a = center + Pt(cos(start), sin(start)) * sizePx
            val b = center + Pt(cos(start + Math.PI), sin(start + Math.PI)) * sizePx
            if (v.distanceTo(a) <= v.distanceTo(b)) a else b
        }
        return FeatureHit(feature, p, p.distanceTo(v), inside)
    }

    private data class FeatureHit(
        val feature: Int,
        val point: Pt,
        val distance: Double,
        val insideBody: Boolean,
    )

    /**
     * Snap a viewport drawing point onto the nearest instrument edge within [bandPx], or null when
     * it is not close enough. Compass snaps to its ring; the protractor to its baseline or arm; the
     * set square to any of its three edges.
     */
    fun snap(v: Pt, bandPx: Double): Pt? = when (kind) {
        GeometryToolKind.COMPASS -> {
            if (GeometryMath.distanceToCircle(v, center, sizePx) <= bandPx) {
                GeometryMath.projectToCircle(v, center, sizePx)
            } else {
                null
            }
        }
        GeometryToolKind.PROTRACTOR -> {
            val d = direction()
            val baselineA = center - d * sizePx
            val baselineB = center + d * sizePx
            val armA = center
            val armB = center + measureDirection() * sizePx
            nearestOnSegments(v, listOf(baselineA to baselineB, armA to armB), bandPx)
        }
        GeometryToolKind.SET_SQUARE -> nearestOnSegments(v, setSquareEdges(), bandPx)
        GeometryToolKind.RULER -> null
    }

    /**
     * Clip a whole stroke segment against the protected body.
     *
     * Returns the first boundary point where the segment would enter the body, or null when the
     * segment stays outside (or merely rides an edge). This is what prevents a raw ink segment from
     * connecting across a protected region when the pointer moves quickly.
     */
    fun clipStrokeSegment(from: Pt, to: Pt, bandPx: Double, density: Double): GuideProtection? {
        if (!visible) return null
        val polygon = bodyPolygon(density) ?: return null
        val entry = convexEntry(polygon, from, to) ?: return null
        val point = from + (to - from) * entry
        return protect(point, bandPx, -1, density) ?: GuideProtection(0, point)
    }

    private fun bodyPolygon(density: Double): List<Pt>? {
        val key = BodyKey(center, angleRad, sizePx, profile, density)
        val cached = bodyCache
        if (cached != null && bodyKey == key) return cached
        val polygon = when (kind) {
            GeometryToolKind.PROTRACTOR -> protractorArc(96) + center
            GeometryToolKind.SET_SQUARE -> setSquareCorners()
            GeometryToolKind.COMPASS -> compassCapsulePolygon(density)
            GeometryToolKind.RULER -> null
        }
        bodyKey = key
        bodyCache = polygon
        return polygon
    }

    /** A convex capsule around the compass's centre-to-rim arm, with rounded ends. */
    private fun compassCapsulePolygon(density: Double): List<Pt>? {
        val half = compassArmHalfPx(density)
        if (sizePx <= 1e-9) return null
        val a = center
        val b = radiusHandle()
        val u = (b - a).normalized()
        if (u.length() < 1e-9) return null
        val n = u.perp()
        val base = atan2(u.y, u.x)
        val out = ArrayList<Pt>(20)
        out.add(a + n * half)
        out.add(b + n * half)
        for (i in 1..8) {
            val angle = base + Math.PI / 2.0 - Math.PI * i / 8.0
            out.add(b + Pt(cos(angle), sin(angle)) * half)
        }
        out.add(a - n * half)
        for (i in 1..7) {
            val angle = base - Math.PI / 2.0 - Math.PI * i / 8.0
            out.add(a + Pt(cos(angle), sin(angle)) * half)
        }
        return out
    }

    /** Earliest parameter at which [p0]→[p1] penetrates a convex polygon, or null. */
    private fun convexEntry(polygon: List<Pt>, p0: Pt, p1: Pt): Double? {
        if (polygon.size < 3) return null
        val d = p1 - p0
        if (d.length() < 1e-9) return null
        val ccw = signedArea(polygon) > 0.0
        var enter = 0.0
        var exit = 1.0
        for (i in polygon.indices) {
            val a = polygon[i]
            val b = polygon[(i + 1) % polygon.size]
            val e = b - a
            val inward = if (ccw) Pt(-e.y, e.x) else Pt(e.y, -e.x)
            val denom = d.x * inward.x + d.y * inward.y
            val dist = (p0.x - a.x) * inward.x + (p0.y - a.y) * inward.y
            if (abs(denom) < 1e-9) {
                if (dist < -1e-9) return null
                continue
            }
            val t = -dist / denom
            if (denom > 0.0) {
                if (t > enter) enter = t
            } else {
                if (t < exit) exit = t
            }
            if (enter > exit + 1e-9) return null
        }
        val mid = (enter + exit) * 0.5
        if (mid < -1e-9 || mid > 1.0 + 1e-9) return null
        val at = p0 + d * mid
        if (!strictlyInside(polygon, at)) return null
        return enter.coerceIn(0.0, 1.0)
    }

    private fun strictlyInside(polygon: List<Pt>, p: Pt): Boolean {
        val ccw = signedArea(polygon) > 0.0
        for (i in polygon.indices) {
            val a = polygon[i]
            val b = polygon[(i + 1) % polygon.size]
            val e = b - a
            val inward = if (ccw) Pt(-e.y, e.x) else Pt(e.y, -e.x)
            if ((p.x - a.x) * inward.x + (p.y - a.y) * inward.y <= 1e-6) return false
        }
        return true
    }

    private fun signedArea(polygon: List<Pt>): Double {
        var area = 0.0
        for (i in polygon.indices) {
            val a = polygon[i]
            val b = polygon[(i + 1) % polygon.size]
            area += a.x * b.y - b.x * a.y
        }
        return area * 0.5
    }

    /**
     * Choose a graduation interval from the triangle itself, not from a fixed screen size. A larger
     * triangle therefore gets wider major ticks (roughly five labels per edge) while the labels still
     * report their true content-centimetre position.
     */
    fun setSquareGraduation(cmPx: Double, density: Double): SetSquareGraduation {
        if (cmPx <= 0.0) return SetSquareGraduation(1.0, 1)
        val legCm = sizePx / cmPx
        val major = niceStepCm((legCm / 5.0).coerceAtLeast(0.1))
        val divisions = if (major * cmPx >= 20.0 * density) 5 else 1
        return SetSquareGraduation(major, divisions)
    }

    private fun niceStepCm(raw: Double): Double {
        if (raw <= 0.0) return 1.0
        val exponent = floor(log10(raw))
        val base = 10.0.pow(exponent)
        val n = raw / base
        val factor = when {
            n <= 1.0 -> 1.0
            n <= 2.0 -> 2.0
            n <= 5.0 -> 5.0
            else -> 10.0
        }
        return factor * base
    }

    /** The paint model for this guide, cached until its pose or the zoom/dpi changes. */
    fun paintModel(dpi: Int, zoom: Double, density: Double): GeometryPaintModel {
        val key = PaintKey(center, angleRad, sizePx, measureAngleRad, arcStartRad, profile, dpi, zoom, density)
        val cached = paintCache
        if (cached != null && paintKey == key) return cached
        val model = GeometryPaintModel.build(this, dpi, zoom, density)
        paintKey = key
        paintCache = model
        return model
    }

    /** Drop the cached paint model after a direct pose edit outside the helpers above. */
    fun invalidatePaint() {
        paintKey = null
        paintCache = null
    }

    private fun nearestOnSegments(v: Pt, segments: List<Pair<Pt, Pt>>, bandPx: Double): Pt? {
        var best: Pt? = null
        var bestDistance = bandPx
        for ((a, b) in segments) {
            val p = GeometryMath.projectToSegment(v, a, b)
            val d = p.distanceTo(v)
            if (d <= bestDistance) {
                bestDistance = d
                best = p
            }
        }
        return best
    }

    private data class BodyKey(
        val center: Pt,
        val angleRad: Double,
        val sizePx: Double,
        val profile: SetSquareProfile,
        val density: Double,
    )

    private data class PaintKey(
        val center: Pt,
        val angleRad: Double,
        val sizePx: Double,
        val measureAngleRad: Double,
        val arcStartRad: Double,
        val profile: SetSquareProfile,
        val dpi: Int,
        val zoom: Double,
        val density: Double,
    )
}
