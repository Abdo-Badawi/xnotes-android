# Tools, Toolbar and Geometry Guides

Status: **Verified** against `core/tools/Tool.kt`, `core/tools/ToolConfig.kt`,
`core/tools/ToolbarLayout.kt`, `ui/Toolbar.kt`, `ui/InfiniteToolbar.kt`,
`ui/ToolbarCustomizer.kt`, `ui/Popups.kt`, `canvas/Ruler.kt`, `canvas/GeometryTools.kt`,
`canvas/geometry/*`, `ui/GeometryToolsMenu.kt`, and both interaction controllers.

## Tool model

`Tool` (`core/tools/Tool.kt`) is the armed behaviour. Ids are persisted:

`pen`, `ballpoint`, `dashed`, `calligraphy`, `speed`, `taper`, `highlighter`, `eraser`, `pan`,
`select`, `lasso`, `screenshot`, `shape`, `text`, `text_box`, `image`, `markup`, `tape`,
`insert_space`.

`ToolConfig` (`core/tools/ToolConfig.kt`) is the style record copied into a `Stroke` at pen-down.
Fields are shared across tools; only the relevant ones are read. `ToolDefaults.configFor(tool)`
provides factory defaults. `ToolDefaults.persistedTools` is the set saved in settings:

`PEN`, `BALLPOINT`, `DASHED`, `CALLIGRAPHY`, `SPEED`, `TAPER`, `HIGHLIGHTER`, `ERASER`, `SELECT`,
`LASSO`, `MARKUP`, `TAPE`.

Tool configs are merged: `Settings.configFor(tool)` = saved config or `ToolDefaults`. A style tuned
on the infinite canvas is pushed back to the paged config so both surfaces share one pen definition.

The pen tools (pen, ballpoint, calligraphy, speed, taper) now use sensitivity **0**
(`pressureMinFactor = 1.0`); older saved configs are normalised on load, the sensitivity slider is
no longer shown, and pressure remains available as a toggle. Neon defaults to **80 %** intensity,
and the disappearing-ink/magic-wand path forces neon on (using the default when the pen was not
already neon). `Tool.BALLPOINT` and its persisted id remain for old files, but the tool is no longer
offered by the wheel, default toolbars or customiser.

## Toolbar model and persistence

`ToolbarItem` (`core/tools/ToolbarLayout.kt`) is an atomic movable/hideable toolbar element.
Current persisted ids:

```text
home, title, sidebar, pen, ballpoint, dashed, calligraphy, speed, taper, highlighter,
eraser, clear_writings, pan, select, lasso, screenshot, wand, tape, shape, ruler,
text, text_box, calculator, markup, image, undo, redo, page_nav, styles, margins,
view, zoom, fit, zoom_lock, fullscreen, orientation, colors, second_color, waypoints, minimap,
input_custom, insert_space
```

Important id details:

- `ToolbarItem.GEOMETRY_TOOLS` intentionally keeps the id **`ruler`**. Stored layouts from before
  the Geometry Tools menu still resolve, and the button now opens the menu.
- `ToolbarItem.SECOND_COLOR` uses id **`second_color`**. It is a swatch/action, not a `Tool`.
- Never rename an `id` without a migration. Ids are parsed by `ToolbarItem.fromId`.

`ToolbarLayout` is sections of `ToolbarEntry(item, visible)`. Rendering uses only
`visibleSections` / `visibleEntries`; separators go between non-empty sections.

Default layouts:

- `ToolbarLayout.DEFAULT` — full paged bar.
- `COMPACT_DEFAULT` — paged floating short row: page navigation; pen/wand/highlighter;
  clear-writings/insert-space/calculator; colours; second colour. Every other `NOTE_ITEMS` entry is
  present but hidden.
- `CANVAS_DEFAULT` — full infinite bar.
- `CANVAS_COMPACT_DEFAULT` — same short-row grouping without page navigation or insert space;
  canvas-added items hidden until enabled.

`NOTE_ITEMS` and `CANVAS_ITEMS` are the allowed sets per surface. A layout from the other surface
is dropped rather than drawn as a dead chip. `BALLPOINT` is intentionally excluded from both
allowed sets and from the default layouts; the enum/id and old `INSERT_AFTER` anchor stay only for
backward-compatible reading of old files.

### Loading stored layouts

`ToolbarLayout.fromRaw(...)`:

- drops unknown ids,
- keeps the first duplicate,
- drops items outside the surface's allowed set,
- falls back to the supplied default when empty,
- appends missing items (`withMissingItemsAppended`) using `INSERT_AFTER` anchors, or at the end.

`INSERT_AFTER` currently anchors e.g. `BALLPOINT` after `PEN`, `TEXT_BOX` after `TEXT`,
`MARKUP` after `TEXT_BOX`, `SECOND_COLOR` after `COLORS`, `GEOMETRY_TOOLS` after `SHAPE`.

The customizer (`ui/ToolbarCustomizer.kt` + Preferences) edits the same model and persists through
`Editor.applyToolbarLayout`, `applyCompactToolbarLayout`, `applyCanvasToolbarLayout`, or
`applyCanvasCompactToolbarLayout`.

## Toolbar rendering

- Paged: `ui/Toolbar.kt` `Toolbar` / `ToolbarItemView`; config popups in `ui/Popups.kt`.
- Infinite: `ui/InfiniteToolbar.kt`, drawing tools from `CANVAS_*` layouts.
- Shared visual pieces: `ToolbarIcon`, `ToolButton`, `ToolbarGroup`, `Separator`, `ToolbarFrame`,
  `ThreeStateToolbar`, `Tooltip`, `LocalBar`/`LocalToolbarLook`.
- The Studio Dock treatment wraps each visible layout section in a soft rounded `ToolbarGroup`,
  gives the armed tool a short text label, and lets the whole floating bar act as its drag target.
- `ToolbarItem.ORIENTATION` (id `orientation`) flips the floating bar between a horizontal row and
  a vertical rail, keeping it in the same quadrant. It is present in both the full and short
  default bars and in the toolbar customiser, which is where Preferences edits it.
- The armed tool glides via `ToolGlide`/`toolGlide`; tool buttons report centers.

`SECOND_COLOR` is rendered only when
`preferences.inputCustomization.altColorEnabled`; its placement/visibility still comes from the
layout. It opens the same `ColorPickerPopup` as before.

## Geometry tools

The standalone Ruler button is the **Geometry Tools** menu. It remains a set of visibility toggles;
geometry instruments are screen-space overlays that coexist with the armed tool and never become a
`Tool` entry.

- `ui/GeometryToolsMenu.kt` (`GeometryToolsButton`) opens a `DropdownMenu` with four rows.
- `canvas/GeometryTools.kt`:
  - `GeometryToolKind` ids: `ruler`, `compass`, `protractor`, `set_square`.
  - `SetSquareProfile`: `SQUARE_45` and `TRIANGLE_30_60` (the latter's long leg is `size *
    sqrt(3)` and hypotenuse `2 * size`).
  - `GeometryGuide` is a finite screen-space guide with `center`, `angleRad`, `sizePx`,
    `measureAngleRad`, `profile` and position/angle/size locks.
    - compass: radius = size; radial ring snap; the centre pivot and radius arm are the protected
      body (the transparent disc is not blocked); a live radius readout uses the ruler's
      viewport-to-content centimetre calibration. It exposes the centre pivot (move), the
      radius/resize grip, a pencil-tip grip, and rotate/close grips. Dragging the pencil tip sweeps
      it around the fixed centre at a constant radius and builds one real `Stroke` of the generated
      arc/circle, committed through the normal stroke/undo/persistence pipeline,
    - protractor: radius = size, half-circle arc, baseline plus a draggable measuring arm whose
      readout is the smaller angle in `[0, 180]` degrees; baseline/arc edge snap; the semicircular
      body is protected,
    - set square: right angle at center, short leg along direction and long leg along normal; all
      three edges have cm ticks/labels and edge snapping; the triangular body is protected. Tick
      lengths, fonts, label offsets and angle markings scale with the triangle, with readable
      clamps, and labels sit outside the edges.
  - Only handles take touches, never the guide body, so writing over a guide still draws.
  - Every finite guide has a rotate grip and a close grip placed beside it, near the body. The
    close grip hides the instrument without changing any document state; the rotate grip turns it.
  - Rotation honours the grabbed handle's angular offset, so a grip that is not on `direction()`
    no longer jumps to the finger on the first move.
- `canvas/geometry/GeometryMath.kt`: pure rotation, angle normalization, projection, hit tests and
  arc sampling shared by both surfaces.
- `canvas/geometry/GeometrySession.kt`: the shared handle gesture state machine. Hit priority is
  pencil, rotate, close, measure, resize, then move, topmost guide first. A second pointer during a
  guide drag translates/rotates/scales that guide (respecting locks) instead of starting a canvas
  pinch.
- `canvas/geometry/CompassDrawing.kt`: shared unwrapped-angle sweep for the compass pencil drag. It
  locks direction, clamps to one full turn, emits smooth intermediate angles, and lets each adapter
  build/commit a normal `Stroke`.
- `canvas/geometry/GeometryPaintModel.kt`: the surface-independent primitives, ticks, labels and
  handles. It is cached on the guide until its pose or the dpi/zoom/density changes, so idle frames
  do not rebuild it.
- `canvas/Ruler.kt` remains the infinite-band straightedge with magnetic edge snapping, position
  and angle locks, rotation handles, a close button, and cm/mm graduations. Both surfaces also
  support a two-finger ruler transform and the live snap-length readout.
- Paged rendering/input: `InteractionController.drawGeometryGuide` consumes the paint model;
  `handleGeometryGuideDown` delegates to `GeometrySession`; modes are `GUIDE_MOVE`, `GUIDE_RESIZE`,
  `GUIDE_ROTATE`, `GUIDE_MEASURE`, `GUIDE_TRANSFORM`. The ruler keeps its original `RULER_*` modes.
- Infinite rendering/input: `ui/CanvasRulerOverlay.kt` draws the same paint model; `InfiniteInteraction`
  uses the same session; `InfiniteEditor` owns `compass`/`protractor`/`setSquare`.
- Both surfaces run the shared finite-guide magnet from `magnetize(...)`. It is shape-aware and
  segment-aware, not just per-sample: `GeometryGuide.clipStrokeSegment` clips the whole previous →
  current stroke segment at the first entry into the protected body. The protractor half-disc,
  set-square triangle, and compass centre/arm therefore cannot be entered or crossed even by a fast
  pointer jump. The compass ring, protractor baseline/arc, and set-square edges remain the intended
  drawing edges. Engagement is sticky per edge, like the ruler: ink stays on the engaged edge until
  the pen leaves the protected body and retreats beyond the 12 dp band. The ruler magnet is tried
  first.
- Menu and toolbar active state are refreshed through `Editor.geometryTick` /
  `InfiniteEditor.geometryTick`; closing a guide from its own grip calls the same refresh path.

Geometry pose and visibility are still **transient runtime state**, not persisted in settings or the
document. Only `ToolbarItem.GEOMETRY_TOOLS` (id `ruler`) is persisted.

Tests: `canvas/RulerTest.kt`, `canvas/GeometryGuideTest.kt`, and
`canvas/geometry/GeometryMathTest.kt`, `GeometrySessionTest.kt`, `GeometryPaintModelTest.kt`, `CompassDrawingTest.kt`.

## Adding a new tool or toolbar item

New **Tool** (an armed drawing/edit behaviour):

1. Add an id to `Tool` (never reuse an existing id) and update `isStroke`, `fingerPansWhenOff`,
   defaults/persistence if applicable.
2. Add `Tool.labelRes` and `toolbarToolIcons()` mappings.
3. Add it to `ToolbarItem`, `NOTE_ITEMS`/`CANVAS_ITEMS`, default layouts, and `INSERT_AFTER` if it
   should slot beside an existing chip.
4. Handle it in `InteractionController` (`handleDown`, move/up, popup) and, if relevant,
   `InfiniteInteraction`/`InfiniteToolbar`.
5. Add tests under `app/src/test/java/com/xnotes/core/tools` and the relevant canvas package.

New **ToolbarItem** (menu/action, not a tool):

1. Add enum id and label/icon.
2. Add it to the allowed item set(s), defaults, and `INSERT_AFTER` as needed.
3. Render it in `ToolbarItemView` and `InfiniteToolbar` (or the canvas-only switch).
4. Add it to `ToolbarCustomizer.itemIcon`.
5. Persisted layouts load it automatically through `fromRaw`; keep the id stable.

New **geometry guide**:

1. Add a `GeometryToolKind` id and label.
2. Extend `GeometryGuide` geometry/handles/snap and `placeDefault`.
3. Add primitives to `canvas/geometry/GeometryPaintModel.kt`; both `InteractionController` and
   `CanvasRulerOverlay` consume that model, so there is no second renderer to edit.
4. Wire `Editor.geometryVisible/toggleGeometryTool` and
   `InfiniteEditor.geometryVisible/toggleGeometryTool`.
5. Add JVM tests for the model, session and paint primitives under `canvas/geometry/`.

## Regression risks

- Renaming a persisted id silently loses user toolbar/concept state.
- A paged-only change must be mirrored on the infinite canvas when the same tool exists there.
- Geometry guides must not consume body touches; only handles should intercept.
- The ruler's magnet and lock semantics are separate from finite guides; don't replace them with
  `GeometryGuide`.
- Popups hold edited state locally and push through the `Editor`; bypassing that can desync the
  toolbar/undo/settings.
