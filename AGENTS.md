# AGENTS.md — xnotes Android

Project root: `/mnt/d/xnotes/v1/xnotes-android` (Windows drive accessed from WSL).
Package: `com.xnotes`. Version: `0.9.9` (versionCode 70). Read this file first every session.

## Session workflow

1. Read this `AGENTS.md` before exploring or editing.
2. Use `docs/architecture/` and `docs/development/` for established architecture; do not re-explore
   the whole codebase for every task.
3. Inspect only the implementation files relevant to the current task. Explore wider only when the
   docs are insufficient or the area is uncertain.
4. Verify any claim against source when there is doubt. Never present assumptions as facts.
5. After an architectural decision or major implementation change, update the matching doc under
   `docs/` and this file if workflow/constraints changed.
6. Check `git status` before editing: the working tree may already contain uncommitted work.

Detailed docs:

- `docs/architecture/README.md` — subsystem index.
- `docs/architecture/app-shell-and-editors.md` — activity, Compose shell, paged/infinite editors.
- `docs/architecture/paged-canvas-and-pdf.md` — pages, caches, PDFium/PDFBox, export.
- `docs/architecture/ink-and-input.md` — touch, provisional strokes, wet ink, stroke commit.
- `docs/architecture/infinite-canvas.md` — GL canvas, mesh pipeline, viewport, scene.
- `docs/architecture/tools-toolbar-geometry.md` — tools, toolbar ids, ruler/geometry guides.
- `docs/architecture/text-templates-media.md` — typed flow, templates, images, audio.
- `docs/architecture/settings-and-persistence.md` — settings JSON, ids, migrations, formats.
- `docs/architecture/performance-and-memory.md` — threads, caps, low-end constraints.
- `docs/development/build-test-and-debug.md` — commands, logs, lint, install, release.
- `docs/development/where-to-change-what.md` — task-to-file map.
- `docs/development/known-issues-and-risks.md` — verified vs historical issues.

## Project overview

Handwriting-first PDF/notes app with two document types sharing ink, tools and history:

- **Paged note** (`.xnote`): `ui/Editor.kt`, `canvas/CanvasView.kt`,
  `canvas/InteractionController.kt`, `canvas/CanvasState.kt`, `platform/PdfSource.kt`.
- **Infinite canvas** (`.xcanvas`): `ui/InfiniteEditor.kt`, `ui/InfiniteInteraction.kt`,
  `gl/InfiniteCanvasView.kt`, `gl/CanvasScene.kt`, `core/infinite/*`.

Entry point: `EditorActivity` (single activity). Compose shell hosts a backstage/explorer plus
editor panes; each pane embeds a custom canvas surface with Compose overlays.

## Stack

- Kotlin, Android SDK 26–36, Jetpack Compose (BOM from `gradle/libs.versions.toml`), Material 3.
- Paged canvas: custom `View` + Skia `AndroidRenderer`; optional GL front-buffer pad for wet ink.
- Infinite canvas: GLES 3.0, tessellated geometry, persistent GL buffers.
- PDF: vendored PDFium (`app/src/main/cpp/pdfium`) on one priority thread; PdfBox-Android for import
  helpers/export.
- Persistence: ZIP `.xnote`/`.xcanvas` bundles plus JSON settings/session stores.
- Toolchain: JDK 17, AGP 8.13.2, Kotlin 2.2.21, Gradle 8.13, NDK `27.0.12077973`, CMake 3.22.1.

## Build and test

The Gradle/SDK/JDK setup is the Windows toolchain even when editing from WSL. Do **not** run
`./gradlew` from WSL. Use:

```bash
cd /mnt/d/xnotes/v1/xnotes-android
cmd.exe /c "gradlew.bat :app:testDebugUnitTest :app:assembleDebug --offline --console=plain"
```

Single test from a Windows shell (or wrap with `cmd.exe /c`):

```bat
gradlew.bat :app:testDebugUnitTest --tests "com.xnotes.canvas.RulerTest"
```

- No instrumentation tests (`app/src/androidTest` absent); JVM unit tests + `assembleDebug` are the
  gate.
- `--offline` works from the local cache; omit only when adding dependencies.
- `:app:lintDebug` currently fails on a large pre-existing backlog; do not treat that as your
  regression unless lint is the task.
- Debug APK: `app/build/outputs/apk/debug/app-debug.apk`, application id `com.xnotes.debug`.

## Hard rules

- The app is English-only and always LTR for now. Do not add translated resources or enable RTL until
  the canvas has an RTL layout; `EditorActivity` forces the English/LTR configuration.

- Keep `com.xnotes.core/**` Android-free; that is what keeps JVM tests fast.
- Preserve persisted ids. `ToolbarItem`/`Tool` ids are user data; never rename without a migration.
  `ToolbarItem.GEOMETRY_TOOLS` deliberately keeps id `ruler`.
- Preserve missing-key semantics in settings. Distinguish fresh/empty settings from an existing file
  that intentionally lacks a key; do not overwrite existing users' defaults.
- Never rename/reuse keys in `.xnote`/`.xcanvas` or persisted enums without backward-compatible
  parsing.
- Some sources are CRLF (see `docs/development/build-test-and-debug.md`); preserve their line
  endings or diffs become whole-file noise.
- Release builds are F-Droid reproducible: don’t casually change signing, dependency-info,
  baseline-profile disabling, packaging, or R8/ProGuard keeps.
- Do not add blocking PDFium/PDFBox work to the UI thread; all PDFium work goes through
  `PdfiumThread` + `CancelToken`.
- Do not mutate `CanvasState` cache maps or `InfiniteDocument` from worker/GL threads; publish
  snapshots or queue edits.
- Do not recycle `RasterSurface`s on eviction; GC owns them once references drop.

## Performance constraints

Target low-end interactive displays (2 GB RAM class) and older Android versions.

- Avoid per-frame allocations in `CanvasView.onDraw`, `CanvasScene`, shaders and touch handlers;
  reuse paints/scratch buffers.
- Do not add whole-page bitmaps, full-resolution layers, or unbounded caches without a cap and a
  trim path. Page caches are capped by `maxCachePx` (default 2048); past it the sharp viewport is
  used.
- Keep speculative PDF work cancellable and below visible/interactive priorities.
- Preserve `CanvasState.trimMemoryCaches()` and `PdfiumDocument.trimAll()` paths.
- Prefer target-size thumbnails; never render full pages for lists.
- Verify both appearances of shared behaviour: paged and infinite canvas.

## Critical areas — modify carefully

- `EditorActivity.dispatchTouchEvent` + `InteractionController` + `InputTouchRewriter` +
  `StylusButtons`: provisional/palm/stylus classification is device-sensitive.
- `CanvasState` cache generations (`cacheGen`/`bgGen`/`sharpGen`), `InkGrid`, `WetInkCache`,
  `FrontInk`: live/settled ink parity, no blink/double edge.
- `core/infinite/StrokeTessellator`/`ItemMesher`/`CanvasScene`/`GeometryStore`: composite passes,
  GL context loss, chunked coordinates.
- `ToolbarLayout.fromRaw`/`INSERT_AFTER` and `Settings.fromJson`: persisted layout/settings
  compatibility.
- `DocumentCodec`/`CanvasCodec` and `app/proguard-rules.pro`: user-data compatibility and F-Droid
  reproducibility.
- Geometry guides: only handles take touches; body must remain drawable-over.

## Documentation/status rule

`PROJECT_STATE.md` and `docs/phase-*` are historical handoffs/audits. They may be stale; verify
against current code. Current architecture lives in `docs/architecture/`. Mark uncertain claims as
open questions, not facts.

## Documentation Maintenance Rules

Documentation is part of the project and must stay synchronized with the actual source code.

For every task that changes application source code, architecture, behavior, configuration, dependencies, settings, persistence, rendering, input handling, or build workflows:

1. Before making changes, read the relevant documentation under `docs/architecture/` and `docs/development/`.
2. Identify which documentation files may become outdated because of the planned changes.
3. After implementation, update every affected documentation file to accurately reflect the new behavior and architecture.
4. Update `docs/architecture/README.md`, `docs/development/README.md`, or `docs/development/where-to-change-what.md` when their indexes or file mappings become outdated.
5. Update the root `AGENTS.md` only when a project-wide rule, workflow, constraint, or important architectural fact changes. Keep it concise.
6. Never update documentation with assumptions. Verify every documented technical detail against the actual implementation.
7. Do not rewrite unrelated documentation or make unnecessary documentation changes.
8. If no documentation update is needed, explicitly state why in the final report.

### Task Completion Requirements

Before declaring a task complete, report:
- Application files changed.
- Documentation files changed.
- Important architectural or behavioral changes documented.
- Tests and build verification performed.
- Any documentation that remains outdated or any details that could not be verified.

A task that requires documentation updates is not complete until those updates have been made and verified.

