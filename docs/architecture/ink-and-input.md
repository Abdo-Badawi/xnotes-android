# Ink, Input and Stroke Lifecycle

Status: **Verified** against `canvas/InteractionController.kt`, `EditorActivity.kt`,
`canvas/InputTouchRewriter.kt`, `canvas/StylusButtons.kt`, `canvas/FrontInk.kt`,
`canvas/WetInkCache.kt`, `core/stroke/*`, `ui/InfiniteInteraction.kt`, `ui/InfiniteEditor.kt`.

## Paged input path

Full path for a paged note:

```text
EditorActivity.dispatchTouchEvent
  -> InputCustomization capture/provisional/buffer (optional)
  -> CanvasView.onTouchEvent
  -> CanvasView.input -> InteractionController.onTouch
  -> InteractionController mode state machine
  -> CanvasState / History / FrontInk / WetInkCache
```

`CanvasView.onTouchEvent` first handles scrollbar dragging, four-finger debug tap, and two/three
finger taps; then forwards to `InteractionController`.

`InteractionController` owns `PointerMode`: draw, erase, pan, pinch, selection/lasso, shape, tape,
PDF text, room, ruler/guides, etc. It also owns tool configs, selection, history integration, and
overlay drawing.

## Input customization and provisional strokes

`core/tools/InputCustomization.kt` stores per-device signatures for input functions:

- `WRITE`, `PAN`, `ERASE`, `ALT_WRITE`.
- Signature = contact-size range + pointer count; eraser marks `openMax`.
- `ALT_WRITE` can apply an alternate colour when `altColorEnabled`.

`EditorActivity` is the last place raw touches are intact. When Input Customization is enabled, it
can:

1. **Provisional draw** a one-finger stroke immediately while the contact size settles.
2. Buffer events exactly until a signature matches.
3. Rewrite classified finger pointers into synthetic `STYLUS`/`ERASER` tool types through
   `InputTouchRewriter.rewrite`, preserving historical samples with `MotionEvent.addBatch`. The
   rebuilt event is seeded with the oldest historical sample, then fed newer samples in ascending
   order with the original current sample last, because `addBatch` promotes the previous current
   sample into history. Pointer-transition actions are built from the current sample only.
4. On a provisional mismatch, cancel the provisional stream and replay the held events with the
   actually classified function (`resolveProvisional`).

The app resolves English resources and an LTR layout regardless of the device locale, because the
canvas does not support RTL yet. The disappearing-ink (magic wand) stroke forces neon on, so it does
not depend on the pen's Neon toggle; pen pressure sensitivity is fixed at zero in the UI.

`InteractionController` exposes provisional hooks (`beginProvisionalStroke`,
`confirmProvisionalStroke`, `cancelProvisionalStroke`, `markStrokePinchable`) and uses
`strokePinchable` so a provisional finger stroke can yield to a second finger/pinch. A matched
Write or a real stylus ignores extra pointers as a resting palm.

**Known historical concern:** `PROJECT_STATE.md` lists F1, a palm/second pointer arriving before a
provisional pen reaches its WRITE signature can pinch and discard handwriting. The provisional code
still exists; this has not been re-verified on the target panel. See
[`../development/known-issues-and-risks.md`](../development/known-issues-and-risks.md).

## Paged stroke lifecycle

`InteractionController.beginDraw`:

- resolves the page and tool config,
- snapshots a `Stroke` with the tool, config, draw-time speed scale and smooth scale,
- adds the first sample (page space),
- resets ruler magnet state,
- arms hold-to-snap (shape recognition) only for eligible solid pens,
- hands the live stroke to `FrontInk.wet`.

`extendDraw` and `addStrokePoint`:

- replay historical samples first, then the current sample,
- apply the ruler magnet, then the shape-aware finite geometry-guide magnet (which clips the whole
  stroke segment at the first entry into a protractor half-disc, set-square triangle, or compass
  arm),
- apply `Stabilizer` when enabled,
- hand over to the next page if the pen crosses a page boundary (unless provisional/straight),
- decimate by viewport distance (`MIN_SAMPLE_DIST`) not content distance,
- optionally show a stabilized tip.

`endDraw`:

- forces the final sample,
- applies lift-time rules (`stroke.finished = true`),
- stitches speed-pen widths across crossed pages,
- commits the stroke (or handles wand/tape/selection cases),
- pushes one `AddItem` or a `CompositeCommand` for a cross-page stroke.

`fileStroke` adds the `Stroke` to the page, hands it to `FrontInk.hold` when the pad is showing it,
otherwise appends it to the page cache, marks the document dirty, and returns the undo command.

### Front buffer and wet cache

- `FrontInk` (`canvas/FrontInk.kt`) decides whether a live stroke can go on `GlWetPad`. It requires
  the pad to be ready, front buffering enabled, an `OPAQUE` `InkPass`, an upright view, and a
  compatible scroll/zoom.
- The pad is single-buffered EGL (`EGL_KHR_mutable_render_buffer`), so `glFlush` publishes directly.
  It is a separate surface above `CanvasView`; it is not composited as a normal layer.
- At pen-up, front-buffered ink is held out of the page cache until the canvas has published the
  committed item; then the pad is released. This handover avoids a one-frame blink or doubled
  antialiased edge.
- `WetInkCache` bakes the settled prefix of the live stroke into a page-space raster once; only the
  moving tail is redrawn. It refuses translucent/neon ink (`Stroke.wetCacheable`) because
  overlapping runs would compound.
- `StrokeEngine` builds the smooth variable-width ribbon; `WetRibbon` grows it incrementally;
  `StrokeGeometry` is the committed packed form (`centerline`, `halfWidths`, rails).

## Infinite canvas ink path

```text
InfiniteCanvasView
  -> InfiniteInteraction.onTouch
  -> Stroke + WetRibbon / ItemMesher
  -> CanvasScene (GL thread) wet/settled/tail buffers
  -> InfiniteEditor.commitStroke -> InfiniteDocument -> scene upsert
```

Differences from the paged path:

- Geometry is tessellated into triangles once at commit (`StrokeTessellator`), not rasterized.
- `ItemMesher` chooses `InkPass`: `OPAQUE`, `TRANSLUCENT`, `EVEN_ODD`, `MULTIPLY`, `SCREEN`,
  `GLOW`. The pass choice must match the paged canvas's compositing semantics.
- A live stroke is split into settled runs uploaded once and a moving tail re-meshed each frame.
- Neon has halos and a white core; it is meshed whole for the wet preview and uses `GLOW`.
- The infinite canvas also has a front-buffer path (`GlWetPad`) selected only for plain opaque ink.

## Stylus, finger, palm and multi-touch

- `StylusButtonLatch` (`canvas/StylusButtons.kt`) merges three button-reporting routes: touch
  `buttonState`, hover generic-motion, and key events (including vendor keycodes). Button masks
  and keycodes are read from `InteractionController` so both canvases stay aligned.
- `ButtonClick` distinguishes a click from a hold for pens that report both.
- `MultiFingerTap` recognises clean two/three-finger taps and is shared by both views.
- `FreePointer.isFree` decides when a long press may select PDF text: a free finger is a pan; a
  stylus is free only under the PAN tool.
- Finger-draw policy lives in `Tool.fingerPansWhenOff` and `Preferences.fingerDraws`. A finger that
  would draw can be reclassified by Input Customization; real stylus/eraser pointers pass through.
- Palm handling is layered: provisional classification, `strokePinchable`, stylus-ignores-second-
  pointer rules, and Android's own cancellation (`takeBackTouch`).

## Regression risks

- Do not drop `MotionEvent` historical samples; `InputTouchRewriter` replays them deliberately.
- Do not turn neon/translucent/highlighter ink into the opaque wet-cache path.
- Keep page-space conversion at the boundary (`toPageSpace`/`fromPageSpace`); do not mix viewport and
  page units in stroke samples.
- Cross-page strokes must stay one undo step via `crossedSegments`/`CompositeCommand`.
- Any change to `PointerMode` handling must preserve pan, pinch, palm erasing, signatures, and
  input customization.
- The two surfaces share `ToolConfig`, stroke model and many input helpers; verify both.
