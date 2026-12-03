package com.xnotes.canvas

import com.xnotes.core.geometry.Affine
import com.xnotes.core.geometry.Pt
import com.xnotes.core.geometry.Rect
import com.xnotes.core.model.CanvasItem
import com.xnotes.core.model.Document
import com.xnotes.core.model.Page
import com.xnotes.core.model.PageInsets
import com.xnotes.core.audio.InkFade
import com.xnotes.core.model.PageLayers
import com.xnotes.core.model.PageTemplates
import com.xnotes.core.model.Rgba
import com.xnotes.core.model.Stroke
import com.xnotes.core.model.TextMarkup
import com.xnotes.core.model.insets
import com.xnotes.core.model.resolvedPageColor
import com.xnotes.core.model.resolvedTemplate
import com.xnotes.core.pal.RasterSurface
import com.xnotes.core.pal.Renderer
import com.xnotes.core.pal.SurfaceFactory
import com.xnotes.core.stroke.StrokeGeometry
import com.xnotes.core.tools.Tool
import com.xnotes.platform.CancelToken
import com.xnotes.platform.PdfPriority
import com.xnotes.ui.theme.Palette
import java.util.Collections
import java.util.IdentityHashMap
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * Highlighters are composited live over the finished page each frame (so their MULTIPLY
 * blend darkens against paper, PDF background and ink alike), never baked into the
 * transparent ink cache that sits above the background — see [CanvasView]. All other
 * ink is cached.
 */
internal fun CanvasItem.isHighlighterInk(): Boolean = this is Stroke && this.tool == Tool.HIGHLIGHTER

/**
 * A rasterized page cache plus the resolution it was built at and the page-space rect it covers
 * (the page's footprint at build time). A margin edit moves that rect, so the entry is rebuilt on a
 * mismatch — and blitted stretched into the new one meanwhile, like a stale-resolution entry is
 * during a pinch.
 */
class CacheEntry(
    val surface: RasterSurface,
    val res: Double,
    val cover: Rect = Rect(0.0, 0.0, 0.0, 0.0),
    /**
     * True for the shared 1x1 sentinel an ink-free page holds instead of a full-size transparent
     * surface. Nothing is ever drawn into it: [CanvasState.appendToCache]/[CanvasState.repairRegion]
     * rebuild such a page before they would paint, and the draw loop skips blitting it.
     */
    val empty: Boolean = false,
) {
    /** A background layer's last markup edit held (see [CanvasState.rebakeBackground]). Main thread only. */
    var seq: Int = 0

    /**
     * Model items this cache currently holds pixels for. Used only to prove that a retained
     * committed item has reached the cache, so an overlay can stop drawing it. Identity-based and
     * reference-only: it never copies geometry or pixels.
     */
    internal val cachedItems: MutableSet<CanvasItem> =
        Collections.newSetFromMap(IdentityHashMap<CanvasItem, Boolean>())

    fun covers(item: CanvasItem): Boolean = cachedItems.contains(item)

    internal fun cover(item: CanvasItem) { cachedItems.add(item) }

    internal fun coverAll(items: Iterable<CanvasItem>) { for (item in items) cachedItems.add(item) }
}

/**
 * A cached highlighter ribbon: its opaque bitmap, the resolution + geometry + opaque colour it
 * was built from (any of which changing rebuilds it), and the page-local content rect it covers
 * (where the frame blits it). See [CanvasState.highlighterCacheFor].
 */
class HighlighterCacheEntry(
    val surface: RasterSurface,
    val res: Double,
    val geom: StrokeGeometry,
    val opaque: Rgba,
    val cover: Rect,
    val cuts: List<com.xnotes.core.model.CutEdge> = emptyList(),
)

/**
 * Room being opened or closed on [page], drawn before the page's caches hold it. While the pen drags
 * ([live]) the page is untouched, and its layout and drawing take the room on; once the edit is
 * made, the caches built before it are drawn the same way until their rebuilds land. Page space
 * throughout, down the page or across it when [sideways]: what lies before [split] stays, what lay
 * from [resume] on shows [shift] further along, and room opened between them is paper. [anchored]
 * stays put across the cut and is drawn live, [fills] under the ink and the rest over it. [cover]
 * is the footprint the old caches were built for.
 */
class RoomView(
    val page: Page,
    val sideways: Boolean,
    val split: Double,
    val resume: Double,
    val shift: Double,
    val anchored: List<CanvasItem>,
    val cover: Rect,
    val live: Boolean = true,
) {
    /** Anchored items drawn under the ink: dropped colour, which lies under the lines it fills. */
    val fills: List<CanvasItem> get() = anchored.filter { it is com.xnotes.core.model.ShapeItem && it.isFill }

    /** Anchored items drawn over the ink. */
    val over: List<CanvasItem> get() = anchored.filter { !(it is com.xnotes.core.model.ShapeItem && it.isFill) }
}

/** How a freshly opened document's initial view is chosen (see [CanvasState.establishInitialView]). */
sealed class InitialView {
    /** Fit the page width and start at the first page. */
    object FitWidth : InitialView()

    /** Reapply a remembered zoom + scroll. */
    class Restore(val zoom: Double, val scrollX: Double, val scrollY: Double) : InitialView()
}

/**
 * Owns the view-side state of the canvas (spec 05): document layout in content
 * space, the viewport (scroll + zoom), the content<->viewport transforms, page
 * navigation and the per-page raster cache.
 *
 * Pure of any Android View dependency so it can be unit-/instrument-tested; the
 * [CanvasView] drives it.
 */
class CanvasState(
    var document: Document,
    private val surfaceFactory: SurfaceFactory,
    var palette: Palette,
) {
    var zoom: Double = 1.0
    var scrollX: Double = 0.0
    var scrollY: Double = 0.0
    var viewportW: Int = 0
    var viewportH: Int = 0
    var renderScale: Double = 1.0

    /**
     * Viewport px a floating toolbar covers along each edge. The pages still run under it, but the
     * scroll range and the fits only count the clear area inside, so nothing is stuck beneath it.
     */
    var insetLeft: Double = 0.0
    var insetTop: Double = 0.0
    var insetRight: Double = 0.0
    var insetBottom: Double = 0.0
    val clearW: Double get() = viewportW - insetLeft - insetRight
    val clearH: Double get() = viewportH - insetTop - insetBottom

    /** The middle of the clear area, where zoom steps anchor. */
    fun clearCenter(): Pt = Pt(insetLeft + clearW / 2.0, insetTop + clearH / 2.0)

    /** User-set zoom limits (preferences); every zoom path clamps into [minZoom]..[maxZoom]. */
    var minZoom: Double = MIN_ZOOM
    var maxZoom: Double = MAX_ZOOM

    /**
     * Long-edge cap (content px) for the on-screen page caches; zoom past it renders the visible
     * region live (the sharp viewport) instead of caching the whole page. User-set in preferences.
     */
    var maxCachePx: Double = 2048.0

    /**
     * Elastic overscroll past the document's **bottom** end (viewport px, already damped). Positive
     * lifts the whole content up, opening a gap below the last page where the "pull to add page"
     * affordance is drawn (see [CanvasView]). Purely visual — it never changes [scrollX]/[scrollY] —
     * and is sprung back to 0 on release by the interaction layer. The interaction layer owns the
     * gesture; this field just lets [origin] and the draw loop see the live stretch.
     */
    var overscrollY: Double = 0.0

    /** Device pixels per dp (display density), set by the view. Lets the speed pen
     *  measure gesture speed in zoom- and device-independent dp (see [InteractionController]). */
    var devicePxPerDp: Double = 1.0
    var pageColorOverride: Rgba? = null
    var didInitialFit: Boolean = false

    /** The view to install on the next layout for a just-opened document (null ⇒ fit width);
     *  consumed by [establishInitialView] once the viewport is sized. */
    var pendingInitialView: InitialView? = null

    /** Horizontal margin on each side of the page column (0 ⇒ fit-width fills the viewport). */
    var sideMargin: Double = MARGIN

    /** Whether the hairline outline around each page is drawn (a user preference). */
    var pageBorders: Boolean = true

    /** Gap (content px) between pages — inside a spread, between rows, and between paginated
     *  rows alike — equal to [sideMargin] so spacing always matches the margin preference. */
    val pageGap: Double get() = sideMargin

    /** Margin (content px) above and below the content. Paginated it follows [sideMargin], so a
     *  0 px preference lets the fit-height magnet fill the viewport; vertical scrolling keeps the
     *  fixed [MARGIN] that holds the first page clear of the toolbar. */
    val vertMargin: Double get() = if (verticalScroll) MARGIN else sideMargin

    /** How pages group into layout rows (Single / Double / Cover); see [rowRanges]. */
    var viewingMode: ViewingMode = ViewingMode.SINGLE

    /**
     * True = continuous vertical scrolling (rows stack top-down). False = paginated: rows
     * lay out as a horizontal strip, the scroll window is clamped to [currentRow]'s span,
     * and the interaction layer flips between rows after a deliberate edge swipe.
     */
    var verticalScroll: Boolean = true

    /** The row the paginated view is on (its scroll window); moved by flips and [goToPage]. */
    var currentRow: Int = 0

    /**
     * Paginated horizontal drag (viewport px, positive toward the next row).
     * [origin] moves the current row with the finger; the renderer draws the
     * adjacent row using [linkedNeighbourOffset] until release settles the transition.
     */
    var flipOffsetX: Double = 0.0
    /**
     * During a linked-page drag, the adjacent row is drawn beside the current row.
     * This is visual only: hit testing remains limited to [currentRow] until release.
     */
    fun linkedNeighbourRow(): Int? {
        if (verticalScroll || flipOffsetX == 0.0) return null
        val target = currentRow + if (flipOffsetX > 0.0) 1 else -1
        return target.takeIf { it in rowRanges().indices }
    }

    /** Extra distance required for the adjacent row to enter from beyond the viewport. */
    fun linkedPageTravel(rowIndex: Int): Double {
        val rows = rowRanges()
        if (rows.isEmpty() || rowIndex !in rows.indices) return viewportW.toDouble()
        val neighbour = rowBounds(rows[rowIndex])
        val offset = linkedNeighbourOffset(rowIndex)
        // At the end of this drag the neighbour must occupy its regular resting position.
        // Derive travel from the very same geometry used to draw it to avoid snapping.
        val travel = offset.x + rowTargetScroll(rowIndex).x - scrollX
        return kotlin.math.abs(travel)
    }

    /**
     * Keep at least 100 dp between the two page edges, while ensuring the entering
     * page starts outside the viewport. The page-to-page gap is measured on screen,
     * so zoom and panning cannot cause the pages to overlap.
     */
    fun linkedNeighbourOffset(rowIndex: Int): Pt {
        val rows = rowRanges()
        val current = rowBounds(rows[currentRow.coerceIn(0, rows.lastIndex)])
        val neighbour = rowBounds(rows[rowIndex])
        val gapPx = 100.0 * devicePxPerDp
        val currentLeft = current.left * zoom - scrollX
        val currentRight = current.right * zoom - scrollX
        val targetEdge = if (rowIndex > currentRow) {
            max(viewportW.toDouble(), currentRight + gapPx)
        } else {
            min(0.0, currentLeft - gapPx)
        }
        val neighbourEdge = if (rowIndex > currentRow) neighbour.left else neighbour.right
        return Pt(
            targetEdge - (neighbourEdge * zoom - scrollX),
            scrollY - flipLandingScrollY(rowIndex), // drawn where the turn will land it
        )
    }

    /** The scroll Y a turn to [row] lands at: where the row rests, or the same reading height between two tall pages. */
    private fun flipLandingScrollY(row: Int): Double {
        val rows = rowRanges()
        val before = rowBounds(rows[currentRow.coerceIn(0, rows.lastIndex)])
        val after = rowBounds(rows[row])
        val sy = if (before.h * zoom >= clearH && after.h * zoom >= clearH) {
            scrollY + (after.top - before.top) * zoom
        } else {
            rowTargetScroll(row).y
        }
        return rowClampedScroll(row, scrollX, sy).y
    }

    /** True only while an incoming paginated row or cancelled edge-pull is animating. */
    var pageFlipAnimating: Boolean = false

    /**
     * Whole-file clockwise page rotation (0/90/180/270), applied by the view: pages lay
     * out with their rotated footprints ([displayW]/[displayH]) and their page-space
     * content is painted through [applyPageTransform]. Model/page space never rotates —
     * caches, items and hit geometry stay in page space and map through
     * [toPageSpace]/[fromPageSpace] at the display boundary.
     */
    var rotationDeg: Int = 0

    /**
     * [page]'s resolved margins in content px (page override -> document -> none). A margin grows
     * the paper *outside* the page's content box without moving anything on it, so page space keeps
     * its coordinates and simply starts negative on a margined edge — see [footprint].
     */
    fun insets(page: Page): PageInsets = page.insets(document)

    /** Page width including its margins (unrotated), and room still being dragged open on it. */
    fun outerW(page: Page): Double = insets(page).let { it.left + page.width + it.right } + roomGrowth(page, true)

    /** Page height including its margins (unrotated), and room still being dragged open on it. */
    fun outerH(page: Page): Double = insets(page).let { it.top + page.height + it.bottom } + roomGrowth(page, false)

    /** Room opening or closing under the pen, or waiting for the caches to catch up with one (see [RoomView]). */
    var roomView: RoomView? = null

    /**
     * Paints, in page space, the paper the old layers of [RoomView.page] leave bare: on a PDF page
     * the room, ruled like its margins, and on a plain one the page it grew by. Installed by the host,
     * which holds the templates.
     */
    var paintRoomPaper: ((view: RoomView, r: Renderer) -> Unit)? = null

    /** How much the room still under the pen adds to [page] along one axis: none once the page itself has it. */
    private fun roomGrowth(page: Page, sideways: Boolean): Double {
        val v = roomView ?: return 0.0
        return if (v.live && v.page === page && v.sideways == sideways) v.shift else 0.0
    }

    /** [page]'s ink layer as cached, whatever footprint it was built for, for drawing room through an old one. */
    fun rawInkCache(page: Page): CacheEntry? = caches[page]

    /** [page]'s background layer as cached, whatever footprint it was built for. */
    fun rawBackgroundCache(page: Page): CacheEntry? = if (hasPageBackground(page)) bgCaches[page] else null

    /**
     * The room [view] drew has been made: keep its old caches showing it until rebuilds that hold it
     * land, which the changed footprint schedules, and lay the note out round the page as it now is.
     */
    fun settleRoom(view: RoomView) {
        roomView = RoomView(view.page, view.sideways, view.split, view.resume, view.shift, view.anchored, view.cover, live = false)
        staleInk.remove(view.page)
        cacheGen++
        sharpGen++
        relayout()
    }

    /** True once [page]'s caches hold what a settled [roomView] drew, so it can go. */
    fun roomSettled(page: Page): Boolean {
        val f = footprint(page)
        val ink = caches[page]
        if (ink != null && ink.cover != f) return false
        val bg = rawBackgroundCache(page)
        return bg == null || bg.cover == f
    }

    /** The whole paper in page space, margins included: the rect every page-space painter fills. */
    fun footprint(page: Page): Rect {
        val i = insets(page)
        return Rect(-i.left, -i.top, i.left + page.width + i.right, i.top + page.height + i.bottom)
    }

    /** On-screen (display) width of [page]'s footprint under the current rotation. */
    fun displayW(page: Page): Double = if (rotationDeg == 90 || rotationDeg == 270) outerH(page) else outerW(page)

    /** On-screen (display) height of [page]'s footprint under the current rotation. */
    fun displayH(page: Page): Double = if (rotationDeg == 90 || rotationDeg == 270) outerW(page) else outerH(page)

    /** Map a page-local display point (relative to the page rect's top-left) into page space. */
    fun displayToPage(page: Page, p: Pt): Pt {
        val i = insets(page)
        val q = when (rotationDeg) {
            90 -> Pt(p.y, outerH(page) - p.x)
            180 -> Pt(outerW(page) - p.x, outerH(page) - p.y)
            270 -> Pt(outerW(page) - p.y, p.x)
            else -> p
        }
        return if (i.isZero) q else Pt(q.x - i.left, q.y - i.top)
    }

    /** Map a page-space point into page-local display coordinates. */
    fun pageToDisplay(page: Page, p: Pt): Pt {
        val i = insets(page)
        val q = if (i.isZero) p else Pt(p.x + i.left, p.y + i.top)
        return when (rotationDeg) {
            90 -> Pt(outerH(page) - q.y, q.x)
            180 -> Pt(outerW(page) - q.x, outerH(page) - q.y)
            270 -> Pt(q.y, outerW(page) - q.x)
            else -> q
        }
    }

    /** Map a page-local display rect into page space (axis-aligned; corners re-normalize). */
    fun displayRectToPage(page: Page, r: Rect): Rect =
        Rect.fromPoints(displayToPage(page, Pt(r.left, r.top)), displayToPage(page, Pt(r.right, r.bottom)))

    /** A content-space point mapped into page [i]'s page space. */
    fun toPageSpace(i: Int, content: Pt): Pt {
        val pr = pageRects[i]
        return displayToPage(document.pages[i], Pt(content.x - pr.left, content.y - pr.top))
    }

    /** A page-space point of page [i] mapped into content space. */
    fun fromPageSpace(i: Int, p: Pt): Pt {
        val pr = pageRects[i]
        val d = pageToDisplay(document.pages[i], p)
        return Pt(pr.left + d.x, pr.top + d.y)
    }

    /**
     * Whether [stroke], whose samples are page-space of page [pageIndex], has a sample that maps to
     * a different page. Used to decide whether a provisional stroke that was kept on its starting
     * page must be replayed through the normal hand-over so its off-page part is not clipped.
     * Gap samples belong to no page and do not count, exactly as [pageIndexAtContent] treats them.
     */
    fun strokeCrossesPage(pageIndex: Int, stroke: Stroke): Boolean {
        if (stroke.straight) return false // a straight line is one segment by definition
        for (i in 0 until stroke.sampleCount) {
            val content = fromPageSpace(pageIndex, Pt(stroke.xAt(i), stroke.yAt(i)))
            val page = pageIndexAtContent(content)
            if (page != null && page != pageIndex) return true
        }
        return false
    }

    /** An axis-aligned content rect mapped into page [i]'s page space (re-normalized). */
    fun toPageSpaceRect(i: Int, r: Rect): Rect =
        Rect.fromPoints(toPageSpace(i, Pt(r.left, r.top)), toPageSpace(i, Pt(r.right, r.bottom)))

    /** An axis-aligned page-space rect of page [i] mapped into content space (re-normalized). */
    fun fromPageSpaceRect(i: Int, r: Rect): Rect =
        Rect.fromPoints(fromPageSpace(i, Pt(r.left, r.top)), fromPageSpace(i, Pt(r.right, r.bottom)))

    /** Rotate a content-space vector (an offset/delta) into page space. */
    fun vectorToPageSpace(v: Pt): Pt = when (rotationDeg) {
        90 -> Pt(v.y, -v.x)
        180 -> Pt(-v.x, -v.y)
        270 -> Pt(-v.y, v.x)
        else -> v
    }

    /**
     * Take [r] — already translated to a page rect's top-left — into page space: the view rotation,
     * then the page's margins, so page-space painting lands inside the paper's display footprint.
     * The inverse of [displayToPage].
     */
    fun applyPageTransform(r: Renderer, page: Page) {
        when (rotationDeg) {
            90 -> { r.translate(outerH(page), 0.0); r.rotate(90.0) }
            180 -> { r.translate(outerW(page), outerH(page)); r.rotate(180.0) }
            270 -> { r.translate(0.0, outerW(page)); r.rotate(270.0) }
        }
        val i = insets(page)
        if (!i.isZero) r.translate(i.left, i.top)
    }

    /** [pageToDisplay] as an affine (page space → page-local display coords). */
    private fun displayAffine(page: Page): Affine {
        val rot = when (rotationDeg) {
            90 -> Affine(0.0, 1.0, -1.0, 0.0, outerH(page), 0.0)
            180 -> Affine(-1.0, 0.0, 0.0, -1.0, outerW(page), outerH(page))
            270 -> Affine(0.0, -1.0, 1.0, 0.0, 0.0, outerW(page))
            else -> Affine.IDENTITY
        }
        val i = insets(page)
        return if (i.isZero) rot else rot.compose(Affine(1.0, 0.0, 0.0, 1.0, i.left, i.top))
    }

    /** [displayToPage] as an affine (page-local display coords → page space). */
    private fun pageAffine(page: Page): Affine {
        val rot = when (rotationDeg) {
            90 -> Affine(0.0, -1.0, 1.0, 0.0, 0.0, outerH(page))
            180 -> Affine(-1.0, 0.0, 0.0, -1.0, outerW(page), outerH(page))
            270 -> Affine(0.0, 1.0, -1.0, 0.0, outerW(page), 0.0)
            else -> Affine.IDENTITY
        }
        val i = insets(page)
        return if (i.isZero) rot else Affine(1.0, 0.0, 0.0, 1.0, -i.left, -i.top).compose(rot)
    }

    /**
     * Express a content-space affine [world] in page [i]'s page space, so it can be baked
     * into item geometry: conjugates by the page's display map (translation + rotation + margins).
     */
    fun affineToPageSpace(i: Int, world: Affine): Affine {
        val local = world.translatedFrame(pageRects[i].topLeft)
        val page = document.pages[i]
        if (rotationDeg == 0 && insets(page).isZero) return local
        return pageAffine(page).compose(local.compose(displayAffine(page)))
    }

    /** While true (a pinch that has moved the zoom) caches are blitted stale-scaled
     *  instead of rebuilt every frame; they rebuild at the final resolution when
     *  the gesture ends. */
    var zoomingInProgress: Boolean = false

    /** When true, zoom is fixed (pinch pans only, zoom buttons/fit are no-ops). */
    var zoomLocked: Boolean = false
    /** Paginated only: pages move up and down freely and pinches never snap to a fit (the View menu toggle). */
    var freeMovement: Boolean = false

    /**
     * True while the view is sitting at fit-to-width. Set when a pinch snaps to fit-width (or
     * [fitWidth]/[resetViewToFitWidth] land there), cleared whenever the zoom moves off it. Drives
     * [reflowFitWidthForResize] so the page re-fits when the usable width changes (e.g. the sidebar
     * opens) — independent of [zoomLocked], which only freezes user zoom gestures.
     */
    var fitWidthActive: Boolean = false

    /** Like [fitWidthActive] but for the paginated fit-to-height magnet ([fitHeightZoom]). */
    var fitHeightActive: Boolean = false

    /** Items excluded from the cache (lifted for selection/editing); set by the interaction layer. */
    var isLiftedItem: (CanvasItem) -> Boolean = { false }

    /**
     * Optional page-background painter (PDF / template). [region] is the page-local content rect
     * to render — the whole page for the page cache/thumbnails, or just the visible sub-rect for
     * the sharp viewport — so the painter can rasterize only that slice at full resolution.
     * [priority] is the queue priority the build was scheduled at, and [cancel] is its request token:
     * the painter must pass both to the PDF layer (see `Editor.paintBackground`) so an obsolete page
     * stops before or during its PDFium render. Both are null/default for a synchronous build.
     */
    var paintPageBackground: ((
        page: Page, renderer: Renderer, res: Double, region: Rect,
        cancel: CancelToken?, priority: PdfPriority,
    ) -> Unit)? = null

    /**
     * Optional flow-text painter (the document-wide typed text). It paints onto the
     * transparent ink layer *before* the page items, so ink annotates over text while
     * text sits over the page background. [region] is the page-local rect being
     * painted, like [paintPageBackground]. Runs on cache threads: the installed hook
     * must read only an immutable published layout snapshot, never the live model.
     */
    var paintFlow: ((page: Page, renderer: Renderer, region: Rect) -> Unit)? = null

    /**
     * Whether the published flow actually paints anything on [page]. Lets an ink cache skip its
     * full-size surface for a page with no items and no flow text. Main-thread install; the callback
     * must read only the immutable published layout (it runs on cache threads). Null falls back to
     * assuming any installed [paintFlow] may paint, so an older host keeps building full surfaces.
     */
    var hasFlowContent: ((page: Page) -> Boolean)? = null

    /**
     * Optional painter for the flow's formulas, which [paintFlow] leaves out of every cache:
     * [CanvasView] paints them over the background each frame, so one that finishes setting
     * appears without its page being rebuilt. Like [paintFlow] it reads only the published layout.
     */
    var paintMath: ((page: Page, renderer: Renderer, region: Rect) -> Unit)? = null

    /** Optional: queue the formulas of a page about to scroll in, to be drawn at [scale] screen px per page px. */
    var prefetchMath: ((page: Page, scale: Double) -> Unit)? = null

    /**
     * True while a flow-text caret session is live: screen ink caches build WITHOUT
     * the flow and [CanvasView] paints it immediate-mode each frame instead, so a
     * keystroke never waits for a cache rebuild. Session start/end must invalidate
     * the flow-bearing pages so the layers swap cleanly.
     */
    var flowLifted: Boolean = false

    /**
     * Per-page caches, split into two layers so an ink edit never re-rasterizes the
     * (costly) page background: [caches] holds the transparent **ink** layer (the
     * strokes/shapes/text), [bgCaches] holds the rendered **background** layer
     * (PDF/template) and stays empty when there is none. Both are blitted — background
     * then ink — over the paper fill. Surfaces are intentionally **not** recycled on
     * eviction; GC reclaims them once nothing holds them. Both maps are touched only on
     * the main thread.
     */
    private val caches = HashMap<Page, CacheEntry>()
    private val bgCaches = HashMap<Page, CacheEntry>()

    /**
     * The shared 1x1 transparent surface an ink-free page's cache holds. Allocating it costs one
     * pixel, never a page-sized bitmap; it is never drawn into or recycled (see [CacheEntry.empty]).
     */
    private val emptyInkSurface: RasterSurface by lazy { surfaceFactory.create(1, 1, 1.0) }

    /**
     * Per-highlighter opaque-ribbon bitmaps. Highlighters can't be baked into [caches] (they
     * MULTIPLY against the live page, not the transparent ink layer above it), so the draw loop
     * composites them every frame — but re-tessellating a self-overlapping ribbon each frame stalls
     * scrolling. Each entry holds the stroke's ribbon rendered once at full opacity; the frame just
     * blits it with the stroke's alpha + MULTIPLY (see [highlighterCacheFor] and [CanvasView]). Keyed
     * by stroke identity (model items compare by identity); rebuilt when the stroke's geometry
     * instance changes (any edit nulls it), its colour changes, or the resolution moves. Touched on
     * the main thread only and pruned to the visible pages' highlighters each frame.
     */
    private val hlCaches = HashMap<Stroke, HighlighterCacheEntry>()

    /**
     * Pages whose strokes have built ribbon geometry ([Stroke.geometry]), so eviction can walk only
     * the pages that leave the band instead of the whole document every frame.
     *
     * Geometry is only ever built as a side effect of rasterizing a page, so its lifetime tracks the
     * page cache's: a stroke holds its ribbon exactly while its page holds a raster. Left unbounded
     * it is the second biggest thing in a dense note (54 MB on a 27-page file, ~30 bytes per sample)
     * and it never came back, because nothing dropped it on scroll.
     */
    private val geomPages = HashSet<Page>()

    /**
     * Off-UI-thread plumbing for the *non-blocking* cache path ([cacheForOrSchedule] /
     * [backgroundForOrSchedule]). The canvas calls those from `onDraw`; when a freshly
     * scrolled-in page has no current-resolution cache yet, the heavy rasterization runs
     * on a background thread and the finished surface is published back on
     * [postToMain], which then asks for a repaint via [onCacheReady]. This keeps the
     * scroll frame from stalling while a new page is rasterized — the page just appears a
     * frame or two later. The defaults run inline so unit tests stay synchronous.
     *
     * [runAsync] is for ink-only builds; [runAsyncBackground] for anything that may call the PDF
     * layer and block on the shared PDFium thread. Production wires them to two different
     * executors so a PDF render cannot hold up an ink-cache rebuild. When [runAsyncBackground] is
     * null both go to [runAsync], which keeps the existing synchronous-test harnesses working.
     */
    var runAsync: (work: () -> Unit) -> Unit = { it() }
    var runAsyncBackground: ((work: () -> Unit) -> Unit)? = null
    var postToMain: (work: () -> Unit) -> Unit = { it() }
    var onCacheReady: (() -> Unit)? = null

    /** Approximate queued background (PDF) work, used to stop speculative prefetch piling up. */
    var backgroundQueueDepth: () -> Int = { 0 }

    /** Approximate queued ink-cache work, used to stop speculative prefetch piling up. */
    var inkQueueDepth: () -> Int = { 0 }

    private fun runInk(work: () -> Unit) = runAsync(work)

    private fun runBackground(work: () -> Unit) = (runAsyncBackground ?: runAsync)(work)

    /** A scheduled background build: its cancellation token and the page whose cache it fills. */
    private class BackgroundRequest(val token: CancelToken, val priority: PdfPriority)

    /** Pages with a build in flight, so we never queue the same page twice. */
    private val pendingInk = HashMap<Page, Any>()
    private val pendingBg = HashMap<Page, BackgroundRequest>()

    /** Tokens of whole-background rebakes in flight, by page, so invalidation can stop them too. */
    private val rebakeTokens = HashMap<Page, CancelToken>()

    /**
     * The pages the last frame's cache band kept. Written on the main thread and read by background
     * builds to skip work whose page has already left the band. Null until the first band update,
     * so a build scheduled before any draw is never skipped.
     */
    @Volatile private var bandKeep: Set<Page>? = null

    /**
     * True while a pointer is down on the canvas (handwriting, pan, pinch or any other gesture).
     * Speculative PDF prefetch is suspended while it is set, and an in-flight [PdfPriority.WARM]
     * background request is cancelled, so it cannot occupy the single PDFium thread ahead of the
     * page being drawn or the ink being written. Set by [CanvasView] from the touch stream; the
     * next frame after release resumes normal prefetch (no timer).
     */
    @Volatile var inputActive: Boolean = false
        private set

    /** Where [repairRegion] repainted a page while its build was in flight, to paint again on what the build brings. */
    private val repairedMeanwhile = HashMap<Page, Rect>()

    /** A finished item whose cache cannot yet be proven to contain it. Drawn by the canvas overlay meanwhile. */
    private class PendingCommit(val item: CanvasItem)
    private val pendingCommits = HashMap<Page, MutableList<PendingCommit>>()

    /** Retain [item] until its pixels are proven to be in a published page cache. */
    private fun holdCommitted(page: Page, item: CanvasItem) {
        val list = pendingCommits.getOrPut(page) { ArrayList() }
        if (list.none { it.item === item }) list.add(PendingCommit(item))
    }

    /**
     * Items still waiting for their cache pixels. An item already covered by the visible cache is
     * not returned (unless a replacement build is in flight, in which case the record is kept until
     * that build publishes but is not drawn twice). Absent items are forgotten.
     */
    fun pendingCommitted(page: Page): List<CanvasItem> {
        val list = pendingCommits[page] ?: return emptyList()
        val entry = caches[page]
        val drawableSharp = sharpFrame?.takeIf(::sharpFrameIsDrawable)
        val out = ArrayList<CanvasItem>(list.size)
        val it = list.iterator()
        while (it.hasNext()) {
            val item = it.next().item
            if (page.items.none { current -> current === item }) {
                it.remove()
                continue
            }
            if (entry?.visiblyCovers(page, item) == true) {
                // The visible cache already has the pixels. Keep the record across an in-flight
                // replacement, but do not draw the item twice.
                if (page !in pendingInk) it.remove()
                continue
            }
            if (drawableSharp?.covers(item) == true) {
                continue // the current sharp layer is already showing this item
            }
            if (isLiftedItem(item)) continue // selection chrome is drawing the lifted copy
            out.add(item)
        }
        if (list.isEmpty()) pendingCommits.remove(page)
        return out
    }

    /** Pages with a retained committed item, for the canvas overlay to visit. */
    fun pendingCommittedPages(): Set<Page> = pendingCommits.keys.toSet()

    /** Explicit document-replacement cleanup. Same-document cache invalidation must not call this. */
    fun clearPendingCommits() {
        pendingCommits.clear()
        repairedMeanwhile.clear()
    }

    /**
     * Paint the retained items for [page] that belong to the under-text or over-text committed
     * layer. The caller owns the page clip/transform; this is the shared layer-selection rule used
     * by [CanvasView] and tests.
     */
    fun paintPendingCommitted(page: Page, r: Renderer, underText: Boolean) {
        val pending = pendingCommitted(page)
        if (pending.isEmpty()) return
        for (item in page.items) {
            if (pending.none { it === item }) continue
            if (isUnderText(page, item) == underText) paintItem(item, r)
        }
    }

    /** Whether [entry] is missing pixels for an item that has been retained for this page. */
    private fun hasUncoveredPending(page: Page, entry: CacheEntry?): Boolean {
        val list = pendingCommits[page] ?: return false
        var uncovered = false
        val it = list.iterator()
        while (it.hasNext()) {
            val item = it.next().item
            if (page.items.none { current -> current === item }) {
                it.remove()
                continue
            }
            if (isLiftedItem(item)) continue // selection chrome is drawing it
            if (entry?.covers(item) != true) uncovered = true
        }
        if (list.isEmpty()) pendingCommits.remove(page)
        return uncovered
    }

    /** Drop retained items that [entry] now contains, and absent items that no longer exist. */
    private fun releaseCoveredPending(page: Page, entry: CacheEntry) {
        val list = pendingCommits[page] ?: return
        list.removeAll { p ->
            page.items.none { current -> current === p.item } || entry.visiblyCovers(page, p.item)
        }
        if (list.isEmpty()) pendingCommits.remove(page)
    }

    /** Retain the current items a region repair is about to make visible while the cache is missing. */
    private fun holdItemsIntersecting(page: Page, rect: Rect) {
        val entry = caches[page]
        for (item in page.items) {
            if (item.isHighlighterInk() || isLiftedItem(item)) continue
            if (!item.paintBounds().intersects(rect)) continue
            if (entry?.visiblyCovers(page, item) == true) continue
            holdCommitted(page, item)
        }
    }

    /** Record a repair to replay only if the pending build publishes its snapshot. */
    private fun notePendingRepair(page: Page, rect: Rect) {
        repairedMeanwhile[page] = repairedMeanwhile[page]?.union(rect) ?: rect
    }

    /**
     * Pages whose cached ink is known to be out of date and is being rebuilt off-thread (see
     * [refreshAllInk]). The surface stays in [caches] and keeps being blitted meanwhile, so the page
     * shows its pre-edit content for a frame or two rather than blanking; the flag is what makes
     * [usableFor] say no, since an edit leaves the entry's cover and resolution both matching.
     */
    private val staleInk = HashSet<Page>()

    /**
     * Bumped by every **ink/content** cache invalidation. An in-flight ink build captures the value
     * at schedule time and checks it before doing the expensive work and before publishing.
     */
    @Volatile private var cacheGen = 0

    /**
     * Bumped only by invalidations that make in-flight **PDF/template background** builds obsolete.
     * Keeping it separate from [cacheGen] means an ink edit (undo/redo, playback fade, erase repair)
     * does not discard a PDF render that is still perfectly publishable.
     */
    @Volatile private var bgGen = 0

    // --- sharp viewport (past the resolution cap) ---

    // Two layers, like the page cache, so an erase can clear ink in a region without
    // disturbing the (PDF/paper) background underneath: [base] holds window bg + paper +
    // background + labels, [ink] holds just the strokes on a transparent surface.
    private class SharpFrame(
        val base: RasterSurface,
        val ink: RasterSurface,
        val sx: Double,
        val sy: Double,
        val z: Double,
        val gen: Int,
        val row: Int,
        /** The last markup edit its base layer holds, like [CacheEntry.seq]. */
        val seq: Int,
    ) {
        /**
         * True once [sharpViewportBlit] has handed this frame to a Canvas. From that point a
         * hardware-accelerated Canvas/RenderThread may still reference its bitmaps after the draw
         * call returns, so they are left to GC instead of being recycled on replacement/clear.
         * Main thread only.
         */
        var drawn = false

        /** Guard against releasing the same frame twice. Main thread only. */
        var released = false

        /** Committed items whose pixels this sharp layer holds, for overlay de-duplication. */
        internal val cachedItems: MutableSet<CanvasItem> =
            Collections.newSetFromMap(IdentityHashMap<CanvasItem, Boolean>())

        fun covers(item: CanvasItem): Boolean = cachedItems.contains(item)

        internal fun cover(item: CanvasItem) { cachedItems.add(item) }

        internal fun coverAll(items: Iterable<CanvasItem>) { for (item in items) cachedItems.add(item) }
    }

    private var sharpFrame: SharpFrame? = null
    private var pendingSharp = false

    /**
     * Release a published frame's surfaces only when it is provably unseen. A frame that was never
     * handed to a Canvas is safe to recycle synchronously; a drawn one is left to GC because
     * CanvasView is hardware accelerated and the RenderThread may still hold its bitmaps.
     * Main thread only.
     */
    private fun releaseSharpFrame(frame: SharpFrame?) {
        if (frame == null || frame.drawn || frame.released) return
        frame.released = true
        frame.base.recycle()
        frame.ink.recycle()
    }

    /** Drop the published frame, releasing it now only when it was never drawn. Main thread only. */
    private fun dropSharpFrame() {
        val old = sharpFrame
        sharpFrame = null
        releaseSharpFrame(old)
    }

    /** The view an in-flight sharp render was requested for, and its request token. */
    private class SharpRequest(
        val token: CancelToken,
        val gen: Int,
        val row: Int,
        val sx: Double,
        val sy: Double,
        val z: Double,
    )

    private var sharpRequest: SharpRequest? = null

    /**
     * Edits landed while a sharp render was in flight (its item snapshot predates them):
     * page + page-local dirty rect, replayed onto the fresh frame at publish so ink drawn
     * (or erased) during the build doesn't vanish (or reappear) when the sharp layer settles.
     */
    private val pendingSharpEdits = ArrayList<Pair<Page, Rect>>()

    /** Bumped on any content/layout change so a stale sharp viewport is discarded. */
    private var sharpGen = 0

    private class SharpPageSnap(
        val page: Page,
        val pr: Rect,
        val items: InkItems,
        val region: Rect,
        val index: Int,
    )

    var pageRects: List<Rect> = emptyList()
        private set
    var contentW: Double = 2 * MARGIN
        private set
    var contentH: Double = 2 * MARGIN
        private set

    // --- layout ---

    /**
     * Pages grouped into layout rows by [viewingMode], as consecutive page-index ranges:
     * Single = one page per row, Double = pairs (1-2, 3-4, …), Cover = the first page
     * alone, then pairs (2-3, 4-5, …) so facing pages line up like a book.
     */
    fun rowRanges(): List<IntRange> {
        val n = document.pages.size
        if (n == 0) return emptyList()
        return when (viewingMode) {
            ViewingMode.SINGLE -> (0 until n).map { it..it }
            ViewingMode.DOUBLE -> (0 until n step 2).map { it..min(it + 1, n - 1) }
            ViewingMode.COVER -> buildList {
                add(0..0)
                var i = 1
                while (i < n) {
                    add(i..min(i + 1, n - 1))
                    i += 2
                }
            }
        }
    }

    /** The layout row containing [pageIndex]. */
    fun rowOf(pageIndex: Int): IntRange {
        val last = document.pages.lastIndex
        val i = pageIndex.coerceIn(0, last)
        return when (viewingMode) {
            ViewingMode.SINGLE -> i..i
            ViewingMode.DOUBLE -> (i - i % 2).let { it..min(it + 1, last) }
            ViewingMode.COVER ->
                if (i == 0) 0..0 else (if (i % 2 == 1) i else i - 1).let { it..min(it + 1, last) }
        }
    }

    fun relayout() {
        sharpGen++ // page layout / viewport size changed: the sharp viewport must re-render
        bgGen++ // footprints/resolutions moved for every background build
        clearSharpViewport()
        cancelBackgroundRenders()
        bandKeep = null // re-derived at the start of the next frame
        val pages = document.pages
        if (pages.isEmpty()) {
            pageRects = emptyList()
            contentW = 2 * sideMargin
            contentH = 2 * vertMargin
            currentRow = 0
            return
        }
        // Rects hold the pages' display footprints — rotation swaps their width/height. A row's
        // pages sit side by side, vertically centred within their row so facing pages align.
        val rows = rowRanges()
        val rowWidths = rows.map { r -> r.sumOf { displayW(pages[it]) } + (r.last - r.first) * pageGap }
        val rowHeights = rows.map { r -> r.maxOf { displayH(pages[it]) } }
        val rects = arrayOfNulls<Rect>(pages.size)
        if (verticalScroll) {
            // Rows stack top-down, centred against the widest row.
            val maxW = rowWidths.max()
            var y = vertMargin // vertical top margin (keeps the page below the toolbar)
            for ((ri, row) in rows.withIndex()) {
                var x = sideMargin + (maxW - rowWidths[ri]) / 2.0
                for (i in row) {
                    rects[i] = Rect(x, y + (rowHeights[ri] - displayH(pages[i])) / 2.0, displayW(pages[i]), displayH(pages[i]))
                    x += displayW(pages[i]) + pageGap
                }
                y += rowHeights[ri] + pageGap
            }
            contentW = maxW + 2 * sideMargin
            contentH = (y - pageGap) + vertMargin
        } else {
            // Paginated: rows run left-to-right in one strip, each top-aligned below the margin.
            val maxH = rowHeights.max()
            var x = sideMargin
            for ((ri, row) in rows.withIndex()) {
                var rx = x
                for (i in row) {
                    rects[i] = Rect(rx, vertMargin + (rowHeights[ri] - displayH(pages[i])) / 2.0, displayW(pages[i]), displayH(pages[i]))
                    rx += displayW(pages[i]) + pageGap
                }
                x += rowWidths[ri] + pageGap
            }
            contentW = (x - pageGap) + sideMargin
            contentH = maxH + 2 * vertMargin
        }
        pageRects = rects.map { it!! }
        currentRow = currentRow.coerceIn(0, rows.lastIndex)
        clampScroll()
    }

    /** Index (into [rowRanges]) of the row containing [pageIndex]. */
    fun rowIndexOf(pageIndex: Int): Int {
        val first = rowOf(pageIndex).first
        return rowRanges().indexOfFirst { it.first == first }.coerceAtLeast(0)
    }

    /** The union of a row's page rects (content space). */
    fun rowBounds(row: IntRange): Rect {
        var acc: Rect? = null
        for (i in row) pageRects.getOrNull(i)?.let { acc = acc?.union(it) ?: it }
        return acc ?: Rect(0.0, 0.0, 1.0, 1.0)
    }

    /** The paginated scroll target for [rowIndex]: keep the zoom, land centred if the row fits, else at its top. */
    fun rowTargetScroll(rowIndex: Int): Pt {
        val rows = rowRanges()
        if (rows.isEmpty()) return Pt(0.0, 0.0)
        val rb = rowBounds(rows[rowIndex.coerceIn(0, rows.lastIndex)])
        val minX = (rb.left - sideMargin) * zoom - insetLeft
        val maxX = (rb.right + sideMargin) * zoom - viewportW + insetRight
        val sx = if (maxX < minX) (minX + maxX) / 2.0 else minX
        val sy = if (rb.h * zoom < clearH) {
            rb.centerY * zoom - clearCenter().y
        } else {
            (rb.top * zoom - TOP_GAP - insetTop).coerceAtLeast(-insetTop)
        }
        return Pt(sx, sy)
    }

    /** True when the paginated view rests against its row's [next]-side edge (a flip is armed). */
    fun atRowEdge(next: Boolean): Boolean {
        val rows = rowRanges()
        if (rows.isEmpty()) return false
        val rb = rowBounds(rows[currentRow.coerceIn(0, rows.lastIndex)])
        val minX = (rb.left - sideMargin) * zoom - insetLeft
        val maxX = (rb.right + sideMargin) * zoom - viewportW + insetRight
        if (maxX < minX) return true // the row fits: both edges at once
        return if (next) scrollX >= maxX - 1.0 else scrollX <= minX + 1.0
    }

    /** Re-derive [currentRow] from the scroll position (a restored view / fresh layout). */
    fun syncCurrentRowToScroll() {
        if (verticalScroll) return
        val rows = rowRanges()
        if (rows.isEmpty()) {
            currentRow = 0
            return
        }
        val cx = (scrollX + clearCenter().x) / zoom
        var best = 0
        var bestD = Double.MAX_VALUE
        rows.forEachIndexed { i, row ->
            val d = abs(rowBounds(row).centerX - cx)
            if (d < bestD) {
                bestD = d
                best = i
            }
        }
        currentRow = best
    }

    // --- transforms ---

    fun origin(): Pt {
        val cw = contentW * zoom
        val ch = contentH * zoom
        // Paginated: the row clamp centres the row when it fits, so the scroll always wins; the
        // whole strip must never be centred (a spread or a taller page would push a page off centre).
        val ox = (if (!verticalScroll || cw >= clearW) -scrollX else insetLeft + (clearW - cw) / 2.0) - flipOffsetX
        val oy = (if (!verticalScroll || ch >= clearH) -scrollY else insetTop + (clearH - ch) / 2.0) - overscrollY
        return Pt(ox, oy)
    }

    fun contentToViewport(p: Pt): Pt {
        val o = origin()
        return Pt(p.x * zoom + o.x, p.y * zoom + o.y)
    }

    fun viewportToContent(p: Pt): Pt {
        val o = origin()
        return Pt((p.x - o.x) / zoom, (p.y - o.y) / zoom)
    }

    fun visibleContentRect(): Rect =
        Rect.fromPoints(viewportToContent(Pt(0.0, 0.0)), viewportToContent(Pt(viewportW.toDouble(), viewportH.toDouble())))

    // A floating bar lets the scroll run past the content's edges by as much as it covers.
    fun minScrollX(): Double = -insetLeft
    fun minScrollY(): Double = -insetTop
    fun maxScrollX(): Double = max(minScrollX(), ceil(contentW * zoom - viewportW + insetRight))
    fun maxScrollY(): Double = max(minScrollY(), ceil(contentH * zoom - viewportH + insetBottom))

    fun clampScroll() {
        if (!verticalScroll && pageRects.isNotEmpty()) {
            // Paginated: the scroll window is the current row's span (plus the side margins);
            // a row narrower/shorter than the viewport pins centred/top instead of drifting.
            val c = rowClampedScroll(currentRow, scrollX, scrollY)
            scrollX = c.x
            scrollY = c.y
            return
        }
        scrollX = scrollX.coerceIn(minScrollX(), maxScrollX())
        scrollY = scrollY.coerceIn(minScrollY(), maxScrollY())
    }

    /** ([sx], [sy]) clamped into [rowIndex]'s paginated scroll window, without mutating state. */
    fun rowClampedScroll(rowIndex: Int, sx: Double, sy: Double): Pt {
        val rows = rowRanges()
        if (rows.isEmpty()) return Pt(sx, sy)
        val rb = rowBounds(rows[rowIndex.coerceIn(0, rows.lastIndex)])
        val minX = (rb.left - sideMargin) * zoom - insetLeft
        val maxX = (rb.right + sideMargin) * zoom - viewportW + insetRight
        val cx = if (maxX < minX) (minX + maxX) / 2.0 else sx.coerceIn(minX, maxX)
        if (!freeMovement) {
            // A page that fits sits centred and can't move, and a tall one stops at its margins.
            val minY = (rb.top - vertMargin) * zoom - insetTop
            val maxY = (rb.bottom + vertMargin) * zoom - viewportH + insetBottom
            return Pt(cx, if (maxY < minY) (minY + maxY) / 2.0 else sy.coerceIn(minY, maxY))
        }
        // Free movement: a page moves until its top or bottom edge reaches the middle of the clear area.
        val mid = clearCenter().y
        return Pt(cx, sy.coerceIn(rb.top * zoom - mid, rb.bottom * zoom - mid))
    }

    fun scrollBy(dx: Double, dy: Double) {
        scrollX += dx
        scrollY += dy
        clampScroll()
    }

    /** Scroll so content rect [c] is on screen, [margin] viewport px clear of the edges and any toolbar; not at all if it is. */
    fun scrollIntoView(c: Rect, margin: Double) {
        val tl = contentToViewport(Pt(c.left, c.top))
        val br = contentToViewport(Pt(c.right, c.bottom))
        val left = insetLeft + margin
        val right = viewportW - insetRight - margin
        val top = insetTop + margin
        val bottom = viewportH - insetBottom - margin
        if (right <= left || bottom <= top) return
        val dx = if (tl.x < left || br.x > right) (tl.x + br.x) / 2 - (left + right) / 2 else 0.0
        val dy = if (tl.y < top || br.y > bottom) (tl.y + br.y) / 2 - (top + bottom) / 2 else 0.0
        if (dx != 0.0 || dy != 0.0) scrollBy(dx, dy)
    }

    // --- pages & navigation ---

    // --- page style resolution (current page -> document "all pages" -> global default) ---

    /** Resolved paper colour for [page], or null to fall back to the theme paper (see [paperColor]). */
    fun effectivePageColor(page: Page): Rgba? = page.resolvedPageColor(document, pageColorOverride)

    /** Resolved page template key for [page] ([PageTemplates.NONE] when nothing in the chain sets one). */
    fun effectiveTemplate(page: Page): String = page.resolvedTemplate(document)

    fun paperColor(page: Page): Rgba = effectivePageColor(page) ?: palette.paper

    /**
     * The pages the view may draw (and touch). Vertical mode shows everything the viewport
     * reaches. The paginated view shows exactly one row at any moment: [currentRow]
     * (zooming out must not creep the neighbouring rows into view). An edge pull just
     * reveals empty background, never the neighbour.
     */
    fun drawablePageRange(): IntRange {
        val last = document.pages.lastIndex
        if (verticalScroll) return 0..last
        val rows = rowRanges()
        if (rows.isEmpty()) return 0..last
        return rows[currentRow.coerceIn(0, rows.lastIndex)]
    }

    /** Index of the page whose rect contains a content-space point, or null. Hidden paginated
     *  neighbours never hit, so ink/erases/taps can't land on a page that isn't shown. */
    fun pageIndexAtContent(p: Pt): Int? {
        val drawable = drawablePageRange()
        for (i in pageRects.indices) if (i in drawable && pageRects[i].contains(p)) return i
        return null
    }

    /**
     * The page under [content], or the nearest shown one (drags cross the gaps between pages),
     * with the point in its page space clamped to the page.
     */
    fun pagePointAt(content: Pt): Pair<Int, Pt>? {
        var pi = pageIndexAtContent(content)
        if (pi == null) {
            val drawable = drawablePageRange()
            var bestD = Double.MAX_VALUE
            for (i in pageRects.indices) {
                if (i !in drawable) continue // never target a hidden paginated neighbour
                val d = pageRects[i].distanceTo(content)
                if (d < bestD) {
                    bestD = d
                    pi = i
                }
            }
        }
        val index = pi ?: return null
        if (pageRects.getOrNull(index) == null) return null
        val page = document.pages.getOrNull(index) ?: return null
        val p = toPageSpace(index, content)
        return index to Pt(p.x.coerceIn(0.0, page.width), p.y.coerceIn(0.0, page.height))
    }

    /** The current page (spec 05 §4): contains the viewport vertical centre, biased by half a gap.
     *  Paginated mode reads it from [currentRow] instead (the page under the viewport centre). */
    fun currentPageIndex(): Int {
        if (pageRects.isEmpty()) return 0
        if (!verticalScroll) {
            val rows = rowRanges()
            val row = rows[currentRow.coerceIn(0, rows.lastIndex)]
            val cx = viewportToContent(Pt(viewportW / 2.0, viewportH / 2.0)).x
            for (i in row) if (pageRects[i].right + pageGap / 2.0 > cx) return i
            return row.last
        }
        val centerY = viewportToContent(Pt(viewportW / 2.0, viewportH / 2.0)).y
        for (i in pageRects.indices) {
            if (pageRects[i].bottom + pageGap / 2.0 > centerY) return i
        }
        return pageRects.size - 1
    }

    /**
     * True when the bottom edge of the last page is at or above the viewport's bottom — i.e. the
     * document's end is genuinely on screen. The pull-past-the-end (add-page) elastic keys off this
     * rather than inferring "at the end" from a rejected downward scroll, so it can never arm while
     * there is still document below the fold — even when a transient bad scroll/layout state right
     * after a document opens would make the bottom scroll clamp fire. Computed through the same
     * [origin]/transform that draws the frame, so it can never disagree with what the user sees.
     */
    fun isDocumentEndVisible(): Boolean {
        if (pageRects.isEmpty()) return false
        // The last row's lowest edge is contentH - vertMargin whatever the viewing mode.
        return contentToViewport(Pt(0.0, contentH - vertMargin)).y <= viewportH - insetBottom + 1.0
    }

    /** The first page of the row after the one containing [from] (page-nav stepping). */
    fun nextPageIndex(from: Int): Int = min(rowOf(from).last + 1, document.pages.lastIndex.coerceAtLeast(0))

    /** The first page of the row before the one containing [from] (page-nav stepping). */
    fun prevPageIndex(from: Int): Int = rowOf(max(rowOf(from).first - 1, 0)).first

    fun goToPage(index: Int) {
        if (pageRects.isEmpty()) return
        val i = index.coerceIn(0, pageRects.size - 1)
        if (!verticalScroll) {
            // Paginated: jump the scroll window to the page's row and land at its top.
            currentRow = rowIndexOf(i)
            flipOffsetX = 0.0
            val t = rowTargetScroll(currentRow)
            scrollX = t.x
            scrollY = t.y
            clampScroll()
            return
        }
        // Navigate to the page's whole layout row, so a Double/Cover spread centres as one.
        val row = rowOf(i)
        val top = row.minOf { pageRects[it].top }
        val centerX = (row.minOf { pageRects[it].left } + row.maxOf { pageRects[it].right }) / 2.0
        // Scroll so the page top clears the toolbar with a small gap, so no part of the
        // page is hidden behind the chrome.
        scrollY = (top * zoom - TOP_GAP - insetTop).coerceAtLeast(-insetTop)
        scrollX = centerX * zoom - clearCenter().x
        clampScroll()
    }

    /** After a relayout, scroll by as much as [page] moved from [was], so it stays where it showed. */
    fun keepPageInPlace(page: Page, was: Rect) {
        val i = document.pages.indexOfFirst { it === page }
        val now = pageRects.getOrNull(i) ?: return
        scrollX += (now.left - was.left) * zoom
        scrollY += (now.top - was.top) * zoom
        if (!verticalScroll) currentRow = rowIndexOf(i)
        clampScroll()
    }

    /** End a paginated turn on [row], at the height the slide showed it at. */
    fun landFlip(row: Int) {
        val rows = rowRanges()
        if (row !in rows.indices) return
        val landing = flipLandingScrollY(row)
        goToPage(rows[row].first)
        scrollY = landing
        clampScroll()
        clearSharpViewport()
    }

    // --- zoom ---

    fun setZoomAnchored(focusViewport: Pt, newZoom: Double) {
        if (zoomLocked) return
        val z = newZoom.coerceIn(minZoom, maxZoom)
        if (abs(z - zoom) < 1e-9) return
        fitWidthActive = false // an explicit zoom step leaves the fit magnets
        fitHeightActive = false
        val anchor = viewportToContent(focusViewport)
        zoom = z
        scrollX = anchor.x * z - focusViewport.x
        scrollY = anchor.y * z - focusViewport.y
        invalidateCachesForZoom()
        clampScroll()
    }

    /** The scroll, zoom and fit magnets at one moment, for [restoreView]. */
    class ViewSnapshot(val zoom: Double, val scrollX: Double, val scrollY: Double, val fitWidth: Boolean, val fitHeight: Boolean)

    fun snapshotView(): ViewSnapshot = ViewSnapshot(zoom, scrollX, scrollY, fitWidthActive, fitHeightActive)

    /** Put the view back as [v] found it, rebuilding the page caches if the zoom moved. */
    fun restoreView(v: ViewSnapshot) {
        if (abs(v.zoom - zoom) >= 1e-9) {
            zoom = v.zoom
            invalidateCachesForZoom()
        }
        fitWidthActive = v.fitWidth
        fitHeightActive = v.fitHeight
        scrollX = v.scrollX
        scrollY = v.scrollY
        clampScroll()
    }

    fun zoomByStep(zoomIn: Boolean) {
        val factor = if (zoomIn) ZOOM_STEP else 1.0 / ZOOM_STEP
        setZoomAnchored(clearCenter(), zoom * factor)
    }

    /** Pull the live zoom back inside [minZoom]..[maxZoom] after the limits changed, anchored at
     *  the viewport centre. Deliberately ignores the zoom lock: a limit edit must always win. */
    fun clampZoomToLimits() {
        val z = zoom.coerceIn(minZoom, maxZoom)
        if (abs(z - zoom) < 1e-9) return
        if (viewportW == 0 || viewportH == 0) {
            zoom = z // not laid out yet; the initial view will place the scroll
            return
        }
        val focus = clearCenter()
        val anchor = viewportToContent(focus)
        zoom = z
        fitWidthActive = false
        fitHeightActive = false
        scrollX = anchor.x * z - focus.x
        scrollY = anchor.y * z - focus.y
        invalidateCachesForZoom()
        clampScroll()
    }

    fun fitWidth() {
        if (zoomLocked || contentW <= 0.0 || viewportW == 0) return
        val cur = currentPageIndex()
        zoom = fitWidthZoom()
        fitWidthActive = true
        fitHeightActive = false
        invalidateCachesForZoom()
        goToPage(cur)
    }

    fun fitHeight() {
        val pages = document.pages
        if (zoomLocked || pages.isEmpty() || viewportH == 0) return
        val cur = currentPageIndex()
        val magnet = fitHeightZoom() // paginated: land exactly where a pinch's height magnet does
        zoom = if (magnet > 0.0) magnet else ((clearH - 60.0) / displayH(pages[cur])).coerceIn(minZoom, maxZoom)
        fitWidthActive = false
        fitHeightActive = magnet > 0.0
        invalidateCachesForZoom()
        goToPage(cur)
    }

    fun fitPage() {
        val pages = document.pages
        if (zoomLocked || pages.isEmpty() || viewportW == 0 || viewportH == 0) return
        val cur = currentPageIndex()
        val page = pages[cur]
        val w = displayW(page) + 2 * sideMargin
        val h = displayH(page) + 2 * vertMargin
        if (w <= 0.0 || h <= 0.0) return
        zoom = min(clearW / w, clearH / h).coerceIn(minZoom, maxZoom)
        fitWidthActive = false
        fitHeightActive = false
        invalidateCachesForZoom()
        goToPage(cur)
    }

    // --- fit-to-width snapping (spec 05) ---

    /** The zoom at which the page column exactly fills the viewport width, or 0 if not measurable.
     *  Paginated mode fits the current row (the strip as a whole is never the fit target). */
    fun fitWidthZoom(): Double {
        if (viewportW == 0) return 0.0
        if (!verticalScroll) {
            val rows = rowRanges()
            if (rows.isEmpty()) return 0.0
            val w = rowBounds(rows[currentRow.coerceIn(0, rows.lastIndex)]).w + 2 * sideMargin
            return if (w <= 0.0) 0.0 else (clearW / w).coerceIn(minZoom, maxZoom)
        }
        if (contentW <= 0.0) return 0.0
        return (clearW / contentW).coerceIn(minZoom, maxZoom)
    }

    /** The zoom at which the current paginated row (plus the vertical margins) exactly fills
     *  the viewport height. 0 in vertical mode — the height magnet only exists paginated. */
    fun fitHeightZoom(): Double {
        if (verticalScroll || viewportH == 0) return 0.0
        val rows = rowRanges()
        if (rows.isEmpty()) return 0.0
        val h = rowBounds(rows[currentRow.coerceIn(0, rows.lastIndex)]).h + 2 * vertMargin
        return if (h <= 0.0) 0.0 else (clearH / h).coerceIn(minZoom, maxZoom)
    }

    /**
     * Live magnetic fit for a pinch: within [SNAP_TO_FIT_WIDTH] of fit-to-width the zoom sticks
     * to exactly fit-width and sets [fitWidthActive]; in paginated mode fit-to-height is a second
     * magnet with the same band and feel ([fitHeightZoom] / [fitHeightActive]), the nearer target
     * winning when both grab. Otherwise [raw] passes through and both flags clear. Returns the
     * zoom the caller applies; the false→true transition of either flag surfaces the lock hint.
     */
    fun snapZoomToFit(raw: Double): Double {
        if (!verticalScroll && freeMovement) { // free movement pinches straight past both magnets
            fitWidthActive = false
            fitHeightActive = false
            return raw
        }
        val fitW = fitWidthZoom()
        val fitH = fitHeightZoom()
        val nearW = fitW > 0.0 && abs(raw - fitW) <= fitW * SNAP_TO_FIT_WIDTH
        val nearH = fitH > 0.0 && abs(raw - fitH) <= fitH * SNAP_TO_FIT_WIDTH
        val pickH = nearH && (!nearW || abs(raw - fitH) < abs(raw - fitW))
        fitHeightActive = pickH
        fitWidthActive = nearW && !pickH
        return when {
            pickH -> fitH
            fitWidthActive -> fitW
            else -> raw
        }
    }

    /**
     * Re-fit to the available space after a viewport resize (e.g. the sidebar opened/closed), but
     * only while [fitWidthActive] (or, paginated, [fitHeightActive]). Deliberately ignores
     * [zoomLocked]: when the usable space changes, staying fit matters more than holding the
     * exact zoom number.
     */
    fun reflowFitWidthForResize() {
        if (contentW <= 0.0 || viewportW == 0) return
        if (fitHeightActive && !verticalScroll) {
            val fit = fitHeightZoom()
            if (fit <= 0.0) return
            zoom = fit
            invalidateCachesForZoom()
            clampScroll() // the row window recentres/pins for the new zoom
            return
        }
        if (!fitWidthActive) return
        // Keep the content under the viewport's vertical centre put (don't jump to the page top) and
        // re-centre horizontally; only the width-driven zoom changes.
        val center = clearCenter()
        val centerContentY = viewportToContent(center).y
        zoom = fitWidthZoom()
        scrollX = minScrollX()
        scrollY = centerContentY * zoom - center.y
        invalidateCachesForZoom()
        clampScroll()
    }

    // --- initial view (on opening a document) ---

    /**
     * Set zoom + scroll directly when opening a document. Unlike [setZoomAnchored] this
     * ignores the zoom lock — switching documents isn't a user zoom gesture, and the new
     * document must land at its own view rather than inherit the previous one's.
     */
    fun setView(newZoom: Double, sx: Double, sy: Double) {
        zoom = newZoom.coerceIn(minZoom, maxZoom)
        scrollX = sx
        scrollY = sy
        syncCurrentRowToScroll() // paginated: land on the restored row before the clamp
        // A restored view that lands at a fit target should still auto-refit on resize.
        val targetW = fitWidthZoom()
        val targetH = fitHeightZoom()
        fitHeightActive = targetH > 0.0 && abs(zoom - targetH) <= targetH * SNAP_TO_FIT_WIDTH
        fitWidthActive = !fitHeightActive && targetW > 0.0 && abs(zoom - targetW) <= targetW * SNAP_TO_FIT_WIDTH
        invalidateCachesForZoom()
        clampScroll()
    }

    /** Fit page width and scroll to the first page, ignoring the zoom lock (document open). */
    fun resetViewToFitWidth() {
        if (contentW <= 0.0 || viewportW == 0) return
        currentRow = 0 // paginated fit-width targets the first row
        zoom = fitWidthZoom()
        fitWidthActive = true
        fitHeightActive = false
        invalidateCachesForZoom()
        goToPage(0)
    }

    /**
     * Apply [pendingInitialView] (or fit width when it's null/[InitialView.FitWidth]) once the
     * viewport is sized, and mark the initial fit done. Called when a document is opened and from
     * the view's first layout; resets the view explicitly so a previous document's zoom/scroll
     * (or a stale zoom lock) can never carry over.
     */
    fun establishInitialView() {
        if (viewportW <= 0 || viewportH <= 0) return
        when (val v = pendingInitialView) {
            is InitialView.Restore -> setView(v.zoom, v.scrollX, v.scrollY)
            else -> resetViewToFitWidth()
        }
        pendingInitialView = null
        didInitialFit = true
    }

    // --- page cache ---

    private fun clampedRes(page: Page): Double {
        var res = zoom * renderScale
        // The footprint, not the outer size: room still under the pen must not resize the caches it is drawn through.
        val f = footprint(page)
        val longEdge = max(f.w, f.h)
        if (longEdge * res > maxCachePx) res = maxCachePx / longEdge
        return res.coerceAtLeast(0.01)
    }

    /** The device px per page px a page's caches are built at (clamped by [maxCachePx]). */
    fun cacheResolution(page: Page): Double = clampedRes(page)

    fun cacheFor(page: Page): CacheEntry {
        val res = clampedRes(page)
        val existing = caches[page]
        if (existing != null && existing.usableFor(page, res) && !hasUncoveredPending(page, existing)) {
            return existing
        }
        return buildCache(page, res).also {
            caches[page] = it
            staleInk.remove(page)
            releaseCoveredPending(page, it)
        }
    }

    /** Whether this entry still matches [page]'s footprint and the [target] resolution, and holds
     *  the page's current content ([staleInk]). An empty entry has no pixels at any resolution, so
     *  a zoom change does not make it obsolete. */
    private fun CacheEntry.usableFor(page: Page, target: Double): Boolean =
        page !in staleInk && cover == footprint(page) &&
            (empty || zoomingInProgress || abs(res - target) < 1e-6)

    /** Whether this entry is currently blitted for [page], and holds [item]'s pixels. */
    private fun CacheEntry.visiblyCovers(page: Page, item: CanvasItem): Boolean =
        !empty && cover == footprint(page) && covers(item)

    /**
     * Like [cacheFor] but never rasterizes on the calling (UI) thread: returns the ready
     * surface when one exists, otherwise schedules the build on [runAsync] and returns the
     * stale-resolution surface to blit meanwhile (or null when the page has never been
     * cached, in which case the caller draws bare paper until the build lands).
     *
     * [prefetch] marks speculative work: it is skipped if the page has left the band by the time
     * the build's turn comes, whereas a page the draw loop is showing is never skipped on band
     * grounds (only a newer generation or cancellation can invalidate it).
     */
    fun cacheForOrSchedule(page: Page, prefetch: Boolean = false): CacheEntry? {
        val res = clampedRes(page)
        val existing = caches[page]
        if (existing != null && existing.usableFor(page, res) && !hasUncoveredPending(page, existing)) {
            return existing
        }
        scheduleInk(page, res, prefetch)
        // Sync scheduler filled it; async leaves the stale entry (or null). A stale *resolution* is
        // still blitted (scaled) so a pinch never flashes, but a stale *footprint* is not: stretching
        // a whole page while a margin slider is dragged reads far worse than bare paper does.
        // A retained committed item whose cache is being rebuilt is drawn by the overlay, so returning
        // the old entry here is safe; it keeps the rest of the page visible in the meantime.
        return caches[page]?.takeIf { it.cover == footprint(page) }
    }

    /** Whether [page] is in the last frame's cache band; true before the first band update. */
    private fun inBand(page: Page): Boolean = bandKeep?.contains(page) ?: true

    /**
     * True when an ink build is still worth doing: the ink generation has not moved, and —
     * for speculative work only — the page is still in the band. A visible page is checked
     * against the band at publish time instead, because the draw loop schedules it before that
     * frame's band has been published.
     */
    private fun isInkBuildCurrent(page: Page, gen: Int, prefetch: Boolean): Boolean =
        gen == cacheGen && (!prefetch || inBand(page))

    /**
     * True when a PDF/template background build is still worth doing: the background generation
     * has not moved, the request has not been cancelled, and speculative work is still in band.
     */
    private fun isBackgroundBuildCurrent(
        page: Page, gen: Int, prefetch: Boolean, token: CancelToken,
    ): Boolean = gen == bgGen && !token.isCancelled && (!prefetch || inBand(page))

    private fun scheduleInk(page: Page, res: Double, prefetch: Boolean) {
        if (pendingInk.containsKey(page)) return
        val request = Any()
        pendingInk[page] = request
        val gen = cacheGen
        val items = cacheItems(page) // snapshot on the UI thread
        val withFlow = !flowLifted // snapshot too; the generation guard discards stale builds
        val work = {
            var entry: CacheEntry? = null
            try {
                // Speculative ink queued before a pointer landed must not allocate a page-sized
                // surface while that pointer is still active. Visible builds are never skipped.
                val deferred = prefetch && inputActive
                if (!deferred && isInkBuildCurrent(page, gen, prefetch)) {
                    entry = renderInk(page, res, items, withFlow)
                }
            } finally {
                postToMain {
                    val mine = pendingInk[page] === request
                    if (mine) pendingInk.remove(page)
                    val meanwhile = if (mine) repairedMeanwhile.remove(page) else null
                    if (entry != null && mine && gen == cacheGen && inBand(page)) {
                        // An empty build cannot carry a retained stroke. Keep the old cache (if
                        // any) and let the next frame schedule a full build from the model rather
                        // than publishing a sentinel that would hide the stroke.
                        if (entry.empty && hasUncoveredPending(page, null)) {
                            caches[page]?.let { releaseCoveredPending(page, it) }
                        } else {
                            caches[page] = entry
                            staleInk.remove(page)
                            // The build painted from what it read then; a repair since, as a
                            // playhead crossing ink, would be lost. An empty build owns no pixels,
                            // so there is nothing to replay and the shared sentinel must not be touched.
                            if (!entry.empty) meanwhile?.let {
                                repaintCached(entry, page, it)
                            }
                            releaseCoveredPending(page, entry)
                        }
                    }
                    // Repaint either way. A build the page outgrew mid-flight (a margin drag bumps the
                    // generation on every tick) is discarded here, and the draw loop is what schedules
                    // its replacement — but every frame while this one was in flight was turned away by
                    // [pendingInk], so without this the page would sit blank until something else drew.
                    onCacheReady?.invoke()
                }
            }
        }
        try {
            runInk(work)
        } catch (t: Throwable) {
            // A rejected executor must not leave the page permanently marked pending.
            if (pendingInk[page] === request) pendingInk.remove(page)
            throw t
        }
    }

    /** A page's cached ink either side of its typed text (see [PageLayers]). */
    private class InkItems(val under: List<CanvasItem>, val over: List<CanvasItem>)

    /**
     * The ink a playback fades, read by every painter of a page, off the main thread too; immutable
     * and swapped whole. Whoever changes it repaints what changed: a fade baked into a cache stays.
     */
    @Volatile
    var fade: InkFade? = null

    /** Paint one item, faint if the playback fades it. */
    fun paintItem(item: CanvasItem, r: Renderer) {
        val f = fade
        if (f == null || !f.fades(item)) return item.paint(r)
        r.saveLayerAlpha(item.paintBounds(), InkFade.ALPHA)
        item.paint(r)
        r.restore()
    }

    /**
     * Items baked into a page's ink cache: all but lifted items and highlighters ([isHighlighterInk]
     * — those composite live so they MULTIPLY against the background). While the flow is lifted, so
     * are the fills under it, which the view then paints live beneath it.
     */
    private fun cacheItems(page: Page): InkItems {
        val n = PageLayers.underText(page.items)
        val under = if (flowLifted) emptyList() else page.items.subList(0, n).filter { !isLiftedItem(it) }
        val over = page.items.subList(n, page.items.size).filter { !isLiftedItem(it) && !it.isHighlighterInk() }
        return InkItems(under, over)
    }

    private fun buildCache(page: Page, res: Double): CacheEntry =
        renderInk(page, res, cacheItems(page), includeFlow = !flowLifted)

    private fun renderInk(page: Page, res: Double, items: InkItems, includeFlow: Boolean): CacheEntry {
        val cover = footprint(page)
        // Nothing to bake: no strokes/shapes, no flow text (and, with no predicate installed, assume
        // any flow painter may draw). Keep a 1x1 sentinel instead of a full page of transparent ARGB;
        // an unannotated imported PDF otherwise carries one such surface per cached page.
        val drawsFlow = includeFlow && (hasFlowContent?.invoke(page) ?: (paintFlow != null))
        if (items.under.isEmpty() && items.over.isEmpty() && !drawsFlow) {
            // The page may still hold highlighter ribbons, whose geometry is built by
            // highlighterCacheFor() outside the ink cache. Register it so leaving the band also
            // releases that geometry instead of leaking it for the session.
            noteGeometryBuilt(page)
            return CacheEntry(emptyInkSurface, res, cover, empty = true)
        }
        val w = InkGrid.surfacePx(cover.w, res)
        val h = InkGrid.surfacePx(cover.h, res)
        val surface = surfaceFactory.create(w, h, 1.0)
        surface.fill(TRANSPARENT)
        val r = surface.renderer()
        r.scale(res, res)
        r.translate(-cover.left, -cover.top) // the surface covers the margins, so page space starts inset
        val f = fade
        InkFade.paint(items.under, r, f) { it.paint(r) }
        if (includeFlow) paintFlow?.invoke(page, r, cover)
        InkFade.paint(items.over, r, f) { it.paint(r) }
        noteGeometryBuilt(page)
        return CacheEntry(surface, res, cover).also {
            it.coverAll(items.under)
            it.coverAll(items.over)
        }
    }

    /** Record that [page]'s strokes now hold ribbon geometry. Called from the cache threads too, so
     *  the set is synchronized; it is touched once per page build, never per item. */
    fun noteGeometryBuilt(page: Page) {
        synchronized(geomPages) { geomPages.add(page) }
    }

    /**
     * Release ribbon geometry for every page outside [keep], and forget it. Only the pages that
     * actually leave are walked, so a steady scroll pays for one page.
     *
     * [Stroke.releaseGeometry] drops the ribbon but keeps the bounds rects: [Stroke.bounds] is built
     * from the geometry, and band selection reads it across pages it never painted, so discarding it
     * too would rebuild the whole ribbon just to hand back a rectangle.
     */
    fun releaseGeometryExcept(keep: Set<Page>) {
        synchronized(geomPages) {
            if (geomPages.isEmpty()) return
            val it = geomPages.iterator()
            while (it.hasNext()) {
                val page = it.next()
                if (page in keep) continue
                for (item in page.items) if (item is Stroke) item.releaseGeometry()
                it.remove()
            }
        }
    }

    /**
     * The cached opaque-ribbon bitmap for highlighter [stroke] on [page], built lazily and reused
     * until the stroke is edited (its [Stroke.geometry] instance changes), its colour changes, or the
     * resolution moves — rebuilt on zoom-settle, while mid-pinch the stale-resolution bitmap is
     * blitted scaled (like the page caches). The caller composites it with the stroke's alpha and
     * MULTIPLY so it darkens against the live page; see [CanvasView].
     */
    fun highlighterCacheFor(stroke: Stroke, page: Page): HighlighterCacheEntry {
        val res = clampedRes(page)
        val g = stroke.geometry()
        val opaque = stroke.renderColor.withAlpha(255)
        val existing = hlCaches[stroke]
        if (existing != null && existing.geom === g && existing.opaque == opaque && existing.cuts === stroke.cuts &&
            (zoomingInProgress || abs(existing.res - res) < 1e-6)
        ) {
            return existing
        }
        return buildHighlighter(stroke, res, g, opaque).also {
            hlCaches[stroke] = it
            // Its ribbon geometry lives on the Stroke, outside [caches]; register the page so
            // releaseGeometryExcept() gives it back when the page leaves the band.
            noteGeometryBuilt(page)
        }
    }

    private fun buildHighlighter(stroke: Stroke, res: Double, g: StrokeGeometry, opaque: Rgba): HighlighterCacheEntry {
        val cover = stroke.bounds().outset(HL_PAD)
        val w = ceil(cover.w * res).toInt().coerceAtLeast(1)
        val h = ceil(cover.h * res).toInt().coerceAtLeast(1)
        val surface = surfaceFactory.create(w, h, 1.0)
        surface.fill(TRANSPARENT)
        val r = surface.renderer()
        r.scale(res, res)
        r.translate(-cover.left, -cover.top)
        stroke.paintHighlighterRibbon(r)
        return HighlighterCacheEntry(surface, res, g, opaque, cover, stroke.cuts)
    }

    /**
     * Whether [page] has anything in its background layer — a PDF page, a resolved ruling or markups.
     * Plain colour pages return false so no (large, transparent) background surface is allocated,
     * even though [paintPageBackground] is always installed for the pattern path.
     */
    fun hasPageBackground(page: Page): Boolean =
        paintPageBackground != null &&
            (page.pdfPage != null || effectiveTemplate(page) != PageTemplates.NONE || page.markups.isNotEmpty())

    /**
     * The page's rendered background layer (PDF/template) at the current resolution,
     * or null when the document has no page background. Built once and reused across
     * ink edits — rebuilt only when the resolution changes — so erasing/repairing ink
     * never re-rasterizes the (expensive) background.
     */
    fun backgroundFor(page: Page): CacheEntry? {
        if (!hasPageBackground(page)) return null
        val res = clampedRes(page)
        val existing = bgCaches[page]
        if (existing != null && existing.usableFor(page, res)) return existing
        return buildBackground(page, res, PdfPriority.VISIBLE_RENDER, null)?.also {
            it.seq = markupSeq
            bgCaches[page] = it
        }
    }

    /**
     * Non-blocking counterpart to [backgroundFor]; see [cacheForOrSchedule]. [priority] is the
     * queue priority the PDF render will run at — [PdfPriority.WARM] for speculative prefetch,
     * which also marks the build as band-bound; the visible page uses [PdfPriority.VISIBLE_RENDER].
     */
    fun backgroundForOrSchedule(
        page: Page,
        priority: PdfPriority = PdfPriority.VISIBLE_RENDER,
        prefetch: Boolean = priority == PdfPriority.WARM,
    ): CacheEntry? {
        if (!hasPageBackground(page)) return null
        val res = clampedRes(page)
        val existing = bgCaches[page]
        if (existing != null && existing.usableFor(page, res)) return existing
        scheduleBg(page, res, priority, prefetch)
        return bgCaches[page]?.takeIf { it.cover == footprint(page) }
    }

    private fun scheduleBg(page: Page, res: Double, priority: PdfPriority, prefetch: Boolean) {
        val pending = pendingBg[page]
        if (pending != null) {
            // A page that was merely prefetched and is now on screen supersedes its WARM request:
            // cancel it and queue the visible build so the PDFium thread does not finish speculative
            // work first. Anything else stays de-duplicated as before.
            if (pending.priority != PdfPriority.WARM || priority == PdfPriority.WARM) return
            pending.token.cancel()
        }
        val request = BackgroundRequest(CancelToken(), priority)
        pendingBg[page] = request
        val gen = bgGen
        val seq = markupSeq // the build reads the markups after this, so it holds every edit up to here
        val work = {
            var entry: CacheEntry? = null
            try {
                if (isBackgroundBuildCurrent(page, gen, prefetch, request.token)) {
                    entry = buildBackground(page, res, priority, request.token)
                }
            } finally {
                postToMain {
                    val mine = pendingBg[page] === request
                    if (mine) pendingBg.remove(page)
                    if (entry != null && mine && gen == bgGen && inBand(page) && !request.token.isCancelled) {
                        bgCaches[page] = entry.also { it.seq = seq }
                    }
                    onCacheReady?.invoke() // discarded or not; see [scheduleInk]
                }
            }
        }
        try {
            runBackground(work)
        } catch (t: Throwable) {
            if (pendingBg[page] === request) pendingBg.remove(page)
            throw t
        }
    }

    private fun buildBackground(
        page: Page, res: Double, priority: PdfPriority, token: CancelToken?,
    ): CacheEntry? {
        if (token?.isCancelled == true) return null
        val cover = footprint(page)
        val w = InkGrid.surfacePx(cover.w, res)
        val h = InkGrid.surfacePx(cover.h, res)
        if (token?.isCancelled == true) return null
        val surface = surfaceFactory.create(w, h, 1.0)
        if (token?.isCancelled == true) {
            surface.recycle()
            return null
        }
        surface.fill(TRANSPARENT)
        val r = surface.renderer()
        r.scale(res, res)
        r.translate(-cover.left, -cover.top)
        paintPageBackground?.invoke(page, r, res, cover, token, priority)
        if (token?.isCancelled == true) {
            surface.recycle()
            return null
        }
        return CacheEntry(surface, res, cover)
    }

    /** Markup edits made so far; each background layer and sharp frame records the last one it holds. */
    private var markupSeq = 0

    private class Unbaked(val seq: Int, val markup: TextMarkup)

    /** Markups an edit put on a page that a layer on screen may not hold yet, by page. Main thread only. */
    private val unbaked = HashMap<Page, MutableList<Unbaked>>()

    /** Pages whose background is being painted afresh for a markup edit, and those edited again meanwhile. */
    private val rebaking = HashSet<Page>()
    private val rebakeAgain = HashSet<Page>()

    /** A markup edit came in while a sharp render was under way, which may have read the page before it. */
    private var sharpAgain = false

    /**
     * [page]'s markups changed: its background layer is painted afresh on the cache thread and
     * swapped in once done, the old one shown meanwhile, and the sharp viewport likewise. Patching
     * just the region they cover would leave seams: PDFium draws a region's pixels visibly
     * differently from the same pixels of a whole page, around glyphs and images near its edges.
     * [added] are the markups the edit put on; [unbakedMarkups] hands them to the overlay until the
     * layers on screen hold them, so nothing blinks while the new layer renders.
     */
    fun rebakeBackground(page: Page, added: List<TextMarkup>) {
        val seq = ++markupSeq
        if (added.isNotEmpty()) unbaked.getOrPut(page) { ArrayList() }.addAll(added.map { Unbaked(seq, it) })
        // A whole-layer build of this page, already in flight, may have read the markups before the
        // edit. Cancel just that request: it is per-page, so other pages' PDF renders keep going,
        // and its token check keeps the stale result from publishing.
        pendingBg[page]?.token?.cancel()
        if (pendingSharp) sharpAgain = true else if (sharpFrame?.gen == sharpGen) requestSharpViewport()
        val entry = bgCaches[page] ?: return
        if (entry.usableFor(page, clampedRes(page))) scheduleRebake(page) // else the draw loop builds it anew
    }

    private fun scheduleRebake(page: Page) {
        if (!rebaking.add(page)) {
            rebakeAgain += page
            return
        }
        val res = clampedRes(page)
        val seq = markupSeq // the build reads the markups after this, so it holds every edit up to here
        val token = CancelToken()
        rebakeTokens[page] = token
        val work = {
            var fresh: CacheEntry? = null
            try {
                // A rebake is background repair: like prefetch it is bound to the band, but unlike
                // the page build it is not cancelled merely because a markup edit bumped the
                // generation — the edit is what it is rebuilding for.
                if (!token.isCancelled && inBand(page)) {
                    fresh = buildBackground(page, res, PdfPriority.BG_REPAIR, token)
                }
            } finally {
                postToMain {
                    if (rebakeTokens[page] === token) rebakeTokens.remove(page)
                    rebaking.remove(page)
                    if (!token.isCancelled && fresh != null) {
                        val shown = bgCaches[page]
                        if (shown != null && shown.seq < seq &&
                            fresh.cover == footprint(page) &&
                            kotlin.math.abs(fresh.res - clampedRes(page)) < 1e-6
                        ) {
                            bgCaches[page] = fresh.also { it.seq = seq }
                        }
                    }
                    if (rebakeAgain.remove(page) && bgCaches[page] != null && inBand(page)) scheduleRebake(page)
                    onCacheReady?.invoke()
                }
            }
        }
        try {
            runBackground(work)
        } catch (t: Throwable) {
            if (rebakeTokens[page] === token) rebakeTokens.remove(page)
            rebaking.remove(page)
            throw t
        }
    }

    /** [page]'s markups the layers on screen don't hold yet, for the overlay to draw meanwhile. */
    fun unbakedMarkups(page: Page): List<TextMarkup> {
        val list = unbaked[page] ?: return emptyList()
        var held = bgCaches[page]?.takeIf { it.cover == footprint(page) }?.seq ?: 0
        val frame = sharpFrame
        if (frame != null && frame.gen == sharpGen && isPastResolutionCap()) held = min(held, frame.seq)
        val now = page.markups
        list.removeAll { u -> u.seq <= held || now.none { it === u.markup } }
        if (list.isEmpty()) unbaked.remove(page)
        return list.map { it.markup }
    }

    /** Append a single just-committed stroke into an existing cache (cheap), else rebuild. */
    fun appendToCache(page: Page, item: CanvasItem) {
        if (item.isHighlighterInk()) return // composited live over the page, never cached
        if (isUnderText(page, item)) {
            // An under-text fill cannot be appended on top of the baked flow text: doing so would
            // put it above the text until a rebuild. Retain it, drop the stale cache/sharp layer,
            // and let the pending under-text layer hold it until a correctly ordered build lands.
            holdCommitted(page, item)
            invalidatePage(page, keepSharp = false)
            return
        }
        val sharpPatched = appendToSharpInk(page, item) // keep the sharp viewport crisp without a full re-render
        if (pendingSharp) pendingSharpEdits.add(page to item.paintBounds().outset(SHARP_EDIT_PAD))
        val res = clampedRes(page)
        val existing = caches[page]
        val buildInFlight = page in pendingInk

        // A build in flight will publish a snapshot taken before this item. Do not paint the old
        // cache here (that would double-draw while the overlay holds the item); record the region
        // for the build's publish to replay instead.
        if (buildInFlight && existing != null && !existing.empty) {
            holdCommitted(page, item)
            notePendingRepair(page, item.paintBounds().outset(SHARP_EDIT_PAD))
            return
        }

        if (existing != null && !existing.empty && existing.usableFor(page, res)) {
            val cover = existing.cover
            val r = existing.surface.renderer()
            r.scale(res, res)
            r.translate(-cover.left, -cover.top)
            paintItem(item, r)
            existing.cover(item)
            releaseCoveredPending(page, existing)
            return
        }

        // No usable cache to patch. Retain the finished item until a cache (or the current sharp
        // layer, which `pendingCommitted` checks) proves it has the pixels. The hold is skipped for
        // drawing while a valid sharp layer covers it, so the antialiased edge is never doubled.
        holdCommitted(page, item)
        invalidatePage(page, keepSharp = sharpPatched)
    }

    /**
     * Repair just [dirtyRect] (page-local content space) of [page]'s ink layer in
     * place, instead of rebuilding the whole page — used after the eraser removes
     * strokes from a small area. Clears the region and repaints only the surviving
     * items overlapping it, so the cost scales with the dirty area, not the page. The
     * separate background layer is untouched, so this works for PDF pages too.
     *
     * Returns false when there is no live cache to repair; the caller should then
     * [invalidatePage] for a full rebuild.
     */
    fun repairRegion(page: Page, dirtyRect: Rect): Boolean {
        val sharpPatched = repairSharpInk(page, dirtyRect) // erase from the sharp ink layer in place, no re-render
        if (pendingSharp) pendingSharpEdits.add(page to dirtyRect)
        val entry = caches[page]
        if (entry == null) {
            // No cache to patch. Retain the survivors through the overlay while the draw loop
            // rebuilds the page. A current sharp layer suppresses the overlay draw until the
            // cache proves it has the item.
            holdItemsIntersecting(page, dirtyRect)
            return false
        }
        if (entry.empty) {
            // The sentinel owns no pixels, so it can never be repaired in place. Drop it and let the
            // next draw rebuild from the page's current items; a redo that reintroduced ink would
            // otherwise stay invisible until some unrelated invalidation.
            holdItemsIntersecting(page, dirtyRect)
            invalidatePage(page, keepSharp = sharpPatched)
            return false
        }
        if (page in pendingInk) {
            // The build's snapshot can predate this repair. Replay the region onto the published
            // cache instead of patching a surface that is about to be replaced. A current sharp
            // layer suppresses the overlay draw until the cache proves it has the item.
            holdItemsIntersecting(page, dirtyRect)
            notePendingRepair(page, dirtyRect)
            return true
        }
        repaintCached(entry, page, dirtyRect)
        releaseCoveredPending(page, entry)
        return true
    }

    /** Clear [rect] (page-local) of [entry]'s ink and paint [page]'s items there again. */
    private fun repaintCached(entry: CacheEntry, page: Page, rect: Rect) {
        if (entry.empty) return // never obtain a renderer for the shared 1x1 sentinel
        val cover = entry.cover
        val r = entry.surface.renderer()
        r.save()
        r.scale(entry.res, entry.res)
        r.translate(-cover.left, -cover.top)
        r.clipRect(rect)
        r.clear()
        paintInk(page, r, rect)
        r.restore()

        // The region was cleared and repainted from the model. Update the coverage proof to the
        // exact items that now have pixels here, so a retained item can be released only when the
        // cache really contains it.
        entry.cachedItems.removeAll { it.paintBounds().intersects(rect) }
        val n = PageLayers.underText(page.items)
        if (!flowLifted) {
            for (i in 0 until n) {
                val item = page.items[i]
                if (!isLiftedItem(item) && item.paintBounds().intersects(rect)) entry.cover(item)
            }
        }
        for (i in n until page.items.size) {
            val item = page.items[i]
            if (!isLiftedItem(item) && !item.isHighlighterInk() && item.paintBounds().intersects(rect)) {
                entry.cover(item)
            }
        }
    }

    /** Repaint [page]'s cached ink where it meets [region]: the fills under its typed text, the text, then the rest. */
    private fun paintInk(page: Page, r: Renderer, region: Rect) {
        val n = PageLayers.underText(page.items)
        val f = fade
        if (!flowLifted) {
            InkFade.paint(page.items.subList(0, n), r, f, { !isLiftedItem(it) && it.paintBounds().intersects(region) }) { it.paint(r) }
            paintFlow?.invoke(page, r, region)
        }
        InkFade.paint(page.items.subList(n, page.items.size), r, f, {
            !isLiftedItem(it) && !it.isHighlighterInk() && it.paintBounds().intersects(region)
        }) { it.paint(r) }
    }

    /**
     * Paint the fills under [page]'s typed text that its ink cache leaves out, beneath the cache: all
     * of them while the flow is lifted (lifted ones go through [paintLiftedUnderText] instead).
     */
    fun paintUnderText(page: Page, r: Renderer, region: Rect) {
        if (!flowLifted) return
        val n = PageLayers.underText(page.items)
        InkFade.paint(page.items.subList(0, n), r, fade, { !isLiftedItem(it) && it.paintBounds().intersects(region) }) { it.paint(r) }
    }

    /** True when [item] is one of the fills under [page]'s typed text. */
    fun isUnderText(page: Page, item: CanvasItem): Boolean {
        val n = PageLayers.underText(page.items)
        for (i in 0 until n) if (page.items[i] === item) return true
        return false
    }

    /**
     * Paints [page]'s lifted (selected) fills that sit under its typed text, so a selected fill stays
     * under the ink it is filled in. Called at the page's display origin, before its page transform.
     */
    var paintLiftedUnderText: ((page: Page, r: Renderer) -> Unit)? = null

    fun invalidatePage(page: Page) {
        invalidatePage(page, keepSharp = false)
    }

    /**
     * Drop only the page's ink cache. When [keepSharp] is true, a sharp frame that was just patched
     * for this page is still valid: keep it and its generation, so a commit does not fall back to a
     * soft page cache until a new sharp render actually lands. Otherwise the existing safe
     * invalidation (including the sharp frame) is unchanged.
     */
    private fun invalidatePage(page: Page, keepSharp: Boolean) {
        caches.remove(page)
        staleInk.remove(page)
        repairedMeanwhile.remove(page)
        if (roomView?.page === page && roomView?.live == false) roomView = null
        // Ink-only: the PDF/template background of this and every other page is still valid, so no
        // background request is cancelled. The ink generation skips its own queued builds.
        if (!keepSharp) {
            clearSharpViewport()
            sharpGen++
        }
        cacheGen++
    }

    /**
     * Page-style invalidation. The paper colour is filled **live** each frame in [CanvasView] (not
     * baked into [caches]/[bgCaches]), so a colour-only change just needs the sharp viewport — which
     * *does* bake the paper — to re-render: bump [sharpGen]. A ruling, by contrast, lives in the
     * background cache, so a pattern/spacing/pattern-colour change must drop that page's background
     * and let the draw loop rebuild via [backgroundForOrSchedule]. These do **not** early-return on a
     * missing cache, so a plain page that *gains* a ruling rebuilds correctly; one that loses it stops
     * drawing a background (see [hasPageBackground]).
     */
    fun invalidatePaper() {
        sharpGen++
        clearSharpViewport()
    }

    fun invalidateBackground(page: Page) {
        bgCaches.remove(page)
        // Per-page invalidation: cancel only this page's whole-layer build and rebake. Their token
        // checks keep either from publishing after this point; other pages are unaffected.
        pendingBg[page]?.token?.cancel()
        rebakeTokens[page]?.cancel()
        sharpGen++
        clearSharpViewport()
    }

    fun invalidateAllBackgrounds() {
        bgCaches.clear()
        bgGen++
        cancelBackgroundRenders()
        sharpGen++
        clearSharpViewport()
    }

    /**
     * Page footprints changed (a margin edit). The surfaces are kept rather than cleared, but they
     * are not drawn while they are the wrong size (see [cacheForOrSchedule]) — the page shows bare
     * paper until its rebuild lands. Keeping them means a slider dragged back to a size already
     * rasterized shows that page again at once, with nothing to rebuild. The size mismatch itself is
     * what schedules the rebuild (see [usableFor]).
     */
    fun invalidatePageGeometry() {
        bgGen++
        cancelBackgroundRenders()
        repairedMeanwhile.clear()
        cacheGen++
        sharpGen++
        clearSharpViewport()
    }

    fun invalidateAllCaches() {
        roomView = null
        caches.clear()
        staleInk.clear()
        bgCaches.clear()
        unbaked.clear()
        hlCaches.clear()
        wetInk.clear()
        repairedMeanwhile.clear()
        // Same-document invalidation (theme/font/flow) must keep retained commits. A real
        // document replacement calls clearPendingCommits() explicitly. A page temporarily removed
        // from the document model keeps its pending reference so a re-add can still render it.
        bgGen++
        cancelBackgroundRenders()
        clearSharpViewport()
        bandKeep = null
        cacheGen++
        sharpGen++
    }

    /**
     * The settled part of the stroke under the pen, baked into a raster once and blitted after
     * (see [WetInkCache]). Held here because the surface factory and the render resolution are, and
     * because one buffer serves every stroke the note ever draws rather than one per stroke.
     */
    private val wetInk = WetInkCache(surfaceFactory)

    /**
     * Paint the live stroke, through the wet cache when it will take it. Called inside the page's
     * own transform, so everything the cache does is in page space, exactly like the page caches.
     *
     * The surface is capped at twice the viewport's pixels: a stroke sweeping a deeply zoomed page
     * could ask for a buffer many times the screen it is drawn on, and past that cap redrawing the
     * ribbon is the cheaper of the two.
     *
     * [pageIndex] is the page the stroke lives on, so an upright view can anchor the wet surface to
     * the same device pixel grid as the sharp viewport. A filtered blit of a page-space surface is
     * soft even at 1:1; on the grid it is an exact copy, so deep zoom and the pen-up handover show
     * the same edge. Rotated views keep the old path: their page axes are not the device axes.
     */
    fun paintLiveStroke(r: Renderer, stroke: Stroke, pageIndex: Int = -1) {
        val res = (zoom * renderScale).coerceAtLeast(0.01)
        val cap = 2L * max(viewportW, 1) * max(viewportH, 1)
        // Below the cap, match the settled page cache's snapped grid; past it, match the sharp
        // viewport's device grid. Either way a surface pixel is a device pixel, so the live stroke
        // and whatever replaces it at pen-up use the same raster grid.
        val grid = if (rotationDeg == 0 && abs(res - zoom) < 1e-9) liveInkGrid(pageIndex) else null
        val used = wetInk.paint(
            r, stroke, res, cap,
            grid?.x ?: Double.NaN, grid?.y ?: Double.NaN,
            grid?.shiftX ?: 0.0, grid?.shiftY ?: 0.0,
        )
        debugLastLiveWet = used
        if (!used) stroke.paint(r)
    }

    /** A page-space grid point for the live wet surface, plus the device shift to apply to its blit. */
    internal class LiveInkGrid(val x: Double, val y: Double, val shiftX: Double, val shiftY: Double)

    /**
     * The page-space point and device shift that put a wet surface on the same pixel grid as the
     * layer that will replace it. Below the cache cap that is the snapped page cache; past it the
     * sharp viewport, which is drawn at device pixels from the view's origin. Upright views only.
     */
    internal fun liveInkGrid(pageIndex: Int): LiveInkGrid? {
        if (rotationDeg != 0 || zoom <= 0.0 || !zoom.isFinite()) return null
        val page = document.pages.getOrNull(pageIndex) ?: return null
        val rect = pageRects.getOrNull(pageIndex) ?: return null
        val insets = insets(page)
        val origin = origin()
        if (!isPastResolutionCap()) {
            // The page cache starts at the footprint's top-left, so its page-space grid origin is
            // -insets. Snap the footprint's device position, then shift the blit onto that pixel.
            val ax = origin.x + zoom * rect.left
            val ay = origin.y + zoom * rect.top
            return LiveInkGrid(-insets.left, -insets.top, InkGrid.snap(ax) - ax, InkGrid.snap(ay) - ay)
        }
        return LiveInkGrid(
            -(origin.x / zoom + rect.left + insets.left),
            -(origin.y / zoom + rect.top + insets.top),
            0.0,
            0.0,
        )
    }

    /**
     * Rebuild every live page ink cache **off-thread**: the undo/redo path for a command that can't
     * say what it touched ([com.xnotes.core.history.Command.touched] returned null), so there are no
     * regions to repair and the whole page has to be re-rendered. Doing that inline is what timed
     * out input — a full page of ink is the same work [renderInk] does on the cache thread, times
     * every cached page, on the thread the tap arrived on.
     *
     * So it schedules instead: the current surface stays in [caches] and keeps being blitted until
     * the rebuild lands, so the page shows its pre-edit content for a frame or two rather than
     * blanking (the flicker [invalidateAllCaches] caused). [staleInk] is what stops [usableFor]
     * handing that surface back as current — an edit changes neither the cover nor the resolution,
     * so nothing else would notice.
     *
     * Bumps [cacheGen] so a build scheduled before the edit is discarded on publish rather than
     * overwriting the page with its pre-edit snapshot, and [sharpGen] because the sharp viewport can
     * only be patched by region ([repairSharpInk]) and there are none: it drops to the soft cache
     * underneath and re-renders once the view settles. The (PDF/template) background layer is left
     * untouched — undo/redo never edits it, so it must not flash either.
     */
    fun refreshAllInk() {
        refreshInk(caches.keys.toList())
    }

    /** [refreshAllInk] for just [pages]: rebuilt off-thread, their old surfaces blitted meanwhile. */
    fun refreshInk(pages: Collection<Page>) {
        cacheGen++
        sharpGen++
        repairedMeanwhile.clear()
        clearSharpViewport() // this pass cannot patch the sharp layer, and its generation just moved
        for (page in pages) {
            if (page !in caches) continue
            staleInk.add(page)
            scheduleInk(page, clampedRes(page), prefetch = false)
        }
    }

    /**
     * [refreshInk] for a change spread over [regions] (page-local) too wide to repaint inline, as
     * playback's fade coming or going: the sharp viewport is patched there in place, not dropped,
     * so a deep zoom stays crisp while the pages rebuild.
     */
    fun refreshInkRegions(regions: Map<Page, Rect>) {
        if (regions.isEmpty()) return
        cacheGen++
        for ((page, rect) in regions) {
            val padded = rect.outset(SHARP_EDIT_PAD)
            repairSharpInk(page, padded)
            if (pendingSharp) pendingSharpEdits.add(page to padded)
            if (page !in caches) continue
            staleInk.add(page)
            scheduleInk(page, clampedRes(page), prefetch = false)
        }
    }

    /**
     * The in-place undo/redo repair, confined to the regions the
     * undone command actually disturbed (see [com.xnotes.core.history.Command.touched]) — surfaces
     * kept, background layer untouched, sharp viewport patched, minus the full-page re-rasterization
     * of every cached page that made a single undo tap cost the whole visible band. Rects are unioned
     * per page, so each page is repainted at most once — and the sharp viewport is patched rather
     * than dropped, which is what keeps a deep zoom crisp across an undo. A page with no live cache
     * has nothing to repair and falls out of [repairRegion] on its own, having still patched the
     * sharp layer. The unbounded fallback is [refreshAllInk].
     */
    fun repairInkRegions(regions: List<Pair<Page, Rect>>) {
        if (regions.isNotEmpty()) {
            val byPage = LinkedHashMap<Page, Rect>()
            for ((page, rect) in regions) {
                byPage[page] = byPage[page]?.union(rect) ?: rect
            }
            for ((page, rect) in byPage) repairRegion(page, rect.outset(SHARP_EDIT_PAD))
        }
        // The generation bump discards any build that was in flight; the replacement build reads
        // the model, so replay records made against the discarded snapshot must not leak into it.
        repairedMeanwhile.clear()
        cacheGen++
    }

    /**
     * Invalidate caches after a *zoom* without dropping the surfaces. The old-resolution
     * bitmaps stay in the maps, so [cacheForOrSchedule]/[backgroundForOrSchedule] keep
     * blitting them (scaled) for the new zoom until the sharp rebuild lands — avoiding the
     * one-frame empty-canvas flash that clearing would cause when a pinch ends. A page whose
     * clamped resolution is unchanged (already at the [maxCachePx] cap) matches on res and
     * is returned as-is, so it is neither flashed nor needlessly rebuilt.
     *
     * Bumping [cacheGen] discards any in-flight build captured at the previous generation, so
     * a stale-resolution surface can't be published over the maps after the zoom changed. Use
     * [invalidateAllCaches] instead when page *content* changed — that must rebuild even at the
     * same resolution.
     */
    fun invalidateCachesForZoom() {
        cacheGen++
        bgGen++
        repairedMeanwhile.clear()
        cancelBackgroundRenders()
        clearSharpViewport()
    }

    /** Cancel every queued or running background/rebake PDF request. Main thread only. */
    private fun cancelBackgroundRenders() {
        for (request in pendingBg.values) request.token.cancel()
        for (token in rebakeTokens.values) token.cancel()
    }

    /** Cancel the sharp viewport render in flight, if any; its cleanup still resets [pendingSharp]. */
    private fun cancelSharpRender() {
        sharpRequest?.token?.cancel()
    }

    /**
     * Adopt [keep] as the current cache band. A page outside it may still have a queued build: its
     * request is cancelled so the build skips before allocating or calling PDFium. A sharp render
     * covers the visible viewport, so a band change (the view moved) cancels it too.
     */
    private fun applyBandKeep(keep: Set<Page>) {
        val changed = bandKeep != keep
        bandKeep = keep
        if (!changed) return
        for ((page, request) in pendingBg) if (page !in keep) request.token.cancel()
        for ((page, token) in rebakeTokens) if (page !in keep) token.cancel()
        cancelSharpRender()
    }

    /**
     * Re-derive the cache band before the draw loop schedules any page. Called at the start of a
     * frame so a jump to a distant page is in [bandKeep] when its build starts, and so pages the
     * view has left have their in-flight PDF renders cancelled immediately. Pruning is still
     * [prefetchAndPrune]'s job.
     */
    fun updateCacheBand() {
        applyBandKeep(cacheBand().keep)
    }

    fun dropCachesExcept(visible: Set<Page>) {
        caches.keys.retainAll(visible)
        staleInk.retainAll(visible)
        // Do not drop retained commits for off-band pages: the cache may be gone, and the
        // reference-only pending record is the only visible copy until the page is rebuilt.
        bgCaches.keys.retainAll(visible)
        if (hlCaches.isNotEmpty()) {
            val keep = HashSet<Stroke>()
            for (p in visible) for (it in p.items) if (it is Stroke && it.tool == Tool.HIGHLIGHTER) keep.add(it)
            hlCaches.keys.retainAll(keep)
        }
        releaseGeometryExcept(visible)
    }

    /**
     * A pointer has landed on the canvas. Speculative PDF work must yield: an in-flight
     * [PdfPriority.WARM] request is cancelled (queued work leaves the queue; a running native render
     * stops at PDFium's next pause check), and [prefetchAndPrune] stops adding new speculative work.
     * Visible-page, sharp and interactive requests are untouched. Idempotent; main thread only.
     */
    fun beginInput() {
        if (inputActive) return
        inputActive = true
        for (request in pendingBg.values) if (request.priority == PdfPriority.WARM) request.token.cancel()
    }

    /** The last pointer has lifted (or the gesture was cancelled); the next frame resumes prefetch. */
    fun endInput() {
        inputActive = false
    }

    /**
     * Release memory held by rendered page caches under Android memory pressure, keeping only the
     * pages actually on screen. Off-screen PDF/ink layers, highlighter ribbons, ribbon geometry and
     * the sharp viewport are dropped for GC (never recycled: a hardware Canvas may still reference a
     * drawn frame). Their pending requests are cancelled and the band shrinks to the visible pages so
     * a result that lands after this cannot repopulate the dropped caches. The next frame after
     * pressure passes rebuilds normally; the visible page is never evicted. Main thread only.
     */
    fun trimMemoryCaches() {
        val keep = HashSet<Page>()
        fun addRange(range: IntRange) {
            for (i in range) document.pages.getOrNull(i)?.let { keep.add(it) }
        }
        val visible = visiblePageRange()
        if (visible != null) {
            addRange(visible)
        } else {
            // A null range is "unknown", not proof that nothing is on screen: the viewport can sit in
            // a page gap or be transiently unlaid-out. Keep the last valid band; relayout/full
            // invalidation clear it, so this can never retain a previous document's pages.
            keep.addAll(bandKeep ?: emptySet())
        }
        // The paginated flip draws the adjacent row even though only currentRow is "visible".
        linkedNeighbourRow()?.let { row -> rowRanges().getOrNull(row)?.let { addRange(it) } }
        applyBandKeep(keep)
        dropCachesExcept(keep)
        for ((page, request) in pendingBg) if (page !in keep) request.token.cancel()
        for ((page, token) in rebakeTokens) if (page !in keep) token.cancel()
        // A sharp frame is a second full-res viewport; drop it and any request for it.
        clearSharpViewport()
    }

    /** Pages to build ahead of the viewport ([prefetch], nearest first) and pages whose caches survive the frame ([keep]). */
    class CacheBand(val prefetch: List<Page>, val keep: Set<Page>)

    /**
     * Rows within a screenful of the viewport (at least the adjacent one; paginated, one row either side), kept one
     * row further. Never sized by the visible page count: that flips as page edges cross the viewport, and every
     * flip evicted the pages just prefetched.
     */
    fun cacheBand(): CacheBand {
        val pages = document.pages
        val rows = rowRanges()
        if (rows.isEmpty()) return CacheBand(emptyList(), emptySet())
        if (pageRects.size != pages.size) return CacheBand(emptyList(), pages.toHashSet()) // not laid out yet
        // Rows on screen are first..last (last = first - 1 when the view sits in a gap); lo..hi adds the prefetch.
        var first: Int
        var last: Int
        var lo: Int
        var hi: Int
        if (verticalScroll) {
            val v = visibleContentRect()
            fun top(r: Int) = rows[r].minOf { pageRects[it].top }
            fun bottom(r: Int) = rows[r].maxOf { pageRects[it].bottom }
            first = 0
            while (first < rows.size && bottom(first) < v.top) first++
            last = rows.lastIndex
            while (last >= 0 && top(last) > v.bottom) last--
            hi = last + 1
            while (hi < rows.lastIndex && top(hi + 1) <= v.bottom + v.h) hi++
            lo = first - 1
            while (lo > 0 && bottom(lo - 1) >= v.top - v.h) lo--
        } else {
            first = currentRow.coerceIn(0, rows.lastIndex)
            last = first
            lo = first - 1
            hi = first + 1
        }
        val prefetch = ArrayList<Page>()
        for (r in first..last) for (i in rows[r]) prefetch += pages[i]
        for (d in 1..max(hi - last, first - lo)) {
            for (r in intArrayOf(last + d, first - d)) {
                if (r in lo..hi && r in rows.indices) for (i in rows[r]) prefetch += pages[i]
            }
        }
        val keep = HashSet<Page>()
        for (r in max(lo - 1, 0)..min(hi + 1, rows.lastIndex)) for (i in rows[r]) keep += pages[i]
        return CacheBand(prefetch, keep)
    }

    /**
     * Runs after the visible pages are scheduled, so they build first; a pinch moving the zoom
     * keeps the band but prefetches nothing. Speculative work is queued at [PdfPriority.WARM] and
     * is not started once the executors already have a screenful or so backed up, so a fast fling
     * cannot pile up an unbounded amount of prefetch behind the page the user is looking at. It is
     * also suspended entirely while a pointer is down (see [beginInput]), so handwriting and
     * pan/pinch never compete with speculative rendering.
     */
    fun prefetchAndPrune() {
        val band = cacheBand()
        applyBandKeep(band.keep)
        if (!zoomingInProgress && !inputActive) {
            val canPrefetchBackground = backgroundQueueDepth() < PREFETCH_BG_QUEUE_LIMIT
            val canPrefetchInk = inkQueueDepth() < PREFETCH_INK_QUEUE_LIMIT
            for (page in band.prefetch) {
                if (canPrefetchBackground) backgroundForOrSchedule(page, PdfPriority.WARM)
                if (canPrefetchInk) cacheForOrSchedule(page, prefetch = true)
                prefetchMath?.invoke(page, zoom)
            }
        }
        dropCachesExcept(band.keep)
    }

    /**
     * The pages whose rect intersects the viewport, as a contiguous `first..last` index range
     * (pages stack vertically, so the visible set is always contiguous), or null when none is
     * visible. Used for the debug readout.
     */
    fun visiblePageRange(): IntRange? {
        val visible = visibleContentRect()
        val drawable = drawablePageRange()
        var first = -1
        var last = -1
        for (i in pageRects.indices) {
            if (i !in drawable) continue
            val pr = pageRects.getOrNull(i) ?: continue
            if (!pr.intersects(visible)) continue
            if (first < 0) first = i
            last = i
        }
        return if (first < 0) null else first..last
    }

    // --- sharp viewport ---

    /** True when the current zoom pushes a visible page past [maxCachePx] (its cache is clamped). */
    fun isPastResolutionCap(): Boolean {
        val target = zoom * renderScale
        val visible = visibleContentRect()
        for (i in pageRects.indices) {
            val pr = pageRects.getOrNull(i) ?: continue
            if (!pr.intersects(visible)) continue
            val page = document.pages[i]
            if (target * max(outerW(page), outerH(page)) > maxCachePx) return true
        }
        return false
    }

    /**
     * Ready sharp layers (background then ink) plus the affine transform to blit them at: each is
     * drawn into `Rect(dx, dy, base.width * scale, base.height * scale)`.
     */
    class SharpBlit(val base: RasterSurface, val ink: RasterSurface, val scale: Double, val dx: Double, val dy: Double)

    /**
     * The sharp viewport layers to blit, or null when there isn't a usable one. It stays usable
     * across a *pan or zoom* (same content): rendered for an earlier view, we re-fit it with a
     * scale + translate so the content lines up — the part still on screen stays sharp (crisper than
     * the soft cache even when scaled), and whatever falls outside it uses the soft cache underneath
     * until the settled re-render lands. Only a non-incremental content edit ([sharpGen] moved)
     * makes it unusable; writes and erases patch the ink layer directly ([appendToSharpInk] /
     * [repairSharpInk]) so they keep it valid.
     */
    /**
     * The one authority for whether [f] may be drawn and may suppress the pending overlay. This
     * includes the same page-flip, row, offset and resolution conditions [CanvasView] applies.
     */
    private fun sharpFrameIsDrawable(f: SharpFrame?): Boolean =
        f != null &&
            f.gen == sharpGen &&
            !pageFlipAnimating &&
            roomView == null &&
            isPastResolutionCap() &&
            (verticalScroll || (flipOffsetX == 0.0 && f.row == currentRow))

    fun sharpViewportBlit(): SharpBlit? {
        val f = sharpFrame ?: return null
        // A viewport raster holds complete pixels, including paper/background. Unlike the
        // per-page caches it cannot be re-used on a different paginated row: otherwise the
        // previous page is drawn across the new one until its fresh sharp frame finishes.
        if (!sharpFrameIsDrawable(f)) return null
        val scale = zoom / f.z
        val o = origin() // live origin, incl. overscroll lift, so the sharp page rides the pull too
        val o0 = originFor(f.sx, f.sy, f.z)
        // Surface pixel p maps to screen scale*p + (o - scale*o0).
        f.drawn = true // handed to a Canvas now; see releaseSharpFrame
        return SharpBlit(f.base, f.ink, scale, o.x - scale * o0.x, o.y - scale * o0.y)
    }

    /** Whether [sharpFrame] already covers the current view exactly (no pan or zoom since). */
    fun sharpFrameCoversView(): Boolean {
        val f = sharpFrame ?: return false
        if (!sharpFrameIsDrawable(f)) return false
        if (f.z != zoom) return false
        val o = origin()
        val o0 = originFor(f.sx, f.sy, f.z)
        return o.x == o0.x && o.y == o0.y
    }

    /** Drop the sharp viewport surface (e.g. once the zoom falls back below the cap). */
    fun clearSharpViewport() {
        cancelSharpRender()
        dropSharpFrame()
    }

    /**
     * Render the current viewport — paper + background + ink for the visible pages — at full zoom
     * resolution into one viewport-sized surface, off the UI thread, tagged with the exact view it
     * was rendered for. Used past the resolution cap so a deep zoom stays razor-sharp without
     * caching whole pages; the result is reused only while the view is unchanged (see
     * [sharpSurfaceForView]) and re-rendered when the user pans/zooms to a new area.
     */
    fun requestSharpViewport() {
        if (zoomingInProgress || pageFlipAnimating || (!verticalScroll && flipOffsetX != 0.0) ||
            viewportW <= 0 || viewportH <= 0) return
        if (!isPastResolutionCap()) return
        val gen = sharpGen
        val row = currentRow
        val sx = scrollX
        val sy = scrollY
        val z = zoom
        // A newer view supersedes the render in flight: stop it and let its cleanup start the
        // request for where the view is now. Same for a markup edit, which sets [sharpAgain].
        if (pendingSharp) {
            val current = sharpRequest
            if (current != null && (current.gen != gen || current.row != row ||
                    current.sx != sx || current.sy != sy || current.z != z)
            ) {
                current.token.cancel()
                sharpAgain = true
            }
            return
        }
        val vw = viewportW
        val vh = viewportH
        val res = z * renderScale
        val o = originFor(sx, sy, z)
        val visible = visibleFor(sx, sy, z)
        val bg = palette.bg
        // Snapshot the visible pages and their items on the UI thread.
        val drawable = drawablePageRange()
        val draws = ArrayList<SharpPageSnap>()
        for (i in document.pages.indices) {
            if (i !in drawable) continue
            val pr = pageRects.getOrNull(i) ?: continue
            if (!pr.intersects(visible)) continue
            val page = document.pages[i]
            // The visible slice in page-local display coords, mapped to page space for the painters.
            val displayRegion = Rect.fromPoints(
                Pt(max(pr.left, visible.left) - pr.left, max(pr.top, visible.top) - pr.top),
                Pt(min(pr.right, visible.right) - pr.left, min(pr.bottom, visible.bottom) - pr.top),
            )
            draws.add(SharpPageSnap(page, pr, cacheItems(page), displayRectToPage(page, displayRegion), i))
        }
        if (draws.isEmpty()) return
        val request = SharpRequest(CancelToken(), gen, row, sx, sy, z)
        sharpRequest = request
        pendingSharp = true
        pendingSharpEdits.clear()
        val seq = markupSeq
        val withFlow = !flowLifted // snapshot; a session toggle bumps sharpGen and discards this
        val work = {
            var base: RasterSurface? = null
            var ink: RasterSurface? = null
            try {
                if (!request.token.isCancelled && gen == sharpGen) {
                    base = surfaceFactory.create(vw, vh, 1.0).also { it.fill(bg) }
                    ink = surfaceFactory.create(vw, vh, 1.0).also { it.fill(TRANSPARENT) }
                    renderSharpFrame(base, ink, o, z, res, draws, withFlow, PdfPriority.SHARP, request.token)
                }
            } finally {
                postToMain {
                    val mine = sharpRequest === request
                    if (mine) {
                        sharpRequest = null
                        pendingSharp = false
                    }
                    val b = base
                    val i = ink
                    var published = false
                    if (b != null && i != null && mine && !request.token.isCancelled &&
                        gen == sharpGen && row == currentRow && !pageFlipAnimating &&
                        sx == scrollX && sy == scrollY && z == zoom
                    ) {
                        // Retire the old frame first: a never-drawn one is recycled there, a drawn
                        // one is only dropped for GC because the Canvas may still hold it.
                        dropSharpFrame()
                        sharpFrame = SharpFrame(b, i, sx, sy, z, gen, row, seq).also { frame ->
                            for (d in draws) {
                                frame.coverAll(d.items.under)
                                frame.coverAll(d.items.over)
                            }
                        }
                        val down = debugPenDownNs
                        if (down > 0L) {
                            debugInkSharpMs = (System.nanoTime() - down) / 1_000_000L
                            debugPenDownNs = 0L
                        }
                        published = true
                        // Replay edits committed during the build; the item snapshot predates them.
                        for ((p, rect) in pendingSharpEdits) repairSharpInk(p, rect)
                        onCacheReady?.invoke()
                    }
                    // A cancelled, stale, partial or failed frame owns nothing on screen: release
                    // every surface that was allocated. Only the published frame is kept above.
                    if (!published) {
                        b?.recycle()
                        i?.recycle()
                    }
                    pendingSharpEdits.clear()
                    if (sharpAgain) {
                        sharpAgain = false
                        requestSharpViewport()
                    }
                }
            }
        }
        try {
            runBackground(work)
        } catch (t: Throwable) {
            if (sharpRequest === request) {
                sharpRequest = null
                pendingSharp = false
            }
            throw t
        }
    }

    /** Paint the [base] (paper/background/labels) and [ink] (flow + strokes) sharp layers. */
    private fun renderSharpFrame(
        base: RasterSurface,
        ink: RasterSurface,
        o: Pt,
        z: Double,
        res: Double,
        draws: List<SharpPageSnap>,
        withFlow: Boolean = !flowLifted,
        priority: PdfPriority = PdfPriority.SHARP,
        token: CancelToken? = null,
    ) {
        val rb = base.renderer()
        rb.translate(o.x, o.y)
        rb.scale(z, z)
        val ri = ink.renderer()
        ri.translate(o.x, o.y)
        ri.scale(z, z)
        for (d in draws) {
            if (token?.isCancelled == true) return
            rb.fillRect(d.pr, paperColor(d.page))
            rb.save()
            rb.clipRect(d.pr)
            rb.translate(d.pr.left, d.pr.top)
            applyPageTransform(rb, d.page)
            if (paintPageBackground != null && d.region.w > 0.0 && d.region.h > 0.0) {
                paintPageBackground?.invoke(d.page, rb, res, d.region, token, priority)
            }
            rb.restore()
            ri.save()
            ri.clipRect(d.pr)
            ri.translate(d.pr.left, d.pr.top)
            applyPageTransform(ri, d.page)
            val f = fade
            InkFade.paint(d.items.under, ri, f) { it.paint(ri) }
            if (withFlow && d.region.w > 0.0 && d.region.h > 0.0) {
                paintFlow?.invoke(d.page, ri, d.region)
            }
            InkFade.paint(d.items.over, ri, f) { it.paint(ri) }
            ri.restore()
        }
    }

    /** Paint a just-committed stroke into the live sharp ink layer so it stays crisp (no re-render). */
    private fun appendToSharpInk(page: Page, item: CanvasItem): Boolean {
        if (isUnderText(page, item)) return false
        val f = sharpFrame?.takeIf(::sharpFrameIsDrawable) ?: return false
        val idx = document.pages.indexOf(page)
        val pr = pageRects.getOrNull(idx) ?: return false
        val o0 = originFor(f.sx, f.sy, f.z)
        val r = f.ink.renderer()
        r.save()
        r.translate(o0.x, o0.y)
        r.scale(f.z, f.z)
        r.clipRect(pr)
        r.translate(pr.left, pr.top)
        applyPageTransform(r, page)
        paintItem(item, r)
        r.restore()
        f.cover(item)
        return true
    }

    /** Repair an erased region of the live sharp ink layer in place (background layer untouched). */
    private fun repairSharpInk(page: Page, dirtyRect: Rect): Boolean {
        val f = sharpFrame?.takeIf(::sharpFrameIsDrawable) ?: return false
        val idx = document.pages.indexOf(page)
        val pr = pageRects.getOrNull(idx) ?: return false
        val o0 = originFor(f.sx, f.sy, f.z)
        val r = f.ink.renderer()
        r.save()
        r.translate(o0.x, o0.y)
        r.scale(f.z, f.z)
        r.clipRect(pr)
        r.translate(pr.left, pr.top)
        applyPageTransform(r, page)
        r.clipRect(dirtyRect)
        r.clear()
        paintInk(page, r, dirtyRect)
        r.restore()
        f.cachedItems.removeAll { it.paintBounds().intersects(dirtyRect) }
        val n = PageLayers.underText(page.items)
        if (!flowLifted) {
            for (idx in 0 until n) {
                val item = page.items[idx]
                if (!isLiftedItem(item) && item.paintBounds().intersects(dirtyRect)) f.cover(item)
            }
        }
        for (idx in n until page.items.size) {
            val item = page.items[idx]
            if (!isLiftedItem(item) && !item.isHighlighterInk() && item.paintBounds().intersects(dirtyRect)) {
                f.cover(item)
            }
        }
        return true
    }

    internal fun originFor(sx: Double, sy: Double, z: Double): Pt {
        val cw = contentW * z
        val ch = contentH * z
        val ox = if (!verticalScroll || cw >= clearW) -sx else insetLeft + (clearW - cw) / 2.0
        val oy = if (!verticalScroll || ch >= clearH) -sy else insetTop + (clearH - ch) / 2.0
        return Pt(ox, oy)
    }

    private fun visibleFor(sx: Double, sy: Double, z: Double): Rect {
        val o = originFor(sx, sy, z)
        return Rect.fromPoints(
            Pt(-o.x / z, -o.y / z),
            Pt((viewportW - o.x) / z, (viewportH - o.y) / z),
        )
    }

    // --- ink-path instrumentation (debug HUD only; never read by drawing) ---

    /** Which ink path the last frame showed: page cache, wet cache, live pad or sharp viewport. */
    var debugInkPath: String = "-"

    /** Cache resolution, zoom and blit fractional offset/scale for the current page. */
    var debugInkBlit: String = "-"

    /** Whether the visible page's cache is clamped by [maxCachePx]. */
    var debugInkCap: Boolean = false

    /** Time from pen-down to the first sharp frame landing, or -1. */
    var debugInkSharpMs: Long = -1L

    /** MSAA samples granted to the live path, or -1 when the paged front buffer is in use. */
    var debugInkMsaa: Int = -1

    /** A one-line warning for the HUD when a live path is not pixel-exact or lacks MSAA. */
    var debugInkWarn: String = ""

    /** Set by the interaction layer at pen-down; used only to time the sharp frame. */
    var debugPenDownNs: Long = 0L

    /** Whether the last [paintLiveStroke] used the wet cache (rather than a whole redraw). */
    var debugLastLiveWet: Boolean = false

    /** A read-only count of the live page caches and their bitmap bytes, for the debug overlay. */
    class CacheSnapshot(
        val visiblePages: Int,
        val inkPages: Int,
        val bgPages: Int,
        val bytes: Long,
    )

    fun cacheSnapshot(): CacheSnapshot {
        var bytes = 0L
        for (e in caches.values) if (!e.empty) bytes += e.surface.width.toLong() * e.surface.height * 4L
        for (e in bgCaches.values) bytes += e.surface.width.toLong() * e.surface.height * 4L
        for (e in hlCaches.values) bytes += e.surface.width.toLong() * e.surface.height * 4L
        val visible = visiblePageRange()?.let { it.last - it.first + 1 } ?: 0
        return CacheSnapshot(visible, caches.size, bgCaches.size, bytes)
    }

    /** Last note-open timings (ms), for the debug overlay; -1 until the first open. [lastOpenReadMs]
     *  is the off-thread file read alone; [lastOpenTotalMs] is the whole open the 160ms spinner sees. */
    var lastOpenReadMs = -1L
    var lastOpenTotalMs = -1L

    /** [lastOpenReadMs] broken into its phases: decompressing the manifest, turning that text into
     *  the model, streaming the images and PDF out, and re-simplifying ink from an old writer. */
    var lastOpenInflateMs = -1L
    var lastOpenParseMs = -1L
    var lastOpenAssetsMs = -1L
    var lastOpenCompactMs = -1L

    /** Whether the open compacted legacy ink (pre-writer-43 file), for the debug overlay. */
    var lastOpenCompacted = false

    /** The opened file's on-disk size at open time (static) and the size of the most recent
     *  save/autosave (live); -1 until a file-backed note is open. For the debug overlay. */
    var openFileBytes = -1L
    var lastSaveBytes = -1L

    /** Last note-save timings (ms), for the debug overlay; -1 until the first save.
     *  [lastSaveTotalMs] is the whole save the editor runs, from snapshot to bookkeeping done;
     *  the other three are its phases: the model deep copy, the encode+deflate into the temp
     *  file, and the temp-to-SAF byte copy. Set by the editor's note-save paths only. */
    var lastSaveTotalMs = -1L
    var lastSaveSnapshotMs = -1L
    var lastSaveEncodeMs = -1L
    var lastSaveCopyMs = -1L

    /** [lastSaveEncodeMs] split in two: the deflated manifest against the stored assets (images and
     *  the embedded PDF) streamed in behind it, which a PDF-backed note re-copies on every save. */
    var lastSaveManifestMs = -1L
    var lastSaveAssetsMs = -1L

    /** Of [lastSaveManifestMs], the part spent compressing rather than generating the JSON, and the
     *  uncompressed size that went into the deflater. */
    var lastSaveDeflateMs = -1L
    var lastSaveManifestBytes = -1L

    /** Autosave status for the debug overlay, set by the editor: "idle", "pending", "in progress",
     *  "done" or "failed". */
    var autosaveStatus = "idle"

    /**
     * The pixel dimensions the current page's cache *would* be built at for the current
     * zoom (i.e. [clampedRes] applied). Tracks live while zooming — unlike the actual
     * cached surface, which is blitted stale-scaled during a pinch and only rebuilt when
     * the gesture ends. Used by the debug overlay's `res` line; returns 0×0 with no pages.
     */
    fun targetRasterSize(): Pair<Int, Int> {
        val pages = document.pages
        if (pages.isEmpty()) return 0 to 0
        val page = pages[currentPageIndex()]
        val res = clampedRes(page)
        val w = ceil(outerW(page) * res).toInt().coerceAtLeast(1)
        val h = ceil(outerH(page) * res).toInt().coerceAtLeast(1)
        return w to h
    }

    companion object {
        const val MARGIN = 48.0
        const val MIN_ZOOM = 0.12
        const val MAX_ZOOM = 16.0
        const val ZOOM_STEP = 1.25

        /** While a pinch's zoom is within this fraction of [fitWidthZoom] it sticks to fit-to-width. */
        const val SNAP_TO_FIT_WIDTH = 0.05
        const val CTRL_WHEEL_BASE = 1.01

        /** Padding (content px) around a highlighter's bounds in its cached bitmap, for AA edges. */
        const val HL_PAD = 2.0

        /** Padding (content px) around a replayed or repaired dirty rect, for AA edges. */
        const val SHARP_EDIT_PAD = 2.0

        /**
         * Queued speculative work above which [prefetchAndPrune] stops adding more. Visible-page
         * builds are never gated by these; the limits only keep a fast fling from stacking
         * hundreds of prefetches the user will never see.
         */
        private const val PREFETCH_BG_QUEUE_LIMIT = 8
        private const val PREFETCH_INK_QUEUE_LIMIT = 16

        /** Gap (viewport px) left above the page top so nothing hides behind the toolbar. */
        const val TOP_GAP = 16.0
        val TRANSPARENT = Rgba(0, 0, 0, 0)
    }
}
