# Ink pixel grid

Page-space ink caches (page ink, background, highlighters, wet live ink) are raster surfaces drawn
under `translate(origin) * scale(zoom)`. A surface pixel is one device pixel only when the cache
resolution equals the zoom and the blit's destination is a whole device pixel. Anything else is
resampled by the bitmap filter and reads soft.

`InkGrid` (`app/src/main/java/com/xnotes/canvas/InkGrid.kt`) holds the pure rules:

- `snap(v)` — nearest whole device pixel.
- `shift(v)` — `snap(v) - v`, the sub-pixel move `snap` makes.
- `isIntegral(v)` — already whole within floating-point noise.
- `surfacePx(extent, res)` — surface extent in pixels, rounded, at least 1.
- `exactEligible(rotation, zooming, flipAnimating, flipOffsetX, res, zoom)` — upright, calm, and
  `res == zoom`.

## Page cache

`CanvasState.renderInk`/`buildBackground` size surfaces with `surfacePx`. `CanvasView.blitPageSurface`
draws at `snap(origin + zoom * pageRect.topLeft)` in content units with `drawRasterExact` when
`exactEligible`; otherwise it keeps the filtered `drawRaster` path (rotated pages, pinch, page flip,
neighbours, or a cache still below the zoom because of `maxCachePx`). Paper/background and ink use
the same destination, so they never shift relative to each other.

## Live wet cache

`CanvasState.paintLiveStroke` asks for a grid whenever the view is upright and `res == zoom`:

- **Below the cap**, the target is the settled page cache. The page surface starts at the footprint
  top-left, so its page-space grid origin is `-insets`. `liveInkGrid` returns that point plus the
  device `shift = snap(origin + zoom * pageRect.topLeft) - (origin + zoom * pageRect.topLeft)`;
  `WetInkCache` snaps its cover to the grid and blits at `cover + shift / res`, one surface pixel
  per device pixel.
- **Past the cap**, the target is the sharp viewport. The grid point is the page-space point that
  maps to device `(0, 0)` and the shift is zero, which is the alignment commit `f78967f9` added.

## Sharp viewport

`CanvasView` draws the sharp base and ink with `drawRasterExact` when `scale == 1` and `dx`/`dy` are
integral; otherwise the filtered blit is kept and the settle debounce re-renders for the new view.
`viewExact` (no pan/zoom since the frame was rendered) is separate from `pixelExact` (the blit
lands 1:1), so a panned frame stays sharp where it covers but still re-renders.

## Constants

- `CanvasState.maxCachePx`: 2048 default; `Editor.effectiveMaxCachePx` raises it to 3072/4096 on
  memory class ≥ 384/512, only when the preference is the default.
- `CanvasView.SHARP_SETTLE_MS`: 90 ms; the sharp frame is also requested immediately at pen-down
  past the cap.
- `CanvasView.INK_LOG_INTERVAL_NS`: 250 ms between `xnotes.ink` log lines while writing.
