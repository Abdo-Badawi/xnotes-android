# Paged Canvas, Caches and PDF

Status: **Verified** against `canvas/CanvasState.kt`, `canvas/CanvasView.kt`,
`canvas/WetInkCache.kt`, `platform/Pdf*.kt`, `platform/CanvasPdf.kt`, `format/DocumentCodec.kt`.

## Model and layout

`com.xnotes.core.model.Document` owns an ordered list of `Page`s. Each page has:

- a content size in document pixels at `Document.dpi`,
- optional source-PDF identity (`pdfPage`, `pdfKey`, `pdfTurn`),
- `PageStyle` (page colour, template/ruling, template settings),
- `PageMargins` / room metadata,
- `TextMarkup`s and an ordered `items` list of `CanvasItem`s.

`CanvasState` (`canvas/CanvasState.kt`) is the paged view model. It owns:

- viewport (`zoom`, `scrollX`, `scrollY`, insets, clear area),
- page rectangles and row layout (`relayout`, `rowRanges`, `rowBounds`),
- display/page transforms, including quarter-turn rotation and page margins
  (`displayToPage`, `pageToDisplay`, `applyPageTransform`),
- viewing mode (`ViewingMode.SINGLE/DOUBLE/COVER`) and continuous vs paginated movement,
- page caches and prefetch state.

Page space is the model's coordinate system. Content space is the laid-out page column. Viewport
space is device pixels. Margins extend the page *outside* its content box; see `footprint(page)`.

## Paged render loop

`CanvasView.onDraw` is the authoritative draw order:

1. Adopt the frame's cache band (`updateCacheBand`).
2. Fill the window background.
3. For each visible page:
   - fill the paper colour,
   - blit the cached background layer (PDF/template) when present,
   - paint live under-ink content (lifted flow/text, formulas),
   - paint retained committed items in the under-text layer,
   - blit the cached ink layer.
4. Draw the neighbouring paginated row during a flip/gesture.
5. Past the cache resolution cap, draw the sharp viewport raster (background then ink) and keep
   it while panning/zooming until the settle re-render lands.
6. Draw retained committed items in the over-text layer.
7. Composite highlighters live over the finished page, with their pre-rendered opaque ribbon
   bitmaps at the stroke alpha/blend mode.
8. Draw page borders and the overlay (`InteractionController.drawOverlay`).
9. Draw elastic add-page affordances, scrollbar, then prefetch/prune caches.
10. Update the debug HUD.

The canvas only repaints on demand (`requestRender()` → `postInvalidateOnAnimation`) except while
the wet pad or debug HUD needs continuous frames.

## Cache layers

`CanvasState` keeps several distinct caches, all main-thread maps:

- `caches: HashMap<Page, CacheEntry>` — transparent **ink** layer.
- `bgCaches: HashMap<Page, CacheEntry>` — opaque **background** layer (PDF/template); empty for a
  plain page with no ruling.
- `hlCaches: HashMap<Stroke, HighlighterCacheEntry>` — opaque highlighter ribbons; highlighters
  are composited live because they multiply against the page.
- `wetInk: WetInkCache` — the settled part of the stroke under the pen.
- `sharpFrame` — full-resolution viewport raster used past `maxCachePx`.
- `pendingCommits` — finished items retained until a published cache (or sharp frame) can prove it
  contains their pixels.

`CacheEntry` records the surface, resolution, page-space cover, an `empty` sentinel flag for
ink-free pages, and identity-based `cachedItems` coverage proof. Surfaces are **not recycled on
eviction**; GC reclaims them once nothing holds a reference. Never recycle a surface that a
renderer may still hold.

### Resolution

`cacheResolution(page)` = `zoom * renderScale`, clamped so the page footprint's long edge times the
resolution does not exceed `maxCachePx` (default 2048; user preference `max_cache_resolution`).
Beyond the cap the sharp viewport is used instead of caching the whole page.

`InkGrid` defines device-pixel grid rules. Page caches and the wet cache snap to the same grid so
live and settled ink use the same raster edges. Rotated views deliberately keep the filtered path.

### Invalidation

Key methods and meanings:

- `invalidatePage(page)` — drop one page's ink cache; bump `cacheGen`; clear the sharp frame unless
  `keepSharp`.
- `invalidatePaper()` — page colour is filled live; only the sharp frame needs to re-render.
- `invalidateBackground(page)` / `invalidateAllBackgrounds()` — drop PDF/template background layers,
  cancel their tokens, bump `bgGen`.
- `invalidatePageGeometry()` — margin/room footprint changes; keep surfaces but do not draw them
  until rebuilt at the new cover.
- `invalidateAllCaches()` — full same-document rebuild; keeps retained commits (a true document
  replacement calls `clearPendingCommits()`).
- `invalidateCachesForZoom()` — bump both generations so in-flight builds are discarded.

`cacheGen` and `bgGen` guard asynchronous publishes: a build captured at an old generation is
discarded instead of overwriting newer state.

### Band, prefetch and pruning

- `cacheBand()` returns pages to prefetch (nearest first) and pages whose caches survive.
- `prefetchAndPrune()` schedules speculative PDF/ink/math work only when not zooming and no pointer
  is down; queue depth is limited (`PREFETCH_BG_QUEUE_LIMIT = 8`,
  `PREFETCH_INK_QUEUE_LIMIT = 16`).
- `beginInput()` / `endInput()` cancel `PdfPriority.WARM` work and suspend prefetch while a pointer
  is down.
- `trimMemoryCaches()` keeps the visible band and drops off-screen layers, highlighter caches,
  geometry, and the sharp frame. It never evicts the visible page.

## PDF pipeline

### Opening and rendering

- `platform/PdfSource.kt` wraps a PDF file with cached page sizes, geometry, image boxes, links,
  text, and markup-aware rendering. It owns no file (caller deletes it).
- `platform/PdfiumDocument.kt` owns the native document and marshals every call onto the shared
  `PdfiumThread`. Opening is queued and non-blocking.
- `platform/PdfiumThread.kt` runs jobs **one at a time, process-wide** on `PdfiumThread.shared`.
  PDFium is not thread-safe even across documents. `PdfPriority` orders work:
  `INTERACTIVE > SHARP > VISIBLE_RENDER > BG_REPAIR > THUMBNAIL > SEARCH > WARM`.
  `CancelToken` removes queued jobs and cancels running native work where supported.
- `PdfSource.renderPage` / `renderRegion` allocate only the requested region, render through
  PDFium, paint markups onto the raw raster, then apply `PdfPageFilter` (invert/contrast/etc.).
  With `stampImages`, embedded images are copied back unfiltered.

### Page backgrounds in the canvas

`Editor.installPageBackground()` installs `CanvasState.paintPageBackground`. `Editor.paintBackground`
does:

1. Resolve the page's `pdfKey`, source rect and optional room bands.
2. Clamp the requested region to the page's content box, convert content px to points, and call
   `PdfSource.renderRegion` with the frame's cancel token and priority.
3. Draw the resulting raster (or banded room slices) into the background cache.
4. Paint the template/ruling on top; plain-page markups are painted when no PDF exists.

The background cache is rebuilt only when the PDF, page geometry, filters, markups, or ruling
change.

### Text, links, outlines

- `PageTextCache` (`platform/PageTextCache.kt`) caches per-page text; `PdfSource.text` exposes
  interactive and prefetch reads.
- `PdfTextController` (`canvas/PdfTextController.kt`) drives PDF text selection and markup-tool
  drags.
- `PdfLink` parsing and warming live in `PdfSource`; only the current page's links are held.
- `PdfiumDocument.outline` slices outline reads so a large TOC cannot monopolize PDFium.
- `MarkupOverlay`, `NoteIcons` and `MarkupPainter` render PDF text markups/notes over/under ink.

## Export

`platform/Pdf.kt`:

- `PdfImporter` turns PDF page sizes into note `Page`s.
- `PdfExporter` keeps imported PDF pages vector by copying them through PdfBox; annotations are
  drawn with `PdfBoxRenderer`. Effect-heavy items (neon, highlighter multiply, translucent ink, some
  shape/connector glows) are rasterized in place by `PdfItemRaster`.
- `PdfBands` rewrites a source page whose note has inserted room, cutting the page content and its
  annotations into tiles and moving link/bookmark destinations.
- Falls back to the framework rasterizer if PdfBox cannot parse the source.
- `PdfItemRaster` defines the shared vector-vs-raster decision for both paged and canvas exports.

`platform/CanvasPdf.kt` (`CanvasPdfExporter`) flattens an `InfiniteDocument` to a single PDF page
using `CanvasPdfLayout`; it uses the same `PdfBoxRenderer` and `PdfItemRaster` decisions.

## Regression risks

- Caches are main-thread-owned. Background builders must not mutate `caches`/`bgCaches` directly;
  publish through `postToMain` with generation and band checks.
- Do not change `InkGrid` snapping or `cacheResolution` casually: live/settled ink parity and
  pixel-exact blits depend on it.
- Do not recycle `RasterSurface`s on eviction; a Canvas or renderer may still reference them.
- Sharp-frame edits must go through `appendToSharpInk`/`repairSharpInk`; other content edits bump
  `sharpGen`.
- PDFium work must stay on `PdfiumThread`; never call native PDFium from UI/background executors.
- Rotated views intentionally take filtered paths; preserving correctness there is more important
  than adding fast paths.
