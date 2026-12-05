package com.xnotes.canvas.geometry

import com.xnotes.core.geometry.Pt
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.ceil

/**
 * Unwrapped angle tracking for a physical compass: the needle stays at [center], the pencil tip
 * travels at a constant [radius], and each pointer move emits the intermediate angles needed for a
 * smooth circular ink stroke.
 *
 * Direction locks on the first significant movement, so a single gesture never doubles back over
 * its own ink; clockwise and counter-clockwise are both supported. Sweep is clamped to one full
 * turn in either direction.
 */
class CompassDrawing(
    val center: Pt,
    val radius: Double,
    startAngleRad: Double,
    private val tolerancePx: Double = 0.5,
) {
    var angleRad: Double = startAngleRad
        private set
    var sweepRad: Double = 0.0
        private set

    private var lastPointerAngle = startAngleRad
    private var lastEmittedAngle = startAngleRad
    private var direction = 0.0

    /** Angles (radians) to append after the previous one; empty when there is nothing new. */
    fun update(pointer: Pt): List<Double> {
        if (radius <= 1e-9) return emptyList()
        val d = pointer - center
        if (d.length() < 1e-9) return emptyList()
        val raw = GeometryMath.angleOf(d)
        val delta = GeometryMath.normalizeAngle(raw - lastPointerAngle)
        lastPointerAngle = raw
        if (abs(delta) < 1e-9) return emptyList()
        if (direction == 0.0) direction = if (delta > 0.0) 1.0 else -1.0
        if (delta * direction < 0.0) return emptyList()

        val maxSweep = 2.0 * PI
        val target = (sweepRad + delta).coerceIn(-maxSweep, maxSweep)
        val step = target - sweepRad
        if (abs(step) < 1e-9) return emptyList()
        val stepRad = angularStep(radius, tolerancePx)
        val count = ceil(abs(step) / stepRad).toInt().coerceAtLeast(1)
        val base = lastEmittedAngle
        val out = ArrayList<Double>(count)
        for (i in 1..count) {
            val next = base + step * i / count
            if (abs(next - base) > 1e-9) out.add(next)
        }
        lastEmittedAngle = base + step
        sweepRad = target
        angleRad = lastEmittedAngle
        return out
    }

    /** True once a meaningful arc has been swept, rather than a tap on the pencil grip. */
    fun hasArc(): Boolean = abs(sweepRad) >= MIN_SWEEP_RAD

    companion object {
        const val MIN_SWEEP_RAD = 0.02

        /** Square-root-free, bounded angular step for a smooth stroke at [radius]. */
        fun angularStep(radius: Double, tolerancePx: Double): Double {
            if (radius <= tolerancePx) return Math.toRadians(5.0)
            val byChord = 2.0 * acos((1.0 - tolerancePx / radius).coerceIn(-1.0, 1.0))
            return byChord.coerceIn(Math.toRadians(0.5), Math.toRadians(5.0))
        }
    }
}
