package com.xnotes.canvas

import com.xnotes.core.geometry.Pt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GeometryGuideTest {

    private fun guide(kind: GeometryToolKind) = GeometryGuide(kind).apply {
        placeDefault(1000.0, 800.0, 1.0)
        visible = true
    }

    @Test fun everyKindPlacesAtTheViewCentre() {
        for (kind in GeometryToolKind.entries) {
            val g = guide(kind)
            assertEquals(Pt(500.0, 400.0), g.center)
            assertTrue(g.sizePx > 0.0)
            assertTrue(g.initialized)
        }
    }

    @Test fun compassRadiusHandleSitsOnTheRim() {
        val g = guide(GeometryToolKind.COMPASS)
        val h = g.radiusHandle()
        assertEquals(g.sizePx, h.distanceTo(g.center), 1e-9)
        assertTrue(g.hitRadius(h, 1.0))
        assertTrue(g.hitCenter(g.center, 1.0))
        assertTrue(g.hasRotateHandle())
        assertTrue(g.hasCloseHandle())
        assertTrue(g.hitClose(g.closeHandle(1.0), 1.0))
        assertTrue(g.hasPencilHandle())
        assertTrue(g.hitPencil(g.pencilHandle(), 1.0))
    }

    @Test fun resizeAndRotateFollowTheFinger() {
        val g = guide(GeometryToolKind.PROTRACTOR)
        g.resizeTo(g.center + Pt(200.0, 0.0), 10.0, 1000.0)
        assertEquals(200.0, g.sizePx, 1e-9)
        g.rotateTo(g.center + Pt(0.0, 80.0))
        assertEquals(Math.PI / 2.0, g.angleRad, 1e-9)
    }

    @Test fun protractorArcIsAHalfCircle() {
        val g = guide(GeometryToolKind.PROTRACTOR)
        val arc = g.protractorArc(16)
        assertEquals(17, arc.size)
        for (p in arc) assertEquals(g.sizePx, p.distanceTo(g.center), 1e-6)
    }

    @Test fun setSquareHasARightAngleAtTheCentre() {
        val g = guide(GeometryToolKind.SET_SQUARE)
        val c = g.setSquareCorners()
        val a = c[1] - c[0]
        val b = c[2] - c[0]
        assertEquals(0.0, a.x * b.x + a.y * b.y, 1e-9)
    }

    @Test fun compassSnapsToItsRing() {
        val g = guide(GeometryToolKind.COMPASS)
        val near = g.center + Pt(g.sizePx + 8.0, 0.0)
        val snapped = g.snap(near, 12.0)
        assertTrue(snapped != null)
        assertEquals(g.sizePx, snapped!!.distanceTo(g.center), 1e-6)
        assertTrue(g.snap(g.center, 12.0) == null)
    }

    @Test fun setSquareSnapsToEveryEdge() {
        val g = guide(GeometryToolKind.SET_SQUARE)
        val c = g.setSquareCorners()
        for (i in c.indices) {
            val a = c[i]
            val b = c[(i + 1) % c.size]
            val mid = (a + b) * 0.5
            val normal = (b - a).normalized().perp() * 7.0
            val snapped = g.snap(mid + normal, 12.0)
            assertTrue(snapped != null)
            assertEquals(0.0, com.xnotes.core.geometry.Geometry.distancePointToSegment(snapped!!, a, b), 1e-6)
        }
    }

    @Test fun protractorSnapsToBaselineAndArm() {
        val g = guide(GeometryToolKind.PROTRACTOR)
        val base = g.snap(g.center + Pt(80.0, 7.0), 12.0)
        assertTrue(base != null)
        assertEquals(g.center.y, base!!.y, 1e-6)
        g.measureAngleRad = Math.PI / 2.0
        val arm = g.snap(g.center + Pt(7.0, 60.0), 12.0)
        assertTrue(arm != null)
        assertEquals(g.center.x, arm!!.x, 1e-6)
    }

    @Test fun protractorBodyBlocksTheInteriorAndAllowsItsEdges() {
        val g = guide(GeometryToolKind.PROTRACTOR)
        val inside = g.center + g.normal() * (-g.sizePx * 0.5)
        val blocked = g.protect(inside, 12.0, -1, 1.0)
        assertTrue(g.bodyContains(inside, 1.0))
        assertTrue(blocked != null)

        val nearBaseline = g.center + Pt(40.0, 8.0)
        val onBaseline = g.protect(nearBaseline, 12.0, -1, 1.0)
        assertTrue(onBaseline != null)
        assertEquals(g.center.y, onBaseline!!.point.y, 1e-6)

        assertTrue(g.protect(g.center + Pt(0.0, 500.0), 12.0, -1, 1.0) == null)
    }

    @Test fun compassProtectsItsArmButNotTheTransparentDiscOrRingEdge() {
        val g = guide(GeometryToolKind.COMPASS)
        val onArm = g.center + g.direction() * (g.sizePx * 0.5)
        val arm = g.protect(onArm, 12.0, -1, 1.0)
        assertTrue(arm != null)
        assertTrue(g.bodyContains(onArm, 1.0))
        assertEquals(6.0, arm!!.point.distanceTo(onArm), 1e-6)

        val nearRing = g.center + g.direction() * (g.sizePx + 8.0)
        val ring = g.protect(nearRing, 12.0, -1, 1.0)
        assertTrue(ring != null)
        assertEquals(g.sizePx, ring!!.point.distanceTo(g.center), 1e-6)

        val transparent = g.center + Pt(g.sizePx * 0.35, g.sizePx * 0.35)
        assertFalse(g.bodyContains(transparent, 1.0))
        assertTrue(g.protect(transparent, 12.0, -1, 1.0) == null)
    }

    @Test fun setSquareBlocksTheTriangleAndSnapsToEveryEdge() {
        val g = guide(GeometryToolKind.SET_SQUARE)
        val centroid = g.setSquareCorners().reduce { a, b -> a + b } / 3.0
        val blocked = g.protect(centroid, 12.0, -1, 1.0)
        assertTrue(g.bodyContains(centroid, 1.0))
        assertTrue(blocked != null)

        for ((a, b) in g.setSquareEdges()) {
            val mid = (a + b) * 0.5
            val n = (b - a).normalized().perp()
            val outward = if ((centroid - mid).let { it.x * n.x + it.y * n.y } > 0.0) n * -1.0 else n
            val hit = g.protect(mid + outward * 8.0, 12.0, -1, 1.0)
            assertTrue(hit != null)
            assertEquals(0.0, com.xnotes.core.geometry.Geometry.distancePointToSegment(hit!!.point, a, b), 1e-6)
        }
        assertTrue(g.protect(g.center + Pt(2000.0, 2000.0), 12.0, -1, 1.0) == null)
    }

    @Test fun protectionStaysOnTheEngagedEdgeUntilThePenRetreatsBeyondTheBand() {
        val g = guide(GeometryToolKind.SET_SQUARE)
        val c = g.setSquareCorners()
        val hypotenuseMid = (c[1] + c[2]) * 0.5
        val outward = (c[1] - c[2]).normalized().perp()
        val outDir = if ((outward.x + outward.y) > 0.0) outward else outward * -1.0
        val first = g.protect(hypotenuseMid + outDir * 4.0, 12.0, -1, 1.0)
        assertTrue(first != null)
        val engaged = first!!.feature
        assertTrue(g.protect(hypotenuseMid + outDir * 8.0, 12.0, engaged, 1.0) != null)
        assertTrue(g.protect(hypotenuseMid + outDir * 40.0, 12.0, engaged, 1.0) == null)
    }

    @Test fun protectionFollowsRotationAndResize() {
        val protractor = guide(GeometryToolKind.PROTRACTOR)
        protractor.angleRad = Math.PI / 2.0
        val inside = protractor.center + protractor.normal() * (-protractor.sizePx * 0.5)
        assertTrue(protractor.bodyContains(inside, 1.0))
        assertTrue(protractor.protect(inside, 12.0, -1, 1.0) != null)

        val square = guide(GeometryToolKind.SET_SQUARE)
        square.sizePx = 320.0
        square.angleRad = 0.7
        val centroid = square.setSquareCorners().reduce { a, b -> a + b } / 3.0
        assertTrue(square.bodyContains(centroid, 1.0))
        assertTrue(square.protect(centroid, 12.0, -1, 1.0) != null)
    }

    @Test fun everyGuideClipsATransitSegmentAtItsEntryBoundary() {
        val protractor = guide(GeometryToolKind.PROTRACTOR)
        val from = protractor.center + protractor.normal() * 200.0
        val to = protractor.center - protractor.normal() * 200.0
        val pClip = protractor.clipStrokeSegment(from, to, 12.0, 1.0)
        assertTrue(pClip != null)
        assertEquals(protractor.center.y, pClip!!.point.y, 1e-6)

        val square = guide(GeometryToolKind.SET_SQUARE)
        val sClip = square.clipStrokeSegment(
            square.center + Pt(-100.0, 50.0),
            square.center + Pt(200.0, 50.0),
            12.0, 1.0,
        )
        assertTrue(sClip != null)
        assertEquals(square.center.x, sClip!!.point.x, 1e-6)

        val compass = guide(GeometryToolKind.COMPASS)
        val armMid = compass.center + compass.direction() * (compass.sizePx * 0.5)
        val cClip = compass.clipStrokeSegment(
            armMid + compass.normal() * 100.0,
            armMid - compass.normal() * 100.0,
            12.0, 1.0,
        )
        assertTrue(cClip != null)
        assertEquals(6.0, com.xnotes.core.geometry.Geometry.distancePointToSegment(
            cClip!!.point, compass.center, compass.radiusHandle(),
        ), 1e-6)
    }

    @Test fun edgeRidingDoesNotClipButEnteringFromAnEdgeDoes() {
        val g = guide(GeometryToolKind.PROTRACTOR)
        val along = g.clipStrokeSegment(
            g.center + Pt(-80.0, 0.0),
            g.center + Pt(80.0, 0.0),
            12.0, 1.0,
        )
        assertTrue(along == null)

        val edge = g.center + Pt(-80.0, 0.0)
        val intoBody = g.clipStrokeSegment(edge, g.center + Pt(-80.0, -40.0), 12.0, 1.0)
        assertTrue(intoBody != null)
        assertEquals(edge.x, intoBody!!.point.x, 1e-6)
        assertEquals(edge.y, intoBody.point.y, 1e-6)
    }

    @Test fun clippingFollowsRotationAndStaysPutAcrossSubsequentSamples() {
        val g = guide(GeometryToolKind.PROTRACTOR)
        g.angleRad = Math.PI / 3.0
        val from = g.center + g.normal() * 200.0
        val to = g.center - g.normal() * 200.0
        val entry = g.clipStrokeSegment(from, to, 12.0, 1.0)
        assertTrue(entry != null)
        val beyond = g.clipStrokeSegment(entry!!.point, to, 12.0, 1.0)
        assertTrue(beyond != null)
        assertEquals(entry.point.x, beyond!!.point.x, 1e-6)
        assertEquals(entry.point.y, beyond.point.y, 1e-6)
    }

    @Test fun compassPencilAndResizeGripsAreDistinct() {
        val g = guide(GeometryToolKind.COMPASS)
        val session = com.xnotes.canvas.geometry.GeometrySession()
        assertTrue(session.down(listOf(g), g.pencilHandle(), 1.0))
        assertEquals(com.xnotes.canvas.geometry.GeometryDrag.PENCIL, session.drag)
        session.up()
        assertTrue(session.down(listOf(g), g.radiusHandle(), 1.0))
        assertEquals(com.xnotes.canvas.geometry.GeometryDrag.RESIZE, session.drag)
    }

    @Test fun setSquareClippingFollowsRotationResizeAndProfile() {
        val g = guide(GeometryToolKind.SET_SQUARE)
        g.sizePx = 300.0
        g.angleRad = 0.7
        g.profile = SetSquareProfile.TRIANGLE_30_60
        val (a, b) = g.setSquareEdges()[0]
        val mid = (a + b) * 0.5
        val n = (b - a).normalized().perp()
        val out = if ((g.center - mid).let { it.x * n.x + it.y * n.y } > 0.0) n * -1.0 else n
        val clip = g.clipStrokeSegment(mid + out * 100.0, mid - out * 100.0, 12.0, 1.0)
        assertTrue(clip != null)
        assertEquals(0.0, com.xnotes.core.geometry.Geometry.distancePointToSegment(clip!!.point, a, b), 1e-6)
    }

    @Test fun deadKindsAreStableAcrossIds() {
        for (kind in GeometryToolKind.entries) assertEquals(kind, GeometryToolKind.fromId(kind.id))
    }
}
