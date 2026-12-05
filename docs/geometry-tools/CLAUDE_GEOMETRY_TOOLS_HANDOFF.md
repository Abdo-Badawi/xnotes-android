# Geometry Tools — Technical Extraction and Implementation Handoff

Status: **implementation handoff**. Source inspected: working tree on `feature/ballpoint-pen`
(after commits `772ede8c` and `1cc5ce9d`). No application source, resources, Gradle files, or
tests were modified while preparing this document.

Legend:

- **CONFIRMED** — verified directly in the source code listed here.
- **OBSERVED** — supported by existing tests or a code path that is deterministic.
- **PROPOSED** — recommended future design; does not exist yet.
- **UNVERIFIED** — requires device testing or a decision that cannot be made from source alone.

Related documentation:

- `AGENTS.md`
- `docs/architecture/tools-toolbar-geometry.md`
- `docs/architecture/ink-and-input.md`
- `docs/architecture/app-shell-and-editors.md`

There is no existing `docs/geometry-tools/` index in the repository. This file is the new
geometry-tools handoff source of truth.

---

## 1. Executive Summary

The current “Geometry Tools” implementation is a set of **screen-space visual guides**, not four
complete drawing instruments.

What exists today:

- A shared Geometry Tools menu with four toggles: Ruler, Compass, Protractor, Set Square.
- A mature **Ruler**: an infinite screen-space straightedge with cm/mm graduations, two rotation
  handles, position/angle locks, and a magnetic edge-snap that steers ordinary pen strokes.
- Three much simpler **finite guides** (`GeometryGuide`): Compass, Protractor, Set Square.
  They have one center handle, one radius/size handle, and (except Compass) one rotate handle.
  They render outlines/ticks, but do not generate arcs, circles, angles, or edge-snapped ink.
- Separate rendering paths for paged and infinite editors:
  - paged: `InteractionController.drawGeometryGuide` / `drawRuler` through the core `Renderer`;
  - infinite: `ui/CanvasRulerOverlay.kt` through Compose `Canvas`.
- Separate touch paths in `InteractionController` (paged) and `InfiniteInteraction` (infinite),
  using the same `GeometryGuide` model but duplicated interaction/rendering code.

The biggest functional gaps are **CONFIRMED**:

1. Compass does not draw circles or arcs.
2. Protractor does not measure angles; it only draws a half-disc with ticks and degree labels.
3. Set Square does not snap ink to any edge and has only one fixed isosceles-right geometry.
4. Finite-guide rotation handles do not follow the finger because `rotateTo` ignores the handle’s
   angular offset from the guide’s `direction()`.
5. Finite guides have no two-finger move/rotate/resize transform; a second pointer starts a canvas
   pinch instead.
6. Paged and infinite renderings have drifted: the infinite Set Square lacks cm labels and the
   infinite Ruler lacks the paged length readout.
7. The drawing hot paths allocate lists, paths, labels and paint copies every frame.

The replacement should preserve the current toolbar/menu entry points and state wrappers, but
replace the finite-guide model/interaction/rendering with a shared, tested geometry layer.

---

## 2. Current Architecture

### 2.1 Entry points and ownership

| Surface | Toolbar integration | State owner | Interaction owner | Renderer |
|---|---|---|---|---|
| Paged note | `ui/Toolbar.kt` `ToolbarItem.GEOMETRY_TOOLS` | `Editor` + `InteractionController` | `InteractionController` | `InteractionController.drawOverlay` → `core/pal/Renderer` |
| Infinite canvas | `ui/InfiniteToolbar.kt` `ToolbarItem.GEOMETRY_TOOLS` | `InfiniteEditor` + `InfiniteInteraction` | `InfiniteInteraction` | `ui/CanvasRulerOverlay.kt` → Compose `Canvas` |

The shared menu is `ui/GeometryToolsMenu.kt`:

```kotlin
@Composable
fun GeometryToolsButton(
    active: (GeometryToolKind) -> Boolean,
    onToggle: (GeometryToolKind) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    val anyActive = GeometryToolKind.entries.any(active)
    Box {
        ToolbarIcon(
            XnotesIcons.geometry,
            stringResource(R.string.tool_geometry_tools),
            active = anyActive,
        ) { open = true }
        if (open) {
            DropdownMenu(expanded = true, onDismissRequest = { open = false }) {
                GeometryToolsMenu(active, onToggle)
            }
        }
    }
}
```

**CONFIRMED:** The menu is a set of visibility toggles. It does not select a modal geometry tool,
arm a `Tool`, or change normal pen/pan behavior. Any number of guides may be visible at once.

Paged toolbar case (`ui/Toolbar.kt`):

```kotlin
ToolbarItem.GEOMETRY_TOOLS ->
    GeometryToolsButton(
        active = { editor.geometryVisible(it) },
        onToggle = { editor.toggleGeometryTool(it) },
    )
```

Infinite toolbar case (`ui/InfiniteToolbar.kt`) is identical but calls `InfiniteEditor` methods.

### 2.2 Persisted identity and state

**CONFIRMED:** `ToolbarItem.GEOMETRY_TOOLS` deliberately uses the persisted id **`"ruler"`**
(`core/tools/ToolbarLayout.kt`). Existing stored layouts keep loading the Geometry Tools button.
Do not rename this id without a migration.

**CONFIRMED:** The guide positions, visibility, size, angle, locks, and Protractor arm state are
**not persisted** in `Settings`/`Preferences` or in the document. They are transient runtime state
owned by `InteractionController` / `InfiniteEditor`. The only persisted geometry-related item is
the toolbar button’s position/visibility.

**CONFIRMED:** No `Tool` enum entries exist for Ruler/Compass/Protractor/Set Square. Geometry
guides are overlays that coexist with the normal armed tool. The ruler magnet modifies ordinary
ink strokes; the finite guides do not create ink.

### 2.3 Current flow

```text
Toolbar Geometry Tools button
  → GeometryToolsMenu row click
  → Editor.toggleGeometryTool(kind) / InfiniteEditor.toggleGeometryTool(kind)
  → InteractionController.toggleGeometryTool / guide.visible toggle
  → requestRender / view.publish
  → geometryTick++ (toolbar/menu repaint)

Pointer down
  → EditorActivity input classification / Input Customization (if enabled)
  → CanvasView / InfiniteCanvasView
  → InteractionController.onTouch / InfiniteInteraction.onTouch
  → ruler handling (if visible)
  → finite-guide handle handling (if visible)
  → normal tool dispatch (draw/erase/pan/select/etc.)

Pointer move
  → guide move/resize/rotate state, or normal tool state

Pointer up
  → guide clears activeGuide and returns to IDLE, or normal tool commit
```

Paged finite-guide handler (`InteractionController.handleGeometryGuideDown`):

```kotlin
private fun handleGeometryGuideDown(v: Pt, density: Double): Boolean {
    for (g in geometryGuides) {
        if (!g.visible) continue
        if (g.hitRotate(v, density)) { activeGuide = g; mode = PointerMode.GUIDE_ROTATE; ...; return true }
        if (g.hitRadius(v, density)) { activeGuide = g; mode = PointerMode.GUIDE_RESIZE; ...; return true }
        if (g.hitCenter(v, density)) { activeGuide = g; guideGrabOffset = g.center - v; mode = PointerMode.GUIDE_MOVE; ...; return true }
    }
    return false
}
```

Infinite equivalent is `InfiniteInteraction.handleGuideDown` with the same order and constants.

**CONFIRMED:** Finite-guide bodies do not consume touches. Only handles consume. This is deliberate
so ink can be written over/through a guide without the guide stealing the stroke.

### 2.4 Coordinate model

**CONFIRMED:** Both Ruler and `GeometryGuide` store pose in **viewport/device pixels**, not page or
content pixels:

- `Ruler.center`, `Ruler.thicknessPx`, `Ruler.angleRad`.
- `GeometryGuide.center`, `GeometryGuide.sizePx`, `GeometryGuide.angleRad`.

Their screen positions do not move when the page/canvas scrolls or zooms. Graduations are scaled
by the live zoom so they measure real content distance.

Paged transforms (`canvas/CanvasState.kt`):

```text
viewport = content * zoom + origin
content  = (viewport - origin) / zoom
```

`origin()` includes scroll, viewport centering, toolbar insets, flip offset, and overscroll.
Page-local mapping goes through `CanvasState.toPageSpace(pageIndex, content)` and
`fromPageSpace(pageIndex, page)`, which apply the view rotation and page margins.

Infinite transforms (`core/infinite/CanvasViewport.kt`):

```text
viewport = (content - scroll) * zoom
content  = viewport / zoom + scroll
```

Page-content units are document pixels at `Document.dpi` (default 150). Millimetre conversion is
`PageSize.mmToPx(mm, dpi)` / `PageSize.pxToMm(px, dpi)`. Ruler/graph graduations use
`RulerMath.contentPxPerCm(dpi) * zoom`.

**CONFIRMED:** A guide’s `sizePx` is a screen-pixel radius/leg length. It is not stored in page
units. The Set Square and Protractor tick spacing is derived from content cm and live zoom, while
the body size is screen-fixed. This means the physical content size represented by a guide changes
with zoom; that is intentional for a screen-fixed instrument but must be made explicit in the UI.

### 2.5 Main source map

| File | Responsibility |
|---|---|
| `app/src/main/java/com/xnotes/canvas/GeometryTools.kt` | `GeometryToolKind`, `GeometryGuide` model/hit-test/geometry helpers |
| `app/src/main/java/com/xnotes/canvas/Ruler.kt` | Infinite straightedge model, magnets, handles, locks, ruler math |
| `app/src/main/java/com/xnotes/ui/GeometryToolsMenu.kt` | Shared Geometry Tools button and menu |
| `app/src/main/java/com/xnotes/ui/CanvasRulerOverlay.kt` | Infinite-canvas ruler + finite-guide Compose renderer |
| `app/src/main/java/com/xnotes/canvas/InteractionController.kt` | Paged input, guide modes, paged guide/ruler rendering |
| `app/src/main/java/com/xnotes/ui/InfiniteInteraction.kt` | Infinite input, guide modes, ruler magnet |
| `app/src/main/java/com/xnotes/ui/Editor.kt` | Paged `geometryVisible` / `toggleGeometryTool`, state mirrors, ticks |
| `app/src/main/java/com/xnotes/ui/InfiniteEditor.kt` | Infinite guide fields, visibility/toggle, ticks, overlay host |
| `app/src/main/java/com/xnotes/ui/Toolbar.kt` | Paged toolbar item dispatch |
| `app/src/main/java/com/xnotes/ui/InfiniteToolbar.kt` | Infinite toolbar item dispatch |
| `app/src/main/java/com/xnotes/core/tools/ToolbarLayout.kt` | Persisted `GEOMETRY_TOOLS("ruler")`, layout insertion/defaults |
| `app/src/main/java/com/xnotes/core/geometry/Pt.kt` | `Pt` vector math: `+`, `-`, `*`, `distanceTo`, `normalized`, `perp` |
| `app/src/main/java/com/xnotes/core/geometry/Geometry.kt` | `dot`, point/segment distance, projection, polygon tests |
| `app/src/main/java/com/xnotes/core/model/PageSize.kt` | mm ↔ px at document DPI |
| `app/src/main/java/com/xnotes/core/pal/Renderer.kt` | Paged draw API: fills, strokes, circles, text, `Pen` |
| `app/src/main/java/com/xnotes/core/pal/Text.kt` | `FontSpec` used by paged labels |
| `app/src/main/java/com/xnotes/ui/theme/Palette.kt` | Palette tokens used by paged/Compose renderers |
| `app/src/test/java/com/xnotes/canvas/GeometryGuideTest.kt` | Existing finite-guide model tests |
| `app/src/test/java/com/xnotes/canvas/RulerTest.kt` | Existing ruler model/math tests |

---

## 3. Current Implementation Details

### 3.1 Toolbar and menu

**CONFIRMED:**

- `ToolbarItem.GEOMETRY_TOOLS` is one persisted toolbar item with id `"ruler"`.
- It is inserted after `SHAPE` in `ToolbarLayout.INSERT_AFTER`.
- It is present in paged defaults (`DEFAULT`), canvas defaults (`CANVAS_DEFAULT`), and both compact
  layouts. `NOTE_ITEMS` / `CANVAS_ITEMS` allow it on both surfaces.
- `GeometryToolsMenu.kt` maps each `GeometryToolKind` to an icon and label. The menu stays open
  after a row tap, so several guides can be enabled.
- The toolbar button shows active when **any** geometry guide is visible.

`ToolbarItem.GEOMETRY_TOOLS` must remain unchanged for compatibility. The existing label string is
`tool_geometry_tools`; per-tool labels are `tool_ruler`, `tool_compass`, `tool_protractor`,
`tool_set_square`.

### 3.2 Ruler

Model: `canvas/Ruler.kt` (**CONFIRMED**).

Fields:

- `visible`, `initialized`
- `center: Pt` — a point on the centre line; graduation origin
- `angleRad` — 0 = horizontal, +x along the length
- `thicknessPx` — band thickness in screen px
- `lockPosition`, `lockAngle`

Default placement (`placeDefault`):

```kotlin
center = Pt(viewportW / 2.0, viewportH * 0.45)
thicknessPx = 112.0 * density
angleRad = 0.0
initialized = true
```

Visuals:

- Infinite band spanning the viewport; no ends.
- Frosted body; thin neutral edges; central hairline.
- Dual-edge cm/mm graduations. At high zoom, minor ticks and labels; at low zoom, coarser steps.
- Two rotation handles out from the centre, with angle readouts in the paged renderer.
- Two lock buttons (position/angle) on the band.
- Paged renderer draws a length readout while the ruler magnet is engaged.
- Infinite renderer draws the band, ticks, handles and buttons, **but no length readout**.

Interactions:

- A press on a rotation handle rotates the ruler around its centre.
- A press on a lock button toggles lock state.
- A press on the body moves the ruler; stylus body grab is reduced by `RULER_SNAP_DP` so a pen can
  draw along the edge without grabbing.
- Two-finger transform is implemented only in the paged controller (`RULER_TRANSFORM`).
- The infinite controller only has `RULER_MOVE` / `RULER_ROTATE`, no two-finger ruler transform.

Magnet:

- `magnetize(vp)` in both controllers.
- Snap band = `RULER_SNAP_DP` (12 dp) outside the body half-thickness.
- `Ruler.projectToEdge` projects onto the near long edge.
- Engagement state is sticky: it releases only after retreating outside the band on the engaged
  side, so ink cannot cross the body while drawing.
- Paged readout uses `RulerMath.viewportLenToCm(a.distanceTo(b), zoom, dpi)`.

**CONFIRMED problems / limitations:**

- Infinite ruler has no two-finger transform while paged does.
- Infinite ruler has no snap length readout.
- Ruler is intentionally infinite; it has no end caps or fixed-length measurement feedback.
- Ruler body uses a large frosted panel and can obscure content under it; no outline-only mode.
- Magnetic snapping only works for strokes that go through `magnetize`; it does not provide
  explicit “snap stroke to nearest tick” or angle snapping.
- Ruler state is transient; no persistence.

### 3.3 Compass

Model: `GeometryGuide(GeometryToolKind.COMPASS)` in `canvas/GeometryTools.kt` (**CONFIRMED**).

Geometry:

- `center`, `angleRad`, `sizePx` where `sizePx` is the radius.
- `direction()` = `(cos angle, sin angle)`.
- `radiusHandle()` = `center + direction * sizePx`.
- `rotateHandle()` returns a point, but `hasRotateHandle()` is **false** for Compass.
- Default placement: centre of viewport, radius `130dp`, angle 0.
- Size clamp: `40dp..2400dp` screen px.

Visuals:

- A filled translucent circle (`fillCircle` with panel alpha).
- A full circle outline.
- A radius line from centre to radius handle.
- A small centre cross.
- Centre handle and radius handle.
- No pivot ring, no needle, no arc/circle “instrument” body, no radius label, no angle readout.

Interaction:

- Centre handle: drag to move.
- Radius handle: drag to change radius (distance from centre).
- No rotate handle; angle remains fixed unless internal state is changed elsewhere.
- No two-finger resize/move/rotate.
- No magnet/snapping; the circle is only a visual guide.

**CONFIRMED problems / limitations:**

- Does not draw arcs or circles.
- No radius readout (cm/page units).
- No rotation control (circle itself is symmetric, but the radius line orientation and any later
  arc-start concept are not controllable).
- Filled disc obscures content; looks like a shaded circle rather than a compass.
- No locking.
- No page/content coordinate representation of the radius; it is screen px only.

### 3.4 Protractor

Model: `GeometryGuide(GeometryToolKind.PROTRACTOR)` (**CONFIRMED**).

Geometry:

- `center`, `angleRad`, `sizePx` = radius.
- `protractorArc(segments)` returns points from `angleRad + PI` through `angleRad + 2PI` (a
  semicircle). In screen y-down coordinates, angle 0 makes the arc above the baseline.
- Baseline is drawn from `center - direction * size` to `center + direction * size`.
- Default radius `155dp`; angle 0.
- `rotateHandle()` = `center + normal * (0.55 * size)`.
- `hasRotateHandle()` = true.

Visuals:

- Filled half-disc (arc polygon + centre).
- Arc outline and baseline.
- Ticks every 5°, longer every 10°, labels every 30°.
- `0` is at the left end of the baseline, `180` at the right.
- Centre and radius handles; rotate handle below/outside the baseline.

**CONFIRMED bug — rotation handle does not track the finger:**

`GeometryGuide.rotateTo` currently does:

```kotlin
fun rotateTo(v: Pt) {
    val d = v - center
    if (d.length() < 1e-3) return
    angleRad = atan2(d.y, d.x)
}
```

The Protractor’s rotate handle is at `center + normal * 0.55*size`, i.e. 90° away from
`direction()`. When the user grabs that handle and drags, `angleRad` is set to the pointer angle.
The handle’s rendered position then becomes `normal(angleRad) * 0.55*size`, which is 90° away from
the pointer. The guide jumps on first move and never keeps the handle under the finger.

**CONFIRMED problems / limitations:**

- No angle measurement/readout.
- No draggable measuring arm/needle; ticks are decoration only.
- No snap to baseline/arms or insertion of an angle/arc.
- Rotation handle bug above.
- Labels and tick geometry are duplicated in paged/Compose renderers and can drift.
- Filled half-disc obscures content.
- No locking/persistence.

### 3.5 Set Square / Triangle

Model: `GeometryGuide(GeometryToolKind.SET_SQUARE)` (**CONFIRMED**).

Geometry:

- `setSquareCorners()` returns:
  - `C` = centre (right-angle vertex),
  - `B = C + direction * size`,
  - `D = C + normal * size`.
- This is a right isosceles triangle: legs `size`, hypotenuse `size*sqrt(2)`, angles 90° at `C`,
  45° at `B` and `D`.
- Default leg `175dp`; angle 0.
- `rotateHandle()` = `C - direction*0.45*size - normal*0.25*size`.
- `hasRotateHandle()` = true.

Visuals:

- Filled triangle.
- Outline all three edges.
- Cm graduations on the two legs in both paged and infinite renderers.
- Paged renderer labels major leg ticks as `"<k> cm"`.
- Infinite renderer draws the same ticks but **no cm labels**.
- No angle labels; no hypotenuse graduations; no profile selection.

**CONFIRMED bug — same rotation-offset problem as Protractor:**

`rotateTo` ignores the rotate handle’s offset. The Set Square jumps when the rotate handle is
grabbed and does not track the finger.

**CONFIRMED problems / limitations:**

- Only one fixed 45-45-90 profile.
- No 30-60-90 or other set-square option.
- No edge magnet; pen strokes are not snapped to any of the three edges.
- No hypotenuse graduations/labels.
- Rotation handle bug.
- Paged/infinite visual drift (cm labels missing on infinite).
- Filled triangle obscures content.
- No locking/persistence.

---

## 4. Confirmed Problems and Root Causes

| # | Problem | Location | Root cause | User-visible impact | Recommended solution |
|---|---|---|---|---|---|
| 1 | Rotation handle jumps/does not follow finger | `GeometryGuide.rotateTo`, used by Protractor/Set Square | `angleRad` set directly to pointer angle, ignoring handle offset from `direction()` | Rotate grip escapes the finger; rotation feels broken | Capture `grabOffsetRad = guide.angleRad - atan2(v-center)` on down; on move `angleRad = atan2(v-center) + grabOffsetRad`; or use a rotate handle defined along `direction()`. Add tests. |
| 2 | No two-finger finite-guide transform | `InteractionController.handlePointerDown`, `InfiniteInteraction.handlePointerDown` | Only ruler modes are special-cased; GUIDE modes fall through to `beginPinch` | Second finger pinch-zooms the canvas instead of rotating/resizing/moving the guide; `activeGuide` can remain stale | Add `GUIDE_TRANSFORM` handling before pinch; store start centre/angle/size/centroid/span; transform guide; do not pinch while a guide gesture is active. |
| 3 | Compass cannot draw circles/arcs | `GeometryGuide`, both renderers | Only a visual circle/radius line exists; no snap or insertion path | User cannot use compass as a drawing instrument | Add circle/arc snap projection and/or explicit “insert circle/arc” action using existing `Stroke`/history path. |
| 4 | Protractor cannot measure angles | `GeometryGuide` / `drawProtractorTicks` | No measuring arm, no readout, no pointer interaction for angle | Ticks are decorative; no measurement value | Add a baseline + measuring arm with a drag handle; compute normalized angle and display degrees; optionally snap and insert angle. |
| 5 | Set Square cannot draw along edges | `GeometryGuide` | No edge magnet/snap; body never takes drawing | User draws freehand near triangle with no alignment | Add edge projection for all three edges with 12dp magnet; generated ink uses existing stroke path. |
| 6 | Paged/infinite drift | `InteractionController.drawGeometryGuide` vs `CanvasRulerOverlay.drawGeometryGuide` | Two independent renderers with duplicated geometry/labels | Infinite Set Square has no cm labels; Ruler has no length readout; label sizes differ | Extract a shared `GeometryPaintModel` with lines/arcs/labels/handles; paged and Compose adapters only rasterize it. |
| 7 | Guide bodies are not movable | `handleGeometryGuideDown` / `handleGuideDown` | Only handles are hit-tested; body passes through so ink can be drawn | Moving requires hitting a small 9dp visual / 22dp touch circle | Add a clearly visible, larger centre “move” grip; keep body draw-through. Optionally add an explicit “move mode” for body drags. |
| 8 | Handle hit overlap at minimum size | `hitCenter`/`hitRadius` | 22dp hit radius each, min size 40dp; sum > separation | Near-minimum guide may resize instead of move or vice versa | Define hit priority and non-overlapping handle footprints; raise min size or shrink hit radii contextually; test at 40dp. |
| 9 | Overlapping guides resolve by fixed list order | `handleGeometryGuideDown` / `handleGuideDown` | Loop order is `compass, protractor, setSquare`; no active/z-order | A handle hidden under another guide may activate the wrong tool | Add an active instrument / z-order; topmost handle wins; optional “bring to front” on press. |
| 10 | Per-frame allocations | paged `drawGeometryGuide`, `drawRuler`, infinite `CanvasRulerOverlay` | `listOf`, `ArrayList` from `protractorArc`, `Path`, `FontSpec`, label strings, `Paint(labelPaint)` copies, `Pen` objects every draw | GC churn/jank on 2 GB devices during drag/zoom | Precompute `GeometryPaintModel` on state change; reuse arrays/paths/paints; no allocations in idle frames; bound drag allocations. |
| 11 | No persistence | `Settings`/`Preferences` | Guide state is only runtime fields | Guides reset on process death; not per-note | Product decision. If persistence is required, add typed `Settings` state and migration; otherwise document as transient. |
| 12 | No unified “draw angle/arc/circle” action | menu/controllers | Menu only toggles visibility | Guide and drawing are disconnected | Add small instrument actions or snap behavior; do not add a new `Tool` unless required. |
| 13 | Screen-fixed guide size changes content meaning with zoom | model | Pose is viewport px; size is viewport px | A 5 cm compass radius becomes a different page radius after zooming | Document the model; add explicit content-size readout and optional “pin to page/content” mode if needed. |
| 14 | `activeGuide` not cleared when a pinch starts | both controllers | `beginPinch` does not clear `activeGuide` | Stale reference; next down normally overwrites it but state is inconsistent | Clear `activeGuide` and any guide gesture state when pinch/window cancel starts. |
| 15 | Ruler two-finger transform missing on infinite | `InfiniteInteraction` modes | No `RULER_TRANSFORM` mode | Paged feels more capable than infinite | Port paged `RULER_TRANSFORM` math to infinite or add shared transform. |

**UNVERIFIED:** Actual visual severity, device-specific hit accuracy, and frame-time impact require
device testing. The code paths above are confirmed; the subjective “poor” quality is a product
assessment.

---

## 5. Desired Implementation

### 5.1 Shared design requirements

**PROPOSED** target design:

- **Screen-space instrument pose** (centre, orientation, size) as today, so guides do not jump
  when panning/zooming and remain usable on a PDF. Keep the Ruler screen-fixed.
- **Explicit content conversion at the boundary**: any inserted ink/measurement converts
  viewport → content → page at the moment of creation/readout. Never store page coordinates in
  instrument pose unless a future “pin to page” mode is introduced.
- **Shared pure geometry** for both surfaces. Paged and infinite must not maintain two separate
  algorithms.
- **Shared visual model** for shapes/ticks/labels/handles; paged and Compose adapters only draw
  primitives. This prevents Set Square/Protractor visual drift.
- **Handles-first hit testing**, with visible, consistent 24dp touch targets on interactive
  displays and 10–12dp visual dots.
- **No new geometry `Tool` enum** unless product explicitly wants modal geometry tools. Keep
  toggles/menu and handle interactions. Normal drawing remains the current tool.
- **No new persisted ids** unless necessary. `ToolbarItem.GEOMETRY_TOOLS` id `"ruler"` must remain.
- **No allocation in idle frames**; during drag, geometry rebuild is allowed but bounded and
  preallocated where practical.
- **No interference** with Input Customization, palm eraser, stylus pressure, normal drawing,
  panning, pinch zoom, or eraser.
- **Both surfaces** share model/math; surface adapters differ only in renderer/input host.

### 5.2 Visual design

**PROPOSED** common visual language:

- Frosted instrument body: palette `panel` with low alpha; 1.2–1.5dp border; accent tint when
  active/hovered/snapped. Use outline-forward visuals for Compass/Protractor/Set Square so content
  remains legible.
- Tick hierarchy: major/minor/secondary; labels only where they fit; hide labels below a zoom
  threshold rather than overlapping them.
- Handles:
  - move: 12–14dp visual circle with four-way arrow or cross; 24–28dp touch target;
  - rotate: circular arrow; 24–28dp touch target;
  - resize: small filled dot/chevrons; 22–24dp touch target;
  - lock: lock icon; only on Ruler or optional on all.
- Active instrument gets an accent edge/glow; non-active guides use neutral chrome.
- Snap feedback: accent edge/ring plus a small readout pill (length for Ruler/Compass radius,
  degrees for Protractor).
- Use `Palette` tokens already used by `Toolbar`/`CanvasRulerOverlay`/`AndroidRenderer`.

### 5.3 Tool-specific desired behavior

#### Ruler

**PROPOSED**:

- Keep the infinite band and its current magnet semantics (do not replace with finite ruler).
- Preserve two rotation handles, lock position/angle, and two-finger transform on **both** surfaces.
- Add/infinite length readout while snapping, using the same `RulerMath.viewportLenToCm`.
- Improve tick labels/cleanliness and show the near edge highlight while magnet engaged.
- Keep body draw-through for stylus, but make the centre/body grab behavior consistent with the
  existing paged “inner band” rule.
- Optional: snap to tick marks (nearest 1 mm/1 cm) when drawing along the edge; product decision.

#### Compass

**PROPOSED**:

- Visual: ring only (or very low-alpha fill), central pivot, radius arm, centre grip, radius grip,
  rotate grip, radius readout.
- Geometry: centre, radius, orientation; no filled disc by default.
- Interaction:
  - drag centre grip to move;
  - drag radius grip to change radius;
  - drag rotate grip to rotate the radius arm/arc start (fix offset bug);
  - two-finger transform on both surfaces.
- Drawing:
  - preferred minimal integration: when a stroke tool is active and the pen enters a snap band
    around the ring, project the point radially onto the circle (`P' = C + (P-C).normalized()*r`).
    This lets the user trace arcs/circles with normal ink and the existing stroke engine.
  - optional explicit “Insert circle” / “Insert arc” action: sample a `Stroke` in content/page
    coordinates from the guide and commit through the existing history path.
  - do not create ink from handle manipulation.
- Add radius in cm at current zoom; optionally display page/content units.

#### Protractor

**PROPOSED**:

- Visual: semicircular outline, baseline, dual-degree scale (0–180; optionally 0–360), centre
  pivot, measuring arm, angle readout. Low-alpha fill only.
- Geometry: centre, baseline orientation (`angleRad`), radius, measuring arm angle
  (`measureAngleRad`).
- Interaction:
  - centre grip: move;
  - radius grip: resize;
  - rotate grip: rotate entire protractor (with grab-offset fix);
  - measuring arm grip: set `measureAngleRad`; readout computes the normalized angle between
    baseline and arm; snap to 1°/5°/15° optionally.
- Drawing:
  - snap freehand ink to baseline or arm within a 12dp band;
  - optional “Insert angle” action creates two rays and an arc as strokes/shape, or at minimum
    provides an angle guide/readout;
  - do not create ink from handles.
- Angle math: normalize to `[0, 180]` for a standard protractor; if full-circle mode, `[0, 360)`.

#### Set Square / Triangle

**PROPOSED**:

- Profiles:
  - default `45-45-90` (current geometry),
  - optional `30-60-90`.
- Visual: transparent/low-alpha filled triangle, all three edges, cm ticks and angle labels on
  active edges, no obstruction.
- Geometry: centre/right-angle vertex, orientation, leg length, profile.
- Interaction: centre move, leg resize, rotate with grab-offset fix, two-finger transform.
- Drawing: edge magnet on **all three edges** (legs and hypotenuse), projecting to nearest edge
  within a 12dp band; active edge highlight; optional tick snap.
- Hypotenuse graduations/labels are required; current implementation only labels two legs in the
  paged renderer and labels none in the infinite renderer.

### 5.4 Multi-touch and gesture policy

**PROPOSED** interaction precedence:

1. Ruler lock buttons/rotation handles/body (existing semantics).
2. Geometry guide handles: rotate > radius > centre, based on topmost/active guide.
3. If a guide gesture is already active, a second pointer transforms that guide instead of
   starting a canvas pinch.
4. Otherwise, normal tool dispatch (draw/erase/pan/select/etc.).
5. If no guide handle/body is touched, normal pinch/pan works exactly as today.

Rationale: the second finger must not steal a guide transform. Use the same transform math as
`RULER_TRANSFORM` (centroid translation, finger angle delta, span ratio), with per-guide locks.

**Input Customization constraint:** Input classification happens before `InteractionController` /
`InfiniteInteraction` sees events. Geometry handles are checked after classification. Preserve
existing matched WRITE/ALT_WRITE/ERASE/PAN and multi-finger Pan behavior. Do not add a new
pre-classification path. If a recorded Pan signature is active, decide explicitly whether a
guide handle still wins; document and test the chosen precedence. Recommended: handles win only
for the pointer that lands on a handle; a recorded multi-finger Pan that starts away from a handle
remains a canvas pan. If the second pointer lands during a guide gesture, guide transform wins.

---

## 6. Mathematical Specification

### 6.1 Coordinate systems

Let:

- `V` = viewport/device pixels;
- `C` = content/document pixels;
- `P` = page-local pixels;
- `z` = zoom;
- `O` = paged viewport origin from `CanvasState.origin()`;
- `S` = infinite viewport scroll (`scrollX`, `scrollY`).

Paged:

```text
V = C * z + O
C = (V - O) / z
```

Infinite:

```text
V = (C - S) * z
C = V / z + S
```

Page mapping for paged notes uses `CanvasState.toPageSpace(pageIndex, C)` and
`fromPageSpace(pageIndex, P)`; these apply quarter-turn rotation and page margins. Do not manually
apply rotation/margins in the geometry tools.

### 6.2 Vectors and rotation

For `Pt(x, y)` (`core/geometry/Pt.kt`):

- `length = hypot(x, y)`.
- `normalized` returns zero for length `< 1e-12`.
- `perp()` = `(-y, x)`.

Direction/normal for an angle `θ`:

```text
d = (cos θ, sin θ)
n = perp(d) = (-sin θ, cos θ)    // +n is the right-hand normal in screen coordinates
```

Rotate a point `P` about pivot `C` by `α`:

```text
R(α)(P-C) = ( (P.x-C.x) cos α - (P.y-C.y) sin α,
              (P.x-C.x) sin α + (P.y-C.y) cos α )
P' = C + R(α)(P-C)
```

Angle of a vector `v`:

```text
atan2(v.y, v.x)
```

Normalize an angle to `[-π, π)`:

```text
((θ + π) mod 2π + 2π) mod 2π - π
```

For a protractor reading `[0, 180]`, use the absolute smaller angle between baseline and arm,
clamped as appropriate.

### 6.3 Projection and distance

Infinite line through `A`, `B`:

```text
u = B - A
t = dot(P - A, u) / dot(u, u)
foot = A + u * t
```

Segment distance (`Geometry.distancePointToSegment`) clamps `t` to `[0, 1]`.

Ruler edge projection uses the existing `Ruler.projectToEdge`:

```text
across = dot(V - center, normal)
targetAcross = ±thicknessPx/2
V' = V - normal * (across - targetAcross)
```

Point-to-circle distance:

```text
e = | |P - C| - r |
```

Radial projection onto a compass ring:

```text
u = (P - C).normalized()
P' = C + u * r
```

If `|P-C| < ε`, do not project (keep or reject the point).

### 6.4 Handles and hit testing

For a handle at `H`, with screen-space `touchRadiusPx`:

```text
hit(P, H, touchRadiusPx) = |P - H| <= touchRadiusPx
```

Current visual handle radius: `9dp`; current touch radius: `22dp`.
**PROPOSED:** touch radius 24–28dp on interactive displays; visual radius 10–12dp; distinct
priority `rotate > resize > move` on overlaps, or use non-overlapping handle geometry.

Move handle: `C`.
Radius/resize handle: `C + d * size` for Compass/Protractor/Set Square.
Rotate handle (current):
- Protractor: `C + n * 0.55 * size`.
- Set Square: `C - d * 0.45 * size - n * 0.25 * size`.
- Compass: none (`hasRotateHandle = false`).

**Required rotation fix:** on down, store

```text
grabOffset = guide.angleRad - atan2(P0 - C)
```

on move:

```text
guide.angleRad = atan2(P - C) + grabOffset
```

This keeps the grabbed point under the finger and prevents the 90°/150° jump.

### 6.5 Circles and arcs

Circle points:

```text
P(t) = C + r * (cos a(t), sin a(t))
```

For an arc from `a0` with sweep `Δ`, choose segment count from chord tolerance `tol`:

```text
maxAngleStep = 2 * acos(1 - tol / r)   // for r > tol
segments = ceil(|Δ| / maxAngleStep)
```

Clamp `segments` to a practical range (e.g. 8..512) and use at least 2. For a full circle, use 64
or 128 samples depending on radius/tolerance. If the active `Stroke` engine will simplify/resample,
still generate enough regular samples so the compass arc is visually round.

Compass insert path:

- `C_content = viewportToContent(C_viewport)`.
- `r_content = r_viewport / z`.
- For paged: choose the page under `C_content`; convert each point to page space via
  `toPageSpace`; if the circle crosses pages, either reject/split or create per-page stroke
  fragments through the normal cross-page path. Do not write outside page bounds.
- For infinite: points are already content space.

### 6.6 Protractor

Arc points currently start at `angleRad + π` and sweep `+π`. Tick direction for degree `g`:

```text
a = angleRad + π + π * g / 180
tickOuter = center + (cos a, sin a) * size
tickInner = tickOuter - direction(a) * tickLength
```

Labels: `0,30,60,...,180`; label radius = `size - 24dp`.
Measurement (PROPOSED): if measuring arm angle is `β`, baseline angle `θ`, then:

```text
raw = normalize(β - θ)
angle = abs(raw) * 180/π    // 0..180 for the standard half-disc
```

Optionally snap to 1°, 5°, or 15° increments.

### 6.7 Set square

Current geometry:

```text
A = C
B = C + d * L
D = C + n * L
```

where `d` is the direction and `n` the normal. This is a right isosceles triangle:

```text
|AB| = |AD| = L
|BD| = L * sqrt(2)
angle(A) = 90°
angle(B) = angle(D) = 45°
```

For a future 30-60-90 profile, use a profile-specific vertex layout and verify:

```text
legs = L, L*sqrt(3)
hypotenuse = 2L
angles = 90°, 60°, 30°
```

(cm/edge labels must use the profile’s actual edge lengths.)

Tick spacing along an edge:

```text
cmPx = RulerMath.contentPxPerCm(dpi) * zoom
step = if (cmPx < 6dp) ceil(6dp / cmPx) else 1
for k = step; k*cmPx <= edgeLength; k += step:
    tick at A + u * (k*cmPx)
```

This is the current Set Square tick guard; preserve it to avoid thousands of ticks when zoomed far
out.

### 6.8 Ruler graduations/readout

Current ruler:

```text
cmPx = RulerMath.contentPxPerCm(dpi) * zoom
```

At high zoom, show mm minor ticks and labels; at lower zoom, coarser cm steps. Length readout:

```text
cm = RulerMath.viewportLenToCm(distancePx, zoom, dpi)
  = contentPxToCm(distancePx / zoom, dpi)
  = (distancePx / zoom / dpi * 25.4) / 10
```

The paged renderer shows this only while the magnet is engaged; the infinite renderer currently
does not.

---

## 7. Integration Contract

### 7.1 Reuse

Reuse existing:

- `Ruler` model/math in `canvas/Ruler.kt` (keep its infinite-band behavior and magnet).
- `Pt`/`Geometry` math in `core/geometry`.
- `Renderer`, `Pen`, `FontSpec`, `Palette` for paged drawing.
- `ToolbarItem.GEOMETRY_TOOLS` (id `"ruler"`), `GeometryToolsButton`, `GeometryToolsMenu`.
- `Editor.geometryVisible` / `Editor.toggleGeometryTool`.
- `InfiniteEditor.geometryVisible` / `InfiniteEditor.toggleGeometryTool`.
- `InteractionController` / `InfiniteInteraction` pointer entry points and input classification.
- `Stroke`, `ToolConfig`, `History`, `fileStroke`/`onCommitStroke` for any inserted geometry ink.
- `CanvasState` transforms/mapping.
- Existing tests and build workflow.

### 7.2 Replace / refactor

**PROPOSED** replace the internals of:

- `GeometryGuide` (or replace it with a richer `GeometryInstrument` while keeping a compatibility
  adapter for existing call sites).
- Duplicated `drawGeometryGuide` implementations.
- Duplicated guide gesture handling in `InteractionController` / `InfiniteInteraction`.
- The finite-guide rotation/hit-test code.

Do **not** replace `Ruler` unless a concrete defect requires it.

### 7.3 Exact existing entry points

Paged:

```kotlin
// canvas/InteractionController.kt
val compass = GeometryGuide(GeometryToolKind.COMPASS)
val protractor = GeometryGuide(GeometryToolKind.PROTRACTOR)
val setSquare = GeometryGuide(GeometryToolKind.SET_SQUARE)
private val geometryGuides = listOf(compass, protractor, setSquare)
private var activeGuide: GeometryGuide? = null
private var guideGrabOffset = Pt.ZERO

fun geometryVisible(kind: GeometryToolKind): Boolean
fun toggleGeometryTool(kind: GeometryToolKind)
private fun handleGeometryGuideDown(v: Pt, density: Double): Boolean
private fun updateGuideMove(v: Pt)
private fun updateGuideResize(v: Pt)
private fun updateGuideRotate(v: Pt)
private fun drawGeometryGuide(r: Renderer, g: GeometryGuide)
private fun drawRuler(r: Renderer)
```

Infinite:

```kotlin
// ui/InfiniteEditor.kt
val compass = GeometryGuide(GeometryToolKind.COMPASS)
val protractor = GeometryGuide(GeometryToolKind.PROTRACTOR)
val setSquare = GeometryGuide(GeometryToolKind.SET_SQUARE)
var geometryTick by mutableStateOf(0)

// ui/InfiniteInteraction.kt
private val geometryGuides = listOf(compass, protractor, setSquare)
private var activeGuide: GeometryGuide? = null
private var guideGrabOffset = Pt.ZERO
private fun handleGuideDown(vx: Double, vy: Double): Boolean
private fun updateGuideMove(v: Pt)
private fun updateGuideResize(v: Pt)
private fun updateGuideRotate(v: Pt)
```

`InfiniteEditor` passes the three guides to `InfiniteInteraction` in its constructor; keep that
contract or replace with a single `GeometryInstrumentState` that preserves these objects.

### 7.4 Rendering API contract

Paged:

- Draw in viewport space at the end of `InteractionController.drawOverlay`, outside the
  content-scale `withSave` block.
- Use `Renderer.fillPolygon`, `strokePolyline`, `strokePolygon`, `strokeEllipse`, `fillCircle`,
  `drawText`, `Pen`, `FontSpec`.
- Do not mutate the document or caches while drawing.
- `drawOverlay` runs on the canvas draw path; keep it allocation-light.

Infinite:

- `CanvasRulerOverlay` is a Compose overlay above the GL surface; it receives no touches.
- Use Compose `Canvas`/`DrawScope` or `drawIntoCanvas` for text.
- Reuse `LocalPalette`, `LocalDensity`, `canvas.document.dpi`, `canvas.viewport.zoom`.
- Trigger recomposition from `rulerTick` / `geometryTick`.

### 7.5 Input contract

Paged:

- `InteractionController.onTouch` receives classified `MotionEvent`s.
- The geometry handler runs after ruler handling and before normal tool dispatch.
- `handleDown` sets `mode`; `handleMove`/`handleUp` handle `GUIDE_*` modes.
- Add a `GUIDE_TRANSFORM` or equivalent before `beginPinch` in `handlePointerDown`.

Infinite:

- `InfiniteInteraction.handleDown` calls `handleRulerDown` then `handleGuideDown`.
- `handlePointerDown` must special-case active guide modes before `beginPinch`.
- `handleMove`/`handleUp` use `GUIDE_*` modes.
- Do not introduce a pre-classification path; Input Customization must remain authoritative.

### 7.6 Tool/state contract

- Geometry visibility/menu state is **not** currently in `Settings`; keep it transient unless the
  product asks for persistence.
- If persistence is added later: add typed fields to `Preferences`/`Settings`, not ad-hoc JSON;
  add migration tests and `SettingsBackup` exclusions if device-specific.
- Do not add a new `Tool` enum entry unless a modal geometry mode is explicitly required. The
  current architecture treats guides as overlays.
- Preserve `ToolbarItem.GEOMETRY_TOOLS` id `"ruler"` and all existing toolbar layout behavior.

### 7.7 Threading/lifecycle

- Geometry state is main-thread only; the paged renderer runs in the canvas draw path.
- Compose overlay reads `geometryTick`/`rulerTick` on the UI thread.
- Do not touch `CanvasState` caches or `InfiniteDocument` from background threads.
- Do not hold Context/Activity in geometry models.
- No bitmaps/caches are needed; if added, they must be trimmed/cleared with the editor lifecycle.
- On document replacement or note switch, decide whether guides persist. Current code keeps them
  because the controller/editor is reused. Document this; optionally reset on document swap.

---

## 8. Proposed File Structure

**PROPOSED** (new files are additions; no existing file must be deleted until integration is
complete):

```text
app/src/main/java/com/xnotes/canvas/geometry/
  GeometryInstrument.kt     // kind, pose, profile, locks, arm/size state; pure Kotlin
  GeometryMath.kt           // rotation, projection, angle normalization, arc sampling, hit tests
  GeometrySession.kt        // pointer-down/move/up & two-finger transform state machine; pure Kotlin
  GeometryPaintModel.kt     // pure arrays of lines/arcs/labels/handles to render
```

Existing files to update:

```text
canvas/GeometryTools.kt        // replace/augment GeometryGuide; preserve public compatibility if needed
canvas/Ruler.kt                // keep; optional shared constants/readout helper
canvas/InteractionController.kt// paged integration: fields, modes, draw adapter
ui/InfiniteInteraction.kt      // infinite integration: fields, modes, gesture adapter
ui/InfiniteEditor.kt           // fields/ticks/toggle wrappers; preserve public API
ui/Editor.kt                   // preserve geometryVisible/toggleGeometryTool wrappers
ui/CanvasRulerOverlay.kt       // infinite renderer adapter; use shared paint model
ui/GeometryToolsMenu.kt        // maybe add reset/profile/actions; preserve toggles
ui/Toolbar.kt                  // only if the menu API changes; otherwise untouched
ui/InfiniteToolbar.kt          // only if the menu API changes; otherwise untouched
core/tools/ToolbarLayout.kt    // do not rename GEOMETRY_TOOLS id
```

New tests:

```text
app/src/test/java/com/xnotes/canvas/geometry/GeometryMathTest.kt
app/src/test/java/com/xnotes/canvas/geometry/GeometrySessionTest.kt
app/src/test/java/com/xnotes/canvas/geometry/GeometryPaintModelTest.kt
```

Optionally extend:

```text
app/src/test/java/com/xnotes/canvas/GeometryGuideTest.kt
app/src/test/java/com/xnotes/canvas/RulerTest.kt
```

### 8.1 File responsibilities

| File | Responsibility |
|---|---|
| `GeometryInstrument.kt` | Pose (`center`, `angleRad`, `sizePx`), kind, profile, visibility, locks, measuring arm, derived handles; no Android imports |
| `GeometryMath.kt` | Rotation, angle normalization, projection, point/edge/circle distance, hit tests, arc/circle sampling; pure |
| `GeometrySession.kt` | Active guide, handle/grab offset, start pose, two-finger transform; no Android imports; exposes `down/move/transform/up` |
| `GeometryPaintModel.kt` | Precomputed primitives/labels/handles for both renderers; no Android imports |
| `GeometryTools.kt` | Compatibility facade for existing `GeometryGuide` references, or re-export of new model; preserve `GeometryToolKind` ids |
| `Ruler.kt` | Existing infinite straightedge; optionally share constants/readout helper |
| `InteractionController.kt` | Paged adapter: hit-test → session, modes, `Renderer` drawing, stroke snapping, history |
| `InfiniteInteraction.kt` | Infinite adapter: same session, pointer modes, magnet; no duplicated math |
| `CanvasRulerOverlay.kt` | Infinite Compose adapter: draw `GeometryPaintModel`; reuse paints/paths |
| `InfiniteEditor.kt` / `Editor.kt` | Preserve toggles/visibility/tick API; no large architectural changes |

### 8.2 Implementation sequence (minimize conflicts)

1. Add pure `GeometryMath` + tests; no UI changes.
2. Add `GeometryInstrument`/`GeometryPaintModel` + model tests.
3. Add `GeometrySession` + gesture tests.
4. Add a paged adapter in `InteractionController` using the new model; keep old code behind it
   until tests pass.
5. Add an infinite adapter in `InfiniteInteraction`; update `CanvasRulerOverlay` to shared paint.
6. Add menu affordances (reset/lock/profile/actions) only after core interaction works.
7. Remove duplicated old rendering/gesture code.
8. Run full unit tests + `assembleDebug`; device-test.
9. Update `docs/architecture/tools-toolbar-geometry.md` and this handoff if behavior changes.

---

## 9. File-by-File Implementation Plan

**PROPOSED** detailed plan. Claude must verify current source before applying.

### 9.1 `canvas/geometry/GeometryMath.kt` (new)

Pure functions, no Android imports:

```kotlin
fun rotate(p: Pt, pivot: Pt, angleRad: Double): Pt
fun angleOf(v: Pt): Double
fun normalizeAngle(rad: Double): Double                 // [-PI, PI)
fun normalizeDegrees(deg: Double): Double               // [0, 360)
fun projectToInfiniteLine(p: Pt, a: Pt, b: Pt): Pt
fun distanceToSegment(p: Pt, a: Pt, b: Pt): Double      // or delegate to Geometry
fun distanceToCircle(p: Pt, center: Pt, r: Double): Double
fun projectToCircle(p: Pt, center: Pt, r: Double): Pt
fun arcPoints(center: Pt, r: Double, startRad: Double, sweepRad: Double, tolerance: Double): List<Pt>
fun hitCircle(p: Pt, center: Pt, r: Double, tolerance: Double): Boolean
fun intersect? // only if needed
```

Dependencies: `core/geometry/Pt`, `core/geometry/Geometry`, `kotlin.math`. JVM tests.

### 9.2 `canvas/geometry/GeometryInstrument.kt` (new; replaces/extends model)

Proposed fields (keep names compatible with `GeometryGuide` where possible):

```kotlin
class GeometryInstrument(
    val kind: GeometryToolKind,
) {
    var visible: Boolean
    var initialized: Boolean
    var center: Pt
    var angleRad: Double
    var sizePx: Double
    var lockPosition: Boolean
    var lockAngle: Boolean
    var lockSize: Boolean
    var measureAngleRad: Double        // protractor arm, relative/absolute
    var setSquareProfile: SetSquareProfile = SQUARE_45
    var arcStartRad: Double            // compass arm / arc start, if used
}
```

Keep existing methods or adapters:

```kotlin
fun direction(): Pt
fun normal(): Pt
fun radiusHandle(): Pt
fun rotateHandle(): Pt
fun hasRotateHandle(): Boolean
fun hitCenter/hitRadius/hitRotate(...)
fun resizeTo(...)
fun rotateTo(...) // must apply grab offset outside or accept offset
fun placeDefault(...)
fun protractorArc(...)
fun setSquareCorners()
```

If replacing `GeometryGuide`, keep a deprecated/compatibility alias or update all call sites
(`GeometryTools.kt`, `InteractionController`, `InfiniteEditor`, `InfiniteInteraction`,
`CanvasRulerOverlay`, tests).

### 9.3 `canvas/geometry/GeometrySession.kt` (new)

Pure gesture state machine:

```kotlin
enum class GeometryDrag { NONE, MOVE, RESIZE, ROTATE, MEASURE }
enum class GeometryTransform { NONE, TWO_FINGER }

class GeometrySession {
    var active: GeometryInstrument?
    var drag: GeometryDrag
    var transform: GeometryTransform
    private var grabOffset: Pt
    private var rotationGrabOffsetRad: Double
    private var startCenter: Pt
    private var startAngle: Double
    private var startSize: Double
    private var startMeasureAngle: Double
    private var startCentroid: Pt
    private var startFingerAngle: Double
    private var startSpan: Double

    fun down(instruments: List<GeometryInstrument>, v: Pt, density: Double): Boolean
    fun move(v: Pt, density: Double)
    fun beginTwoFinger(a: Pt, b: Pt)
    fun updateTwoFinger(a: Pt, b: Pt)
    fun up()
    fun cancel()
    fun isActive(): Boolean
}
```

`down` hit order: rotate, radius, centre, measuring arm (if present), topmost active guide. It
must set `rotationGrabOffsetRad = instrument.angleRad - angleOf(v - center)` so rotation tracks
the finger. Two-finger transform uses centroid/angle/span and respects locks. This class should
not import Android; tests can drive it.

### 9.4 `canvas/geometry/GeometryPaintModel.kt` (new)

Pure representation of what to draw:

```kotlin
data class GuideLine(val a: Pt, val b: Pt, val widthDp: Double, val accent: Boolean = false)
data class GuideArc(val center: Pt, val radius: Double, val startRad: Double, val sweepRad: Double)
data class GuideTick(val a: Pt, val b: Pt, val major: Boolean)
data class GuideLabel(val text: String, val at: Pt, val sizeDp: Double, val role: LabelRole)
data class GuideHandle(val at: Pt, val kind: HandleKind, val active: Boolean)
class GeometryPaintModel(val lines, arcs, ticks, labels, handles)
```

`build(instrument, dpi, zoom, density, palette)` computes ticks/labels/handles in viewport space.
Both adapters consume this; no duplicated math/labels. Keep arrays over per-point objects where
possible for hot paths.

### 9.5 `canvas/GeometryTools.kt` (existing; replace/augment)

- Move `GeometryToolKind` to `GeometryInstrument.kt` or keep it here and re-export.
- Keep `GeometryGuide` as compatibility facade delegating to `GeometryInstrument` if call sites
  are not all updated in one pass; otherwise update all call sites.
- Preserve ids: `ruler`, `compass`, `protractor`, `set_square`.
- Preserve `fromId`.

### 9.6 `canvas/Ruler.kt` (existing)

- Keep `Ruler` public API and magnet behavior.
- Optionally add `RulerReadout`/`RulerTicks` shared helpers if duplicate tick code becomes a
  problem. Do not replace the infinite-band model.
- Add a shared constant for `RULER_SNAP_DP` and handle hit sizes if both controllers keep
  constants; currently paged and infinite constants differ (`RULER_HANDLE_HIT 24dp` vs 18dp,
  `RULER_BTN_HIT 22dp` vs 12dp, `RULER_STYLUS_EDGE_DP` only on infinite). Harmonize carefully,
  preserving paged feel.

### 9.7 `canvas/InteractionController.kt` (existing)

Update only geometry/ruler sections:

- Replace `geometryGuides`/`activeGuide`/`guideGrabOffset` with `GeometrySession` plus the three
  instruments.
- `toggleGeometryTool` updates instruments, resets active state, requests render.
- `handleGeometryGuideDown` delegates to `GeometrySession.down`.
- `handlePointerDown`: before `beginPinch`, handle second pointer during a guide gesture via
  `session.beginTwoFinger/updateTwoFinger`; clear `activeGuide` when entering pinch.
- `handleMove`: delegate guide move/transform.
- `handlePointerUp`: end session, clear active.
- `drawGeometryGuide`: call `GeometryPaintModel` and draw via `Renderer`.
- `magnetize`: add guide edge/ring snapping if implementing snap; keep ruler behavior.
- For inserted ink: add a helper that creates a `Stroke` in page space and uses `fileStroke` +
  `history.push` (or an existing equivalent) as one undo step. Do not directly mutate pages.
- Keep `drawOverlay` draw order and viewport space.
- No changes to unrelated selection/text/PDF tools.

### 9.8 `ui/InfiniteInteraction.kt` (existing)

Mirror the paged integration:

- Replace guide fields with `GeometrySession`/instruments.
- `handleGuideDown` delegates to session.
- `handlePointerDown`: special-case `GUIDE_*` and guide two-finger transform before pinch;
  clear active guide when pinch begins.
- `handleMove`/`handleUp`: delegate.
- `magnetize`: add guide snapping; keep ruler.
- For inserted ink, use the existing `onCommitStroke` callback (constructor) or a new host
  callback; do not mutate `InfiniteDocument` directly.
- No changes to selection/tape/erase/pan.

### 9.9 `ui/InfiniteEditor.kt` / `ui/Editor.kt` (existing)

- Preserve `geometryVisible(kind)` and `toggleGeometryTool(kind)` signatures.
- Preserve `geometryTick`/`rulerVisible` mirrors.
- If the new model replaces `GeometryGuide`, update constructor/field types only.
- Keep `InfiniteEditor` lazy creation and shared temp-dir behavior.
- Do not add per-editor temp dirs or background loops.

### 9.10 `ui/CanvasRulerOverlay.kt` (existing)

- Consume `GeometryPaintModel` instead of duplicating shape math.
- Add missing Set Square cm labels and Ruler length readout if product requires parity.
- Reuse `Path`/`Paint`/label arrays where possible; avoid `Path()`/`Paint(labelPaint)` per frame.
- Keep `Canvas` non-touchable; input remains in `InfiniteInteraction`.
- Ensure it repaints on `rulerTick`/`geometryTick`.

### 9.11 `ui/GeometryToolsMenu.kt` (existing)

- Keep four toggles and active checks.
- Add optional:
  - reset instrument pose,
  - lock/unlock,
  - set-square profile selection,
  - “insert circle/arc/angle” actions if product requires drawing actions.
- Do not change `ToolbarItem.GEOMETRY_TOOLS` id or default layouts.
- Menu rows should have accessible labels and adequate touch height.

### 9.12 Tests

Add pure tests under `app/src/test/java/com/xnotes/canvas/geometry/` and update existing
`GeometryGuideTest`/`RulerTest` if the model changes.

Required test categories:

- rotation handle grab-offset tracking (angle preserved relative to finger);
- two-finger translation/rotation/scale with locks;
- hit priority and minimum-size overlap;
- projection to ruler/protractor/set-square edges and compass circle;
- angle normalization and protractor readout 0/45/90/135/180;
- set-square 45-45-90 geometry and future 30-60-30/30-60-90 profile;
- arc/circle sampling radius/center accuracy;
- paint model label/tick counts at different zoom levels;
- no model/history mutation on handle drags;
- paged/infinite adapter parity via shared model.

---

## 10. Acceptance Criteria

### Ruler

- The ruler edge remains straight and aligned at 0/45/90/135/180 degrees.
- A stroke drawn within the 12dp snap band projects to the near edge within 0.5 device px.
- A stroke does not cross the ruler body while snapped.
- Length readout matches `RulerMath.viewportLenToCm` within 0.05 cm at zoom 0.5/1/4.
- Rotation handles track the finger; position/angle locks remain effective.
- Two-finger transform works on both surfaces.
- Ruler does not consume normal drawing outside the body/handles.

### Compass

- Center and radius are mathematically correct: every sampled point is `r ± 0.01 px` from center.
- Radius handle changes radius without moving center; radius readout matches content conversion.
- Rotate grip (if added) tracks the finger with no jump.
- Two-finger move/resize/rotate works without starting a canvas pinch.
- When snap is enabled, a pen stroke near the ring follows the circle; handle manipulation creates
  no ink.
- No filled disc obscures content unless explicitly enabled.

### Protractor

- Arc is a true semicircle (all points `r ± 0.01 px` from center).
- Tick marks are at 5° intervals; labels at 30°; 0/180 align with the baseline.
- Measuring arm tracks the finger; readout is within 0.5° of the expected angle.
- Rotation handle tracks the finger (no jump).
- Two-finger transform works.
- Drawing near baseline/arm snaps within tolerance; handle manipulation creates no ink.

### Set Square

- Default profile has angles 90°/45°/45° and edge ratios `1:1:sqrt(2)` within 1e-6.
- Optional 30-60-90 profile has angles 90°/60°/30° and ratios `1:sqrt(3):2` within 1e-6.
- Edge lengths/ticks are correct in content cm at the current zoom.
- All three edges snap drawing within 12dp; handle manipulation creates no ink.
- Rotate handle tracks the finger; two-finger transform works.

### Shared/integration

- Both paged and infinite surfaces show the same geometry and labels (modulo deliberate surface
  styling); no missing Set Square labels/Ruler readout.
- No new ink/history entry is created by moving/rotating/resizing any instrument.
- Normal pen, finger, eraser, palm, pan, pinch, selection and Input Customization behavior is
  unchanged outside guide handles.
- No per-frame `Path`/`ArrayList`/label allocation in idle frames; drag allocations are bounded.
- `GeometryToolsButton` and the four menu entries still work; `ToolbarItem.GEOMETRY_TOOLS` id
  remains `"ruler"`.
- `:app:testDebugUnitTest` and `:app:assembleDebug` pass.
- Manual device tests on target low-end hardware show no noticeable latency or GC jank.

---

## 11. Testing Plan

### JVM/unit tests

Run via the documented Windows workflow:

```bat
gradlew.bat :app:testDebugUnitTest --tests "com.xnotes.canvas.*"
gradlew.bat :app:testDebugUnitTest --tests "com.xnotes.canvas.geometry.*"
```

Cover:

- `GeometryMathTest`: rotation, normalization, projection, circle/arc sampling, hit tests.
- `GeometrySessionTest`: down/move/up, handle priority, grab offset, locks, two-finger transform.
- `GeometryPaintModelTest`: tick/label counts at high/low zoom, label fitting, handle positions.
- Existing `GeometryGuideTest`/`RulerTest`: keep/update as needed.
- Regression: `ToolbarLayoutTest` (persisted geometry id), `ToolsTest`, input tests.

### Build

```bat
gradlew.bat :app:testDebugUnitTest :app:assembleDebug --offline --console=plain
```

### Manual/device tests

- Paged note and infinite canvas.
- At 0°/45°/90°/135°/180°, and at zoom 0.5x/1x/4x.
- Finger and stylus; handle hits at 10dp/12dp edge cases.
- Two-finger transform; second pointer during guide drag must not pinch.
- Draw along Ruler/Protractor/Set Square edges and compass ring; confirm no accidental ink when
  manipulating handles.
- Eraser, pan, pinch, selection, tape, insert space, text, PDF markup while guides are visible.
- Input Customization enabled with Write/Pan/Erase/Alt-Write signatures; palm contact.
- Low-end 2 GB/4K display: smooth drag/rotate, no GC stutter, no jank while drawing near guides.
- Process death/reopen: confirm intended transient/persistent behavior.
- Regression on API 26+ and, if supported, Android 6/7.

**UNVERIFIED:** No device/emulator was available; all current behavior above is code-derived.

---

## 12. Claude-Specific Implementation Instructions

1. Read `AGENTS.md` and this document before touching code.
2. Verify every referenced symbol/path against the current repository. Do not trust old snippets;
   this handoff describes the working tree at `772ede8c`/`1cc5ce9d` and may become stale.
3. Preserve unrelated work; do not reset/checkout files or rewrite `Editor.kt` /
   `InfiniteEditor.kt` wholesale.
4. Implement geometry as isolated components under `canvas/geometry/` with pure Kotlin models,
   math, gesture state and paint model.
5. Reuse XNotes canvas/input/rendering architecture; do not introduce a second input pipeline.
6. Avoid unnecessary changes to editor architecture; preserve `geometryVisible`/
   `toggleGeometryTool`, `geometryTick`, toolbar item dispatch, and both surfaces.
7. Preserve `ToolbarItem.GEOMETRY_TOOLS` persisted id `"ruler"` and all existing settings/ids.
8. Support both paged and infinite surfaces from the same geometry/math/session code.
9. Add/replace unit tests for every mathematical and interaction invariant above.
10. Run the documented build and test workflow; do not claim device testing without a device.
11. Update `docs/architecture/tools-toolbar-geometry.md` (and this handoff if the design changes)
    after implementation.
12. Report every changed file, tests run/results, and remaining limitations/uncertainties.

Do not implement a new `Tool` enum or a new persisted geometry settings format without a
product decision. Do not change unrelated toolbar items, drawing tools, or input customization.

---

## 13. Open Questions / Uncertainty

- **UNVERIFIED:** Actual visual/hit quality on target 2 GB interactive displays; no device tests.
- **UNVERIFIED:** Whether the current rotation-handle jump is as severe on a physical device as
  the code logic implies (logic is confirmed; UX severity is unverified).
- **UNVERIFIED:** Whether a screen-fixed guide is the desired product model versus content-pinned
  guides that zoom/pan with the page.
- **UNVERIFIED:** Exact desired drawing action for Compass/Protractor/Set Square: freehand snap
  only vs. explicit “insert circle/arc/angle” actions. This handoff recommends supporting both
  where practical, with snap as the minimum.
- **UNVERIFIED:** Whether Geometry Tools should become a modal `Tool`/active instrument or remain
  visibility toggles. The current architecture is toggle-based; changing it is a larger product
  decision.
- **UNVERIFIED:** Whether guide state should persist per note/app. Current state is transient.
- **UNVERIFIED:** Input Customization precedence when a classified Pan/Erase starts on a guide
  handle; preserve existing behavior unless product decides otherwise.
- **UNVERIFIED:** Performance impact of a shared paint model on low-end devices; profile after
  implementation.

---

## 14. Key Code Snippets (Current)

### 14.1 Finite guide model and rotate bug

`canvas/GeometryTools.kt`:

```kotlin
fun rotateHandle(): Pt = when (kind) {
    GeometryToolKind.COMPASS -> center - direction() * (sizePx * 0.86)
    GeometryToolKind.PROTRACTOR -> center + normal() * (sizePx * 0.55)
    GeometryToolKind.SET_SQUARE -> center - direction() * (sizePx * 0.45) - normal() * (sizePx * 0.25)
    GeometryToolKind.RULER -> center
}

fun hasRotateHandle(): Boolean = kind != GeometryToolKind.COMPASS

fun resizeTo(v: Pt, minPx: Double, maxPx: Double) {
    sizePx = v.distanceTo(center).coerceIn(minPx, maxPx)
}

fun rotateTo(v: Pt) {
    val d = v - center
    if (d.length() < 1e-3) return
    angleRad = atan2(d.y, d.x)
}
```

The `rotateTo` offset bug is the most important confirmed geometry defect.

### 14.2 Paged guide touch handling

`canvas/InteractionController.kt`:

```kotlin
private fun handleGeometryGuideDown(v: Pt, density: Double): Boolean {
    for (g in geometryGuides) {
        if (!g.visible) continue
        if (g.hitRotate(v, density)) { activeGuide = g; mode = PointerMode.GUIDE_ROTATE; ... }
        if (g.hitRadius(v, density)) { activeGuide = g; mode = PointerMode.GUIDE_RESIZE; ... }
        if (g.hitCenter(v, density)) { activeGuide = g; guideGrabOffset = g.center - v; mode = PointerMode.GUIDE_MOVE; ... }
    }
    return false
}
```

`handlePointerDown` currently special-cases `RULER_MOVE` for two fingers, but not `GUIDE_*`; it
falls through to `beginPinch(e)`.

### 14.3 Infinite guide touch handling

`ui/InfiniteInteraction.kt`:

```kotlin
private fun handleGuideDown(vx: Double, vy: Double): Boolean { ... same order ... }

private fun updateGuideMove(v: Pt) { activeGuide?.center = v + guideGrabOffset; onRulerChanged(); requestRender() }
private fun updateGuideResize(v: Pt) { ... resizeTo(...) ... }
private fun updateGuideRotate(v: Pt) { activeGuide?.rotateTo(v) ... }
```

`handlePointerDown` special-cases only `RULER_MOVE`/`RULER_ROTATE`, not `GUIDE_*`.

### 14.4 Infinite guide rendering

`ui/CanvasRulerOverlay.kt` draws Compose Canvas guides, including:

```kotlin
GeometryToolKind.COMPASS -> drawCircle(body, r.toFloat(), c); drawCircle(edge, ...); drawLine(accent, ...)
GeometryToolKind.PROTRACTOR -> arc Path + ticks + labels
GeometryToolKind.SET_SQUARE -> triangle Path + leg ticks (no cm labels)
```

The paged renderer (`InteractionController.drawGeometryGuide`) has separate equivalent code; this
is the duplication/drift risk.

---

## 15. Summary for Claude

Implement the replacement around three principles:

1. **One pure geometry core** (`GeometryInstrument` + `GeometryMath` + `GeometrySession`) shared by
   paged and infinite.
2. **One paint model** consumed by thin `Renderer` and Compose adapters; never duplicate labels,
   tick math, or handle positions.
3. **Preserve the existing toolbar/menu/integration contract** (`ToolbarItem.GEOMETRY_TOOLS` id
   `"ruler"`, `geometryVisible`/`toggleGeometryTool`, `geometryTick`, no new `Tool` or settings
   format unless explicitly decided).

Do not port the current finite-guide rotation behavior. Fix the grab-offset math, add two-finger
transforms, and make Compass/Protractor/Set Square genuinely functional with snapping/measurement
and, where required, explicit geometry insertion through existing stroke/history APIs.


---

## 16. Implementation Status (after handoff)

Implemented in the working tree:

- Shared pure geometry core under `app/src/main/java/com/xnotes/canvas/geometry/`:
  `GeometryMath.kt`, `GeometrySession.kt`, `GeometryPaintModel.kt`.
- `GeometryGuide` now owns rotation grab-offset tracking, a protractor measuring arm and readout,
  set-square profiles (45-45-90 and 30-60-90), locks, and edge/ring snap projection.
- Paged and infinite interactions both use `GeometrySession`; `GUIDE_MEASURE` and
  `GUIDE_TRANSFORM` modes were added.
- Both surfaces rasterise the same `GeometryPaintModel`, removing the paged/infinite label and tick
  drift (including set-square cm labels and hypotenuse ticks).
- Both surfaces support two-finger guide transforms and a two-finger ruler transform; the infinite
  ruler now shows the live snap-length readout.
- A 12 dp finite-guide magnet projects pen samples onto the compass ring, protractor baseline/arm,
  and all three set-square edges. The ruler magnet is tried first and stays sticky.
- New JVM tests: `GeometryMathTest`, `GeometrySessionTest`, `GeometryPaintModelTest`; existing
  `GeometryGuideTest` was updated.

Not implemented (kept as follow-up because it needs a product decision or new stroke-creation UX):

- Explicit "insert circle/arc/angle" actions. Snapping is the current drawing integration.
- Menu affordances for reset/profile/lock. Profiles and locks exist on the model only.
- Persistence of guide pose/visibility. It remains transient runtime state.
- Device profiling on low-end hardware; only JVM unit tests and `assembleDebug` were run.


### Targeted follow-up fixes

- Finite instruments now block ink through their actual body shape: protractor half-disc,
  set-square triangle, and compass centre/arm. The compass transparent disc remains drawable; its
  circumference, the protractor baseline/arm, and set-square edges remain snap edges. Engagement is
  sticky per feature like the ruler.
- Compass gained a live centimetre radius label using `RulerMath.viewportLenToCm`.
- Set-square tick lengths, fonts, label offsets and angle markings now scale with the triangle;
  graduation intervals are chosen from the triangle size, labels sit outside the edges, and text
  has readable clamps. Both 45-45-90 and 30-60-90 profiles use the same logic.


### Strict body protection and compass drawing

- Finite guides now clip each whole stroke segment (not just pointer samples) against their actual
  convex body: protractor half-disc, set-square triangle, and compass centre/arm capsule. The
  compass ring and instrument edges remain drawing/snap edges.
- The compass exposes three grips: centre/pivot, radius/resize, and pencil tip. Dragging the pencil
  tip sweeps around the fixed center at a constant radius and generates smooth angle samples via
  `CompassDrawing`; each surface builds one normal `Stroke` and commits it through the existing
  undo/persistence path.
- `CompassDrawing` locks sweep direction, clamps to one full turn, handles fast movement with
  intermediate samples, and aborts on cancellation without committing.
