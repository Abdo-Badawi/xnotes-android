package com.xnotes.canvas.geometry

import com.xnotes.core.geometry.Geometry
import com.xnotes.core.geometry.Pt
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.round
import kotlin.math.sin

/**
 * Pure screen-space geometry shared by the paged and infinite geometry instruments.
 *
 * Everything here is stateless and free of Android imports so the maths can be unit-tested on the
 * JVM. Angles are radians unless a function explicitly says degrees.
 */
object GeometryMath {

    /** Angle of the vector [v], measured from +x towards +y (screen coordinates). */
    fun angleOf(v: Pt): Double = atan2(v.y, v.x)

    /** Rotate [p] about [pivot] by [angleRad]. */
    fun rotate(p: Pt, pivot: Pt, angleRad: Double): Pt {
        val d = p - pivot
        val c = cos(angleRad)
        val s = sin(angleRad)
        return Pt(pivot.x + d.x * c - d.y * s, pivot.y + d.x * s + d.y * c)
    }

    /** Normalize an angle to `[-PI, PI)`. */
    fun normalizeAngle(rad: Double): Double {
        var a = (rad + PI) % (2.0 * PI)
        if (a < 0.0) a += 2.0 * PI
        return a - PI
    }

    /** Normalize degrees to `[0, 360)`. */
    fun normalizeDegrees(deg: Double): Double {
        var a = deg % 360.0
        if (a < 0.0) a += 360.0
        return a
    }

    /** Normalize degrees to `[-180, 180)`. */
    fun normalizeSignedDegrees(deg: Double): Double {
        var a = (deg + 180.0) % 360.0
        if (a < 0.0) a += 360.0
        return a - 180.0
    }

    /** Smallest absolute angle between two directions, in `[0, 180]` degrees. */
    fun angleBetweenDegrees(aRad: Double, bRad: Double): Double =
        abs(normalizeSignedDegrees(Math.toDegrees(bRad - aRad)))

    /** Snap [rad] to the nearest multiple of [stepDeg] when within [toleranceDeg]; else unchanged. */
    fun snapAngle(rad: Double, stepDeg: Double, toleranceDeg: Double): Double {
        if (stepDeg <= 0.0) return rad
        val deg = Math.toDegrees(rad)
        val nearest = round(deg / stepDeg) * stepDeg
        return if (abs(deg - nearest) <= toleranceDeg) Math.toRadians(nearest) else rad
    }

    /** Foot of the perpendicular from [p] onto the infinite line through [a] and [b]. */
    fun projectToInfiniteLine(p: Pt, a: Pt, b: Pt): Pt = Geometry.projectPointOntoLine(p, a, b)

    /** Nearest point on the segment [a]-[b] to [p]. */
    fun projectToSegment(p: Pt, a: Pt, b: Pt): Pt {
        val ab = b - a
        val lenSq = ab.x * ab.x + ab.y * ab.y
        if (lenSq < 1e-12) return a
        val t = (((p.x - a.x) * ab.x + (p.y - a.y) * ab.y) / lenSq).coerceIn(0.0, 1.0)
        return a + ab * t
    }

    /** Shortest distance from [p] to the segment [a]-[b]. */
    fun distanceToSegment(p: Pt, a: Pt, b: Pt): Double = Geometry.distancePointToSegment(p, a, b)

    /** Distance from [p] to a circle of [radius] around [center] (absolute, zero on the ring). */
    fun distanceToCircle(p: Pt, center: Pt, radius: Double): Double =
        abs(p.distanceTo(center) - radius)

    /** Radially project [p] onto the circle; null when [p] sits on the centre. */
    fun projectToCircle(p: Pt, center: Pt, radius: Double): Pt? {
        val d = p - center
        if (d.length() < 1e-9) return null
        return center + d.normalized() * radius
    }

    /** True when [p] is within [tolerance] of the circle's ring. */
    fun hitCircle(p: Pt, center: Pt, radius: Double, tolerance: Double): Boolean =
        distanceToCircle(p, center, radius) <= tolerance

    /**
     * Sample an arc of [radius] about [center], starting at [startRad] and sweeping [sweepRad].
     *
     * The segment count comes from a chord tolerance, clamped to `[8, 512]` so an arc is always
     * visually round without exploding on very large radii.
     */
    fun arcPoints(
        center: Pt,
        radius: Double,
        startRad: Double,
        sweepRad: Double,
        tolerance: Double = 0.5,
    ): List<Pt> {
        val safeRadius = radius.coerceAtLeast(1e-9)
        val maxStep = if (safeRadius > tolerance) {
            2.0 * acos((1.0 - tolerance / safeRadius).coerceIn(-1.0, 1.0))
        } else {
            PI / 4.0
        }
        val sweep = abs(sweepRad)
        val segments = if (maxStep <= 1e-9) 8 else ceil(sweep / maxStep).toInt().coerceIn(8, 512)
        val out = ArrayList<Pt>(segments + 1)
        for (i in 0..segments) {
            val a = startRad + sweepRad * i / segments
            out.add(Pt(center.x + radius * cos(a), center.y + radius * sin(a)))
        }
        return out
    }

    /** Full circle sampled with [segments] points (closed ring; last point equals the first). */
    fun circlePoints(center: Pt, radius: Double, segments: Int = 64): List<Pt> {
        val n = segments.coerceAtLeast(8)
        val out = ArrayList<Pt>(n + 1)
        for (i in 0..n) {
            val a = 2.0 * PI * i / n
            out.add(Pt(center.x + radius * cos(a), center.y + radius * sin(a)))
        }
        return out
    }
}
