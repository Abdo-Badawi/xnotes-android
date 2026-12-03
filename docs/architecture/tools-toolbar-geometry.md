# Tools, Toolbar and Geometry Guides

Status: **Verified** against `core/tools/Tool.kt`, `core/tools/ToolConfig.kt`,
`core/tools/ToolbarLayout.kt`, `ui/Toolbar.kt`, `ui/InfiniteToolbar.kt`,
`ui/ToolbarCustomizer.kt`, `ui/Popups.kt`, `canvas/Ruler.kt`, `canvas/GeometryTools.kt`,
`ui/GeometryToolsMenu.kt`, and both interaction controllers.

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

## Toolbar model and persistence

`ToolbarItem` (`core/tools/ToolbarLayout.kt`) is an atomic movable/hideable toolbar element.
Current persisted ids:

```text
home, title, sidebar, pen, ballpoint, dashed, calligraphy, speed, taper, highlighter,
eraser, clear_writings, pan, select, lasso, screenshot, wand, tape, shape, ruler,
text, text_box, calculator, markup, image, undo, redo, page_nav, styles, margins,
view, zoom, fit, zoom_lock, fullscreen, colors, second_color, waypoints, minimap,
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
- `COMPACT_DEFAULT` — paged floating short row; five visible, every other `NOTE_ITEMS` entry
  hidden but offered.
- `CANVAS_DEFAULT` — full infinite bar.
- `CANVAS_COMPACT_DEFAULT` — infinite short row; canvas-added items hidden until enabled.

`NOTE_ITEMS` and `CANVAS_ITEMS` are the allowed sets per surface. A layout from the other surface
is dropped rather than drawn as a dead chip.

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
- Shared visual pieces: `ToolbarIcon`, `ToolButton`, `Separator`, `ToolbarFrame`,
  `ThreeStateToolbar`, `Tooltip`, `LocalBar`/`LocalToolbarLook`.
- The armed tool glides via `ToolGlide`/`toolGlide`; tool buttons report centers.

`SECOND_COLOR` is rendered only when
`preferences.inputCustomization.altColorEnabled`; its placement/visibility still comes from the
layout. It opens the same `ColorPickerPopup` as before.

## Geometry tools

The standalone Ruler button is now the **Geometry Tools** menu.

- `ui/GeometryToolsMenu.kt` (`GeometryToolsButton`) opens a `DropdownMenu` with four rows.
- `canvas/GeometryTools.kt`:
  - `GeometryToolKind` ids: `ruler`, `compass`, `protractor`, `set_square`.
  - `GeometryGuide` is a finite screen-space guide with `center`, `angleRad`, `sizePx`.
    - compass: radius = size,
    - protractor: radius = size, half-circle arc,
    - set square: right angle at center, legs along direction/normal.
  - Handles: center (move), radius (resize), rotate (except compass). Only handles take touches,
    never the guide body, so writing over a guide still draws.
- `canvas/Ruler.kt` remains the infinite-band straightedge with magnetic edge snapping, position
  and angle locks, rotation handles and cm/mm graduations.
- Paged rendering/input: `InteractionController.drawGeometryGuide`, `handleGeometryGuideDown`,
  `PointerMode.GUIDE_MOVE/RESIZE/ROTATE`; the ruler keeps its original `RULER_*` modes and magnet.
- Infinite rendering/input: `ui/CanvasRulerOverlay.kt` draws guides, `InfiniteInteraction`
  handles the same guide modes; `InfiniteEditor` owns `compass`/`protractor`/`setSquare`.
- Menu and toolbar active state are refreshed through `Editor.geometryTick` /
  `InfiniteEditor.geometryTick`.

Tests: `canvas/RulerTest.kt`, `canvas/GeometryGuideTest.kt`.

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
2. Extend `GeometryGuide` geometry/handles and `placeDefault`.
3. Add rendering in `InteractionController.drawGeometryGuide` and
   `CanvasRulerOverlay.drawGeometryGuide`.
4. Wire `Editor.geometryVisible/toggleGeometryTool` and
   `InfiniteEditor.geometryVisible/toggleGeometryTool`.
5. Add JVM tests for hit-testing/geometry under `canvas/GeometryGuideTest.kt`.

## Regression risks

- Renaming a persisted id silently loses user toolbar/concept state.
- A paged-only change must be mirrored on the infinite canvas when the same tool exists there.
- Geometry guides must not consume body touches; only handles should intercept.
- The ruler's magnet and lock semantics are separate from finite guides; don't replace them with
  `GeometryGuide`.
- Popups hold edited state locally and push through the `Editor`; bypassing that can desync the
  toolbar/undo/settings.
