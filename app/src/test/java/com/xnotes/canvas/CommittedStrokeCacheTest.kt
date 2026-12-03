package com.xnotes.canvas

import com.xnotes.core.FakeRasterSurface
import com.xnotes.core.FakeRenderer
import com.xnotes.core.FakeSurfaceFactory
import com.xnotes.core.geometry.Pt
import com.xnotes.core.geometry.Rect
import com.xnotes.core.model.Document
import com.xnotes.core.model.Page
import com.xnotes.core.model.Rgba
import com.xnotes.core.model.ShapeItem
import com.xnotes.core.model.Stroke
import com.xnotes.core.stroke.Sample
import com.xnotes.core.tools.Tool
import com.xnotes.core.tools.ToolDefaults
import com.xnotes.core.shapes.ShapeKind
import com.xnotes.ui.theme.Palette
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A committed stroke may not disappear between its page-cache patch/rebuild and the next frame. */
class CommittedStrokeCacheTest {

    private val factory = FakeSurfaceFactory()

    private fun dot(x: Double, y: Double): Stroke =
        Stroke(Tool.PEN, ToolDefaults.configFor(Tool.PEN), mutableListOf(Sample(x, y, 1.0)))

    private fun state(page: Page): CanvasState =
        CanvasState(Document(mutableListOf(page)), factory, Palette.DEFAULT).apply {
            viewportW = 800
            viewportH = 1000
            maxCachePx = 4096.0
            relayout()
        }

    private fun CanvasState.raw(page: Page): FakeRasterSurface =
        (rawInkCache(page)!!.surface as FakeRasterSurface)

    private fun pendingBuilds(st: CanvasState): MutableList<() -> Unit> {
        val jobs = ArrayList<() -> Unit>()
        st.runAsync = { jobs.add(it) }
        return jobs
    }

    @Test
    fun committedStrokeIsReplayedOntoAnInFlightBuildAndThenReleased() {
        val base = dot(20.0, 20.0)
        val page = Page(200.0, 200.0, mutableListOf(base))
        val st = state(page)
        val jobs = pendingBuilds(st)
        st.cacheFor(page) // a real cache is on screen
        st.refreshInk(listOf(page)) // build snapshot predates `late`
        assertTrue(st.pendingCommitted(page).isEmpty())

        val late = dot(150.0, 150.0)
        page.items.add(late)
        st.appendToCache(page, late)

        // It is retained, but the old cache is not painted a second time behind the overlay.
        assertEquals(1, st.pendingCommitted(page).size)
        assertFalse(st.rawInkCache(page)!!.covers(late))

        jobs.removeFirst().invoke()

        assertTrue(st.pendingCommitted(page).isEmpty())
        assertTrue(st.rawInkCache(page)!!.covers(late))
        assertTrue(st.raw(page).painter.ribbonRuns.isNotEmpty())
    }

    @Test
    fun aCommittedStrokeSurvivesAMissingCacheUntilTheBuildPublishes() {
        val page = Page(200.0, 200.0)
        val st = state(page)
        val jobs = pendingBuilds(st)

        val stroke = dot(40.0, 40.0)
        page.items.add(stroke)
        st.appendToCache(page, stroke)

        assertNull(st.rawInkCache(page))
        assertEquals(listOf(stroke), st.pendingCommitted(page))

        st.cacheForOrSchedule(page)
        assertEquals(1, jobs.size)
        assertEquals(listOf(stroke), st.pendingCommitted(page))

        jobs.removeFirst().invoke()

        assertNotNull(st.rawInkCache(page))
        assertTrue(st.rawInkCache(page)!!.covers(stroke))
        assertTrue(st.pendingCommitted(page).isEmpty())
    }

    @Test
    fun multipleCommittedStrokesDuringOneBuildAreRetainedExactlyOnce() {
        val base = dot(20.0, 20.0)
        val page = Page(200.0, 200.0, mutableListOf(base))
        val st = state(page)
        val jobs = pendingBuilds(st)
        st.cacheFor(page)
        st.refreshInk(listOf(page))

        val first = dot(80.0, 80.0)
        val second = dot(140.0, 140.0)
        page.items.add(first)
        page.items.add(second)
        st.appendToCache(page, first)
        st.appendToCache(page, second)

        assertEquals(listOf(first, second), st.pendingCommitted(page))
        jobs.removeFirst().invoke()
        assertTrue(st.pendingCommitted(page).isEmpty())
        assertTrue(st.rawInkCache(page)!!.covers(first))
        assertTrue(st.rawInkCache(page)!!.covers(second))
    }

    @Test
    fun invalidationAndAGenerationChangeDoNotLoseRetainedStrokes() {
        val page = Page(200.0, 200.0)
        val st = state(page)
        val jobs = pendingBuilds(st)

        val first = dot(30.0, 30.0)
        page.items.add(first)
        st.appendToCache(page, first) // retains and schedules a build on the next draw
        st.cacheForOrSchedule(page)
        assertEquals(1, jobs.size)

        // Invalidate while the old build is in flight. The retained stroke must survive.
        st.invalidatePage(page)
        assertEquals(listOf(first), st.pendingCommitted(page))

        val second = dot(120.0, 120.0)
        page.items.add(second)
        st.appendToCache(page, second)
        assertEquals(2, st.pendingCommitted(page).size)

        jobs.removeFirst().invoke() // old generation must not publish
        assertNull("the discarded build must not publish an old cache", st.rawInkCache(page))

        st.cacheForOrSchedule(page)
        assertEquals(1, jobs.size)
        jobs.removeFirst().invoke()

        assertTrue(st.pendingCommitted(page).isEmpty())
        assertTrue(st.rawInkCache(page)!!.covers(first))
        assertTrue(st.rawInkCache(page)!!.covers(second))
    }

    @Test
    fun undoBeforePublicationDoesNotMakeTheStrokeReappear() {
        val base = dot(20.0, 20.0)
        val page = Page(200.0, 200.0, mutableListOf(base))
        val st = state(page)
        val jobs = pendingBuilds(st)
        st.cacheFor(page)
        st.refreshInk(listOf(page))

        val late = dot(150.0, 150.0)
        page.items.add(late)
        st.appendToCache(page, late)
        page.items.remove(late) // undo while the build is still in flight

        jobs.removeFirst().invoke()

        assertTrue(st.pendingCommitted(page).isEmpty())
        assertFalse(st.rawInkCache(page)!!.covers(late))
    }

    @Test
    fun redoBeforePublicationKeepsTheRetainedStroke() {
        val base = dot(20.0, 20.0)
        val page = Page(200.0, 200.0, mutableListOf(base))
        val st = state(page)
        val jobs = pendingBuilds(st)
        st.cacheFor(page)
        st.refreshInk(listOf(page))

        val late = dot(150.0, 150.0)
        page.items.add(late)
        st.appendToCache(page, late)
        page.items.remove(late) // undo
        page.items.add(late) // redo before publication

        jobs.removeFirst().invoke()

        assertTrue(st.pendingCommitted(page).isEmpty())
        assertTrue(st.rawInkCache(page)!!.covers(late))
    }

    @Test
    fun aPatchedSharpLayerSurvivesTheCacheInvalidation() {
        val page = Page(200.0, 200.0)
        val st = CanvasState(Document(mutableListOf(page)), factory, Palette.DEFAULT).apply {
            viewportW = 800
            viewportH = 1000
            maxCachePx = 100.0 // past the cap, so a sharp frame exists
            relayout()
            runAsync = { it() }
        }
        st.requestSharpViewport()
        assertNotNull(st.sharpViewportBlit())
        st.dropCachesExcept(emptySet()) // remove the soft cache, keep the sharp frame

        val stroke = dot(60.0, 60.0)
        page.items.add(stroke)
        st.appendToCache(page, stroke)

        assertNotNull("a sharp frame just patched by the commit must stay valid", st.sharpViewportBlit())
        assertTrue("the sharp frame is already the visible copy", st.pendingCommitted(page).isEmpty())
    }

    @Test
    fun aStaleSharpLayerIsNotPreservedByTheCommit() {
        val page = Page(200.0, 200.0)
        val st = CanvasState(Document(mutableListOf(page)), factory, Palette.DEFAULT).apply {
            viewportW = 800
            viewportH = 1000
            maxCachePx = 100.0
            relayout()
            runAsync = { it() }
        }
        st.requestSharpViewport()
        assertNotNull(st.sharpViewportBlit())
        st.dropCachesExcept(emptySet())
        st.invalidatePageGeometry() // view changed: the sharp frame is no longer valid
        assertNull(st.sharpViewportBlit())

        val stroke = dot(60.0, 60.0)
        page.items.add(stroke)
        st.appendToCache(page, stroke)

        assertNull("a stale/invalid sharp frame must still be cleared", st.sharpViewportBlit())
        assertEquals(listOf(stroke), st.pendingCommitted(page))
    }


    @Test
    fun aRetainedStrokeIsDrawnByThePendingLayerAndNotAgainAfterTheCacheCoversIt() {
        val page = Page(200.0, 200.0)
        val st = state(page)
        val stroke = dot(50.0, 50.0)
        page.items.add(stroke)
        st.appendToCache(page, stroke)
        assertEquals(listOf(stroke), st.pendingCommitted(page))

        val before = FakeRenderer()
        st.paintPendingCommitted(page, before, underText = false)
        assertTrue("the pending layer must render the retained committed stroke", before.ribbonRuns.isNotEmpty())

        st.cacheFor(page) // sync publication proves the cache contains it
        assertTrue(st.pendingCommitted(page).isEmpty())

        val after = FakeRenderer()
        st.paintPendingCommitted(page, after, underText = false)
        assertTrue("the pending layer must not draw a second antialiased copy", after.ribbonRuns.isEmpty())
    }

    @Test
    fun sameDocumentInvalidationKeepsPendingStrokeAndPublicationReleasesIt() {
        val page = Page(200.0, 200.0)
        val st = state(page)
        val stroke = dot(40.0, 40.0)
        page.items.add(stroke)
        st.appendToCache(page, stroke)
        assertEquals(listOf(stroke), st.pendingCommitted(page))

        st.invalidateAllCaches()
        assertEquals("same-document invalidation must not drop the retained stroke", listOf(stroke), st.pendingCommitted(page))

        st.cacheFor(page)
        assertTrue(st.pendingCommitted(page).isEmpty())
        assertTrue(st.rawInkCache(page)!!.covers(stroke))
    }

    @Test
    fun documentReplacementCleanupRemovesPendingStroke() {
        val page = Page(200.0, 200.0)
        val st = state(page)
        val stroke = dot(40.0, 40.0)
        page.items.add(stroke)
        st.appendToCache(page, stroke)
        assertEquals(listOf(stroke), st.pendingCommitted(page))

        st.clearPendingCommits()
        assertTrue(st.pendingCommitted(page).isEmpty())
    }

    @Test
    fun offBandDropKeepsPendingStrokeForReturnNavigation() {
        val page = Page(200.0, 200.0)
        val st = state(page)
        val stroke = dot(40.0, 40.0)
        page.items.add(stroke)
        st.appendToCache(page, stroke)
        assertEquals(listOf(stroke), st.pendingCommitted(page))

        st.dropCachesExcept(emptySet())
        assertTrue("off-band pending must survive cache eviction", st.pendingCommittedPages().contains(page))
        assertEquals(listOf(stroke), st.pendingCommitted(page))

        st.cacheFor(page) // return and publication
        assertTrue(st.pendingCommitted(page).isEmpty())
    }

    @Test
    fun aPageRemovedAndReaddedKeepsItsPendingStroke() {
        val page = Page(200.0, 200.0)
        val st = state(page)
        val stroke = dot(40.0, 40.0)
        page.items.add(stroke)
        st.appendToCache(page, stroke)
        assertEquals(listOf(stroke), st.pendingCommitted(page))

        st.document.pages.remove(page)
        assertTrue(st.pendingCommittedPages().contains(page))
        assertEquals(listOf(stroke), st.pendingCommitted(page))

        st.document.pages.add(page)
        assertEquals(listOf(stroke), st.pendingCommitted(page))
        st.cacheFor(page)
        assertTrue(st.pendingCommitted(page).isEmpty())
        assertTrue(st.rawInkCache(page)!!.covers(stroke))
    }

    @Test
    fun invalidSharpFrameDoesNotSuppressPendingOverlay() {
        val page = Page(200.0, 200.0)
        val st = CanvasState(Document(mutableListOf(page)), factory, Palette.DEFAULT).apply {
            viewportW = 800
            viewportH = 1000
            maxCachePx = 100.0
            relayout()
            runAsync = { it() }
        }
        val stroke = dot(60.0, 60.0)
        page.items.add(stroke)
        st.appendToCache(page, stroke)
        st.requestSharpViewport()
        assertNotNull(st.sharpViewportBlit())
        assertTrue("a drawable sharp frame suppresses the pending overlay", st.pendingCommitted(page).isEmpty())

        st.pageFlipAnimating = true
        assertNull(st.sharpViewportBlit())
        assertEquals("an undrawable sharp frame must not suppress the overlay", listOf(stroke), st.pendingCommitted(page))

        st.pageFlipAnimating = false
        st.verticalScroll = false
        st.flipOffsetX = 1.0
        assertNull(st.sharpViewportBlit())
        assertEquals("a horizontal flip offset must not suppress the overlay", listOf(stroke), st.pendingCommitted(page))

        st.flipOffsetX = 0.0
        st.currentRow = 1
        assertNull(st.sharpViewportBlit())
        assertEquals("a different row must not suppress the overlay", listOf(stroke), st.pendingCommitted(page))
    }

    @Test
    fun liftedSelectionPreventsPendingDuplicate() {
        val page = Page(200.0, 200.0)
        val st = state(page)
        val stroke = dot(50.0, 50.0)
        page.items.add(stroke)
        st.appendToCache(page, stroke)
        assertEquals(listOf(stroke), st.pendingCommitted(page))

        st.isLiftedItem = { it === stroke }
        assertTrue(st.pendingCommitted(page).isEmpty())
        val r = FakeRenderer()
        st.paintPendingCommitted(page, r, underText = false)
        assertTrue("selection chrome owns the lifted copy", r.ribbonRuns.isEmpty())
    }

    @Test
    fun pendingInkRespectsUnderTextLayerClassification() {
        val page = Page(200.0, 200.0)
        val st = state(page)
        val fill = ShapeItem(
            ShapeKind.FILL, Pt(20.0, 20.0), Pt(100.0, 100.0), Rgba(1, 2, 3, 255), 0.0,
            Rgba(1, 2, 3, 255),
        )
        page.items.add(fill)
        st.appendToCache(page, fill)
        assertEquals(listOf(fill), st.pendingCommitted(page))

        val under = FakeRenderer()
        st.paintPendingCommitted(page, under, underText = true)
        assertTrue("under-text fill must render in the under layer", under.ops.isNotEmpty())

        val over = FakeRenderer()
        st.paintPendingCommitted(page, over, underText = false)
        assertTrue("under-text fill must not render in the over layer", over.ops.isEmpty())
    }

    @Test
    fun aSharpFramePublishedAfterRetentionSuppressesTheOverlayDuplicate() {
        val page = Page(200.0, 200.0)
        val st = CanvasState(Document(mutableListOf(page)), factory, Palette.DEFAULT).apply {
            viewportW = 800
            viewportH = 1000
            maxCachePx = 100.0
            relayout()
            runAsync = { it() }
        }
        val stroke = dot(60.0, 60.0)
        page.items.add(stroke)
        st.appendToCache(page, stroke)
        assertEquals(listOf(stroke), st.pendingCommitted(page))

        st.requestSharpViewport() // the sharp snapshot now contains the retained stroke
        assertNotNull(st.sharpViewportBlit())
        assertTrue("the sharp layer is the visible copy, so the overlay draws nothing", st.pendingCommitted(page).isEmpty())

        st.clearSharpViewport() // if the sharp layer goes, the retained item must take over again
        assertEquals(listOf(stroke), st.pendingCommitted(page))
    }

    @Test
    fun repairRegionAlsoRetainsTheSurvivingStrokeWhenNoCacheExists() {
        val page = Page(200.0, 200.0)
        val st = state(page)

        val stroke = dot(80.0, 80.0)
        page.items.add(stroke)
        assertFalse(st.repairRegion(page, stroke.paintBounds()))

        assertEquals(listOf(stroke), st.pendingCommitted(page))
    }
}
