# Settings, Persistence and Migrations

Status: **Verified** against `settings/*`, `platform/JsonStore.kt`, `platform/SessionStore.kt`,
`platform/CanvasSessionStore.kt`, `platform/ViewStateStore.kt`, `platform/ViewSettingsJson.kt`,
`format/DocumentCodec.kt`, `format/CanvasCodec.kt`, `app/proguard-rules.pro`.

## Storage locations

All paths are under the app's private `filesDir` / `cacheDir`, not a database.

| Data | Class / file | Location |
|---|---|---|
| App settings | `SettingsRepository` via `JsonStore.settings` | `config/settings.json` |
| Per-note view state | `ViewStateStore` via `JsonStore.viewStates` | `config/view_states.json` |
| Paged working session | `SessionStore` | `session/document.xnote`, `session/session.json` (secondary: `session-b/`) |
| Canvas working session | `CanvasSessionStore` | `session/canvas.xcanvas`, `session/canvas-session.json` |
| Note format | `DocumentCodec` | `.xnote` ZIP bundle |
| Canvas format | `CanvasCodec` | `.xcanvas` ZIP bundle |
| Created/audio/meta caches | `JsonStore` | `config/created_times.json`, `config/audio_positions.json`, `config/doc_meta.json` |
| PDF/image/save/batch temps | `Editor` temp dirs | `filesDir/pdfsrc`, `filesDir/noteimg`, `filesDir/savetmp`, `filesDir/batchpdf` |

Temp dirs are **purged by the primary `Editor` constructor**. Do not create another object that
purges the same dirs while a note is open. `InfiniteEditor` deliberately creates none.

## Settings model

`Settings` (`settings/Settings.kt`) is the persistent root. Top-level JSON keys include:

```text
tools, toolbar_colors, toolbar_colors_light, toolbar_color_count,
toolbar_layout, canvas_toolbar_layout, canvas_compact_toolbar_layout, compact_toolbar_layout,
active_color, last_tool, recent_colors, swatches,
browse_root, start_on_home, sidebar_visible, backstage_rail, pinned_folders,
explorer_view, folder_views, recent_docs, last_folder, render_scale,
new_note_style, new_note_flow, new_canvas_background, new_table,
prefs, view_defaults, finger_draw_auto_checked
```

`Settings.configFor(tool)` merges saved `tools[tool]` with `ToolDefaults.configFor(tool)`.

`Preferences` (`settings/Preferences.kt`) is nested under `prefs`. It carries UI/appearance,
page/new-note defaults, input customization, tool-button mappings, zoom limits, cache size,
front-buffer switch, explorer/sidebar settings, markdown/slash input, trash and PDF export flags.
The **UI** for the Input and Fonts preference groups has been removed, but their settings keys and
runtime behaviour remain; Input Customization's own panel is still reachable from the toolbar.
The Preferences pane uses a two-pane layout (category rail + section scroll) where every section is
a soft-cornered card, with switch rows, segmented controls and value sliders. The backstage sidebar,
collapsed rail and drawer are narrower and use the same soft-cornered card surface as the section
boxes. The app resolves English resources and LTR layout
regardless of the device locale (Arabic or any other language), and the Chinese translation resource
folder has been removed.

Out-of-box defaults now include: a **floating compact toolbar** at 70% full/short scale, **two**
toolbar colours, **landscape** new-page orientation, **front buffering disabled**, a plain pen
(neon is reserved for disappearing ink), and **no pattern** on a new infinite canvas.
The exact keys are the `put("...")` names in `Preferences.toJson()` / `fromJson()`; examples:

- `page_color`, `default_template`, `default_page_size`, `new_note_name_template`
- `input_customization`, `finger_draws`, `pen_button_tool`, tap/stylus-button actions
- `max_cache_resolution`, `disable_front_buffering`, `canvas_min/max_zoom_percent`
- `toolbar_position/size/floating/state/anchor_x/anchor_y/short/full_scale`
- `ui_appearance`, `material_*`, `corner_style`, `toolbar_*`
- `live code language: last_code_language` (custom code-theme/default-language keys were removed)

`ToolConfig` is nested under `tools.<tool-id>`. Serialized keys include `base_width`,
`pressure_enabled`, `pressure_min_factor`, `direction_strength`, `rgba`, `neon`,
`neon_strength`, `dash_length`, `dash_gap`, `erase_mode`, `markup_mode`, `tape_mode`,
`stabilize*`, etc. New fields must be appended **after `rgba`** to keep the positional
constructor stable. Older saved pen configs normalise `pressure_min_factor` to `1.0`
(sensitivity 0); neon's factory intensity is `0.8`.

`ViewSettings` is nested under `view_defaults`; per-note `ViewOverrides` are stored in
`ViewStateStore` and `SessionStore` sidecars. Keys: `mode`, `verticalScroll`, `freeMovement`,
`contrast`, `invert`, `brightness`, `sepia`, `multiply`, `screen`, `keepImages`, `rotation`,
`scrollbar`. Nullable overrides omit missing keys so they inherit.

## Persisted toolbar ids

`ToolbarItem` ids are documented in
[`tools-toolbar-geometry.md`](tools-toolbar-geometry.md). Critical rules:

- `ToolbarItem.GEOMETRY_TOOLS` keeps id **`ruler`** for old layouts.
- `ToolbarItem.SECOND_COLOR` uses id **`second_color`**.
- Tool ids in `Tool` are persisted separately (`pen`, `ballpoint`, ...).
- `ToolbarLayout` is stored as `{ "sections": [ [ { "id": ..., "visible": ... } ] ] }`.
- Unknown ids are dropped; missing known items are appended/migrated through
  `ToolbarLayout.fromRaw` and `INSERT_AFTER`.

## Fresh install vs existing user

`Settings.fromJson(JSONObject())` is the fresh-install path (`JsonStore.read()` returns an empty
object when no settings file exists). Current product defaults include:

- `ViewSettings.scrollbar = true` (`ViewSettingsJson.write` always writes the field; an old file
  without the key reads as `false`, preserving a hidden scrollbar).
- `Preferences.pageColor = Rgba(255, 255, 255, 255)`; a stored `page_color: null` still means
  "follow the theme paper".
- `Settings.newNoteStyle = PageStyle()` (empty ⇒ template resolves to `PageTemplates.NONE`).
- Fresh installs get `Tool.PEN` with `neon = true` (the "magic pen" default). This is applied only
  when the settings JSON is completely empty; any existing settings file keeps its own tool configs.

Do not implement a new default by changing the meaning of an existing missing key. Distinguish:

- **missing key** in a non-empty file: legacy/upgrade semantics,
- **explicit null** (where nullable): user chose the inherited/default value,
- **empty settings object**: first launch.

## Migration rules

- Every persisted enum matches by explicit `id`, not `Enum.name()` (except `PageSize` fallback).
  Keep ids stable; `app/proguard-rules.pro` keeps `com.xnotes.core.**` enums for this reason.
- `ToolbarLayout`: rename an id only with a migration in `ToolbarItem.fromId`/`fromRaw`.
- `ToolConfig`: new fields after `rgba`; missing fields fall back to tool defaults.
- `Preferences` / `Settings`: forgiving `fromJson` must keep old files readable. Existing examples:
  legacy material seeds (`material_seed`, `material_dual_tone`, `accent_color`), legacy view
  defaults (`pdf_dark_mode`, `pdf_keep_image_colors`), legacy toolbar colour presets.
- `.xnote`: format `"xnote"`, `VERSION = 1`, `WRITER = 67`. Writer version gates conventions:
  sample simplification since writer 43; pages own template settings since writer 67. Unknown item
  kinds are skipped; missing fields take model defaults; asset entries from newer versions are
  skipped, not buffered.
- `.xcanvas`: format `"xcanvas"`, `VERSION = 1`, `WRITER = 47`; same forgiving/unknown-item policy.
- Session sidecars are best-effort: a corrupt session restores nothing rather than blocking launch.
- Settings backup (`settings/SettingsBackup.kt`) writes a portable settings JSON and merges per key.
  `DEVICE_SETTINGS`/`DEVICE_PREFS` are device-local (folder URIs, recents, temp/performance paths).
  When adding a device-local key, add it to the correct exclusion set.

## Removed feature note

The Preferences "Code highlighting" section (custom Helix code theme import/reset and default code
language) was removed. Syntax highlighting itself remains for code blocks via `TreeSitterHighlighter`
and the format bar's language picker. Old `code_theme_path` / `code_theme_name` /
`default_code_language` keys are ignored; do not reintroduce them without a migration.

## Regression risks

- Forgetting a device-local key in `SettingsBackup` leaks a path/URI across devices.
- Reusing or renaming a persisted id without migration silently loses user configuration.
- Writing new defaults into existing users' JSON resets customisation.
- Changing `cacheGen`/`bgGen` semantics or `ViewSettingsJson` defaults can cause stale caches or
  resurrect hidden UI.
- `.xnote` and `.xcanvas` are user data: keep unknown fields/items readable and never break the
  documented writer-version conventions.
