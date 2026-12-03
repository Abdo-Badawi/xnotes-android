# Infinite Canvas

Status: **Verified** against `ui/InfiniteEditor.kt`, `ui/InfiniteInteraction.kt`,
`gl/InfiniteCanvasView.kt`, `gl/GlRenderer.kt`, `gl/CanvasScene.kt`, `gl/GeometryStore.kt`,
`core/infinite/*`.

## Model and viewport

`InfiniteDocument` (`core/infinite/InfiniteDocument.kt`) is a flat, z-ordered list of
`CanvasItem`s in content space. It has no pages. It keeps:

- a `SpatialIndex` for culling (`core/infinite/SpatialIndex.kt`),
- a content bounds cache,
- a `Listener` that the GL scene uses to patch geometry,
- background ruling (`CanvasBackground`), waypoints and last view.

All structural mutation goes through the document (`add`, `addAll`, `remove`, `replaceAll`,
`clear`, reorder). History commands mutate through the same methods so the listener keeps the
renderer in sync for undo/redo. Do not mutate the backing list directly.

`CanvasViewport` (`core/infinite/CanvasViewport.kt`) is pure math: zoom + top-left content
coordinate. Screen position is `(content - scroll) * zoom`. It supports pan, zoom-around, fit and
content/viewport rect conversions. Default zoom range is `0.02..64` unless overridden by
preferences (`canvas_min_zoom_percent`, `canvas_max_zoom_percent`).

## GL rendering

`InfiniteCanvasView` is a `GLSurfaceView` with:

- `RENDERMODE_WHEN_DIRTY` by default.
- `RENDERMODE_CONTINUOUSLY` during pan/pinch/glide (`setInteractive`), then back to when-dirty.
- a multisample config chooser (`MsaaConfigChooser`),
- a `GlRenderer` and `FrameState` snapshot.

`GlRenderer` (`gl/GlRenderer.kt`):

- owns EGL/context lifecycle, background/ruling/cursor shaders,
- rebuilds all GPU state when the context is recreated (`onSurfaceCreated`),
- draws paper, ruling, then `GlScene.drawContent`,
- exposes `runAfterFrame`, `GlStats`, and `onContextReady`.

`FrameState` is an immutable snapshot copied from the main thread. The GL thread never reads the
live viewport/model. `InfiniteCanvasView.publish()` writes the snapshot and requests a frame.

## Scene and geometry

`CanvasScene` (`gl/CanvasScene.kt`) is the GL-thread mirror of committed items:

- Each item becomes one or more `MeshPart`s.
- `GeometryStore` (`gl/GeometryStore.kt`) holds persistent vertex/index buffers. Positions are
  split into a coarse chunk index plus small local offset for unbounded-canvas precision.
- Edits arrive as messages (`Upsert`, `Remove`, `Order`, `Lift`, `Wet`, `Reset`) queued from the
  main thread; tessellation happens on the originating thread.
- `wetStore`/`tailStore` separate the settled and moving parts of the live stroke.
- `Lift` moves/rotates a selection through shader uniforms instead of re-tessellating.
- Highlighter/neon/translucent passes are ordered/composited to match the paged canvas.
- Out-of-memory in `GeometryStore` surfaces through `scene.onOutOfMemory`; items may be left
  undrawn rather than crashing.

`ItemMesher` (`core/infinite/ItemMesher.kt`) converts `CanvasItem`s to `MeshPart`s and picks an
`InkPass`. `StrokeTessellator` (`core/infinite/StrokeTessellator.kt`) builds the ribbon silhouette
once. `Lod` (`core/infinite/Lod.kt`) defines decimation levels for zoomed-out drawing.

## Interaction

`InfiniteInteraction` (`ui/InfiniteInteraction.kt`) mirrors `canvas/InteractionController` where it
can:

- `CanvasPointerMode` covers pan, pinch, draw, erase, shape, band/lasso, move/resize/rotate,
  vertex/joint/slide, tape, connect, polygon, ruler and geometry-guide modes.
- Draw gestures use the same `Stroke`/`StrokeEngine` model and commit path.
- The eraser creates an `EraseSession` over the document; the host pushes one undo command.
- Selection uses `CanvasSelection` (select/lasso) and `LiftTransform` for live moves.
- Double tap, long press, tape peeling, audio taps, text editing and gesture actions are host
  callbacks.
- `InfiniteEditor` owns the document, history, selection, overlays, tool state and export/session
  wiring.

## View features

- `InfiniteToolbar` draws from `ToolbarLayout.CANVAS_DEFAULT` and
  `CANVAS_COMPACT_DEFAULT`, not the paged layouts.
- Waypoints and minimap are canvas-only toolbar items.
- `CanvasStylesPopup` / `CanvasWaypointsPopup` / `CanvasMenus` host canvas-specific UI.
- `CanvasRulerOverlay` draws the ruler and finite geometry guides; `InfiniteInteraction` handles
  their touch.
- Canvas PDF export (`CanvasPdfExporter`) is independent of the GL scene: it reuses the model items
  and `PdfBoxRenderer`, so export quality does not depend on zoom or GPU state.

## Regression risks

- Never read the live document/viewport from the GL thread; everything crossing threads must be an
  immutable snapshot or a queued edit.
- Any GPU object must be rebuilt on context generation change; never bind stale handles.
- Keep item mutation inside `InfiniteDocument` so `SpatialIndex`, content bounds and `CanvasScene`
  stay in sync.
- Preserve `InkPass` choices; changing an opaque/translucent/glow decision changes compositing on
  this surface and can diverge from the paged canvas.
- A single unbounded coordinate must not be stored as a float. `GeometryStore`'s chunk + local
  representation is deliberate.
- `MAX_VERTICES`/`GeometryStore` capacity failures are visible limitations, not silent ones.
