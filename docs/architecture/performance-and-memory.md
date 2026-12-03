# Performance, Memory and Low-End Constraints

Status: **Verified** code facts; historical audit claims are labelled. Target includes low-end
interactive displays (2 GB RAM class) and Android 8.0+ (`minSdk 26`).

## Threads

| Work | Thread / mechanism |
|---|---|
| Compose, model mutation, main caches | Android main thread |
| Paged ink cache builds | `CanvasView` `inkExecutor` (one daemon thread, unbounded queue) |
| Paged PDF/background/sharp builds | `CanvasView` `backgroundExecutor` (one daemon thread) |
| PDFium parsing/rendering | `PdfiumThread.shared` (one process-wide priority thread) |
| Infinite GL drawing | `GLSurfaceView` render thread |
| Front-buffer wet ink | `GlWetPad` own EGL/GL thread |
| Infinite image decode / SVG meshing | `xnotes-canvas-decode` (one low-priority thread) |
| File IO, note/canvas codecs, thumbnails | coroutines `Dispatchers.IO` / `Dispatchers.Default` |

Rules:

- PDFium is **not thread-safe**, even across documents. All PDFium calls go through
  `PdfiumThread`; never call `PdfiumNative` directly from UI/background executors.
- `CanvasState.caches` / `bgCaches` / `hlCaches` / `pendingCommits` are main-thread-only.
  Background builders return surfaces through `postToMain` with generation/band checks.
- `InfiniteDocument`/`CanvasSelection` belong to the main thread; `CanvasScene` edits arrive as
  queued messages and GPU state is GL-thread-only.
- Immutable snapshots cross threads: `FrameState`, `PublishedFlow`, `InfiniteDocument.snapshotForWrite`.

## Cache budgets

Paged:

- `maxCachePx` default 2048 long-edge content px; user range 1024–4096
  (`max_cache_resolution`).
- `cacheResolution = zoom * renderScale`, clamped to `maxCachePx / footprintLongEdge`.
- Past the cap, a full-resolution **sharp viewport** covers the visible area instead of caching
  whole pages.
- Cache band keeps visible + adjacent rows; prefetch is capped by
  `PREFETCH_BG_QUEUE_LIMIT = 8` and `PREFETCH_INK_QUEUE_LIMIT = 16`.
- Empty pages share a 1×1 transparent sentinel instead of a page-sized bitmap.
- Highlighter ribbons are cached opaquely; other highlighters composite live.

Infinite:

- Geometry is tessellated once; per-frame cost tracks visible vertex count.
- `GeometryStore` uses shared/persistent buffers with chunked coordinates, grows on demand, and
  reports out-of-memory rather than crashing.
- `SpatialIndex` culls by `paintBounds` (includes neon overflow).
- `Lod` can decimate geometry when zoomed far out.
- `GlowTarget` renders neon halos at a fraction of the viewport to cut fill cost.
- `TextureCache` decodes images at the size the current zoom needs.

## Memory trimming

`EditorActivity.onTrimMemory` fires for `TRIM_MEMORY_UI_HIDDEN`, `RUNNING_LOW`, or
`RUNNING_CRITICAL`:

- `PdfiumDocument.trimAll()` frees loaded pages/fonts/glyphs.
- `ImageDecoder.trim()` drops decoded image caches.
- `Editor.trimMemoryCaches()` → `CanvasState.trimMemoryCaches()` keeps the visible pages and
  adjacent flip row, drops off-screen page layers, highlighter caches, geometry, and sharp frame.

Never `recycle()` a `RasterSurface` on eviction. GC reclaims surfaces; a hardware `Canvas` or
renderer may still reference pixels.

## Input / rendering interactions

- `CanvasState.beginInput()`/`endInput()` cancel `PdfPriority.WARM` work and stop prefetch while a
  pointer is down, so handwriting/panning never competes with speculative rendering.
- `PdfPriority` keeps `INTERACTIVE` and `SHARP` above `VISIBLE_RENDER`, and all above `WARM`.
- Paged `FrontInk`/`WetInkCache` exist to avoid re-rasterizing the whole growing stroke each frame.
- Infinite wet ink splits settled runs from the moving tail for the same reason.
- `InfiniteCanvasView` uses continuous rendering only during pan/pinch/glide; drawing ink keeps
  render-on-demand to reduce latency.

## Low-end rules

- Avoid per-frame allocations in `CanvasView.onDraw`, `CanvasScene`, shaders and touch handlers.
  Reuse paints, arrays and scratch buffers (existing code does this).
- Do not add another whole-page bitmap, full-resolution layer, or unbounded cache without a cap and
  a trim path.
- Keep previews and thumbnails at target size; do not render full pages for lists.
- Do not hold decoded image pixels in model objects; `ImageItem` stores a file path.
- Do not add blocking PDFium/PDFBox work to the main thread.
- Treat low `maxCachePx`, no MSAA, no mutable render buffer, and no working front buffer as normal
  fallbacks.
- Keep orientation/rotation paths correct; do not trade correctness for speculative fast paths.

## Historical audit claims (not re-measured here)

`docs/phase-0-audit.md`, `docs/phase-1-input-latency.md`,
`docs/phase-2-stroke-quality-audit.md`, `docs/phase-3-pdf-rendering-audit.md`,
`docs/PHASE_3_HIGH_PRIORITY_FIXES.md`, and `PROJECT_STATE.md` contain device/phase analysis from
earlier branches. They discuss page-cache peak memory on tall/multi-page views, PDF scheduling, and
an unresolved palm/second-pointer issue. Those are **historical** unless reproduced against current
code and hardware.

Known current verification gap: no connected device/emulator was available for manual UI or
pressure/stylus testing in this workspace.
