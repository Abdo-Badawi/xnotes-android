package com.xnotes.canvas.geometry

import com.xnotes.canvas.GeometryGuide
import com.xnotes.core.geometry.Pt

/** What a single-pointer geometry gesture is doing. */
enum class GeometryDrag { NONE, MOVE, RESIZE, ROTATE, MEASURE, PENCIL, CLOSE }

/**
 * The pointer half of a finite geometry guide, shared by the paged and infinite canvases.
 *
 * It owns which guide is active, which grip was grabbed, the grab offsets that keep a rotating grip
 * under the finger, and the two-finger transform. The controllers only translate [drag] into their
 * own pointer modes and repaint. Pure Kotlin so the gesture invariants are unit-tested on the JVM.
 */
class GeometrySession {
    var active: GeometryGuide? = null
        private set
    var drag: GeometryDrag = GeometryDrag.NONE
        private set
    var transforming: Boolean = false
        private set

    private var moveOffset = Pt.ZERO
    private var startCenter = Pt.ZERO
    private var startAngle = 0.0
    private var startMeasureAngle = 0.0
    private var startSize = 0.0
    private var startCentroid = Pt.ZERO
    private var startFingerAngle = 0.0
    private var startSpan = 0.0

    fun isActive(): Boolean = active != null

    /**
     * Hit-test the visible guides, topmost first, and grab the first handle found. Priority within a
     * guide is rotate, measure, resize, move so overlapping grips resolve predictably.
     */
    fun down(guides: List<GeometryGuide>, v: Pt, density: Double): Boolean {
        cancel()
        for (g in guides.asReversed()) {
            if (!g.visible) continue
            if (g.hitPencil(v, density)) {
                active = g
                drag = GeometryDrag.PENCIL
                return true
            }
            if (g.hitRotate(v, density)) {
                active = g
                drag = GeometryDrag.ROTATE
                g.beginRotate(v)
                return true
            }
            if (g.hitClose(v, density)) {
                active = g
                drag = GeometryDrag.CLOSE
                return true
            }
            if (g.hitMeasure(v, density)) {
                active = g
                drag = GeometryDrag.MEASURE
                g.beginMeasure(v)
                return true
            }
            if (g.hitRadius(v, density)) {
                active = g
                drag = GeometryDrag.RESIZE
                return true
            }
            if (g.hitCenter(v, density)) {
                active = g
                drag = GeometryDrag.MOVE
                moveOffset = g.center - v
                return true
            }
        }
        return false
    }

    /** Apply a single-pointer drag. Does nothing when no grip is active. */
    fun move(v: Pt, density: Double) {
        val g = active ?: return
        when (drag) {
            GeometryDrag.MOVE -> if (!g.lockPosition) g.center = v + moveOffset
            GeometryDrag.RESIZE -> g.resizeTo(v, g.minSizePx(density), g.maxSizePx(density))
            GeometryDrag.ROTATE -> g.rotateTo(v)
            GeometryDrag.MEASURE -> g.measureTo(v)
            // The adapter owns compass drawing because it converts the swept angles into ink.
            GeometryDrag.PENCIL, GeometryDrag.CLOSE, GeometryDrag.NONE -> Unit
        }
    }

    /** Capture the pose before a second finger starts transforming the active guide. */
    fun beginTwoFinger(a: Pt, b: Pt) {
        val g = active ?: return
        if (drag == GeometryDrag.ROTATE) g.endRotate()
        if (drag == GeometryDrag.MEASURE) g.endMeasure()
        transforming = true
        startCenter = g.center
        startAngle = g.angleRad
        startMeasureAngle = g.measureAngleRad
        startSize = g.sizePx
        startCentroid = (a + b) * 0.5
        startFingerAngle = GeometryMath.angleOf(b - a)
        startSpan = a.distanceTo(b).coerceAtLeast(1e-6)
    }

    /**
     * Move, rotate and scale the active guide from two fingers. Each component respects the guide's
     * locks, so a position-locked instrument cannot be dragged and an angle-locked one cannot turn.
     */
    fun updateTwoFinger(a: Pt, b: Pt, density: Double) {
        val g = active ?: return
        if (!transforming) return
        if (!g.lockPosition) g.center = startCenter + ((a + b) * 0.5 - startCentroid)
        if (!g.lockAngle) {
            val delta = GeometryMath.angleOf(b - a) - startFingerAngle
            g.angleRad = startAngle + delta
            g.measureAngleRad = startMeasureAngle + delta
        }
        if (!g.lockSize) {
            val ratio = a.distanceTo(b) / startSpan
            g.sizePx = (startSize * ratio).coerceIn(g.minSizePx(density), g.maxSizePx(density))
        }
    }

    /** End any guide gesture. Safe to call repeatedly and from cancel paths. */
    fun up() {
        active?.endRotate()
        active?.endMeasure()
        active = null
        drag = GeometryDrag.NONE
        transforming = false
    }

    /** Drop the gesture without changing the guide further (a pinch took over, or the view changed). */
    fun cancel() = up()
}
