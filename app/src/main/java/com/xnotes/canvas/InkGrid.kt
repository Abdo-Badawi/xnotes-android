package com.xnotes.canvas

import kotlin.math.abs
import kotlin.math.round

/**
 * Device-pixel grid rules for page-space ink caches.
 *
 * A page cache is rendered at [res] device px per page px and blitted under
 * `translate(origin) * scale(zoom)`. Surface pixel `u` maps to device
 * `base + u`, where `base` is the device position of the surface's first pixel.
 * The blit is pixel-exact only when that destination is a whole device pixel and
 * one surface pixel is exactly one device pixel (`res == zoom`).
 *
 * The page cache destination is snapped with [snap]; the same sub-pixel [shift]
 * is applied to the live wet cache so live and settled ink share one grid.
 */
internal object InkGrid {

    /** The nearest whole device pixel to [v]. */
    fun snap(v: Double): Double = round(v)

    /** The sub-pixel shift [snap] applies to [v]: `snap(v) - v`. */
    fun shift(v: Double): Double = round(v) - v

    /** Whether [v] is already a whole device pixel (within floating-point noise). */
    fun isIntegral(v: Double): Boolean = abs(v - round(v)) < 1e-6

    /**
     * Surface extent in pixels for a page-space [extent] at [res]. Round, not ceil: one
     * surface pixel is one device pixel, and the fractional edge is not worth a column.
     */
    fun surfacePx(extent: Double, res: Double): Int =
        round(extent * res).toInt().coerceAtLeast(1)

    /**
     * Whether a page cache built at [res] can be blitted exactly for an upright view at
     * [zoom]: one surface pixel per device pixel, and not while the view is being pinched
     * or flipped (those states deliberately keep the filtered stale-resolution path).
     */
    fun exactEligible(
        rotationDeg: Int,
        zooming: Boolean,
        flipAnimating: Boolean,
        flipOffsetX: Double,
        res: Double,
        zoom: Double,
    ): Boolean = rotationDeg == 0 && !zooming && !flipAnimating && flipOffsetX == 0.0 &&
        abs(res - zoom) < 1e-9
}
