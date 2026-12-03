# App Shell and Editors

Status: **Verified** against `EditorActivity.kt`, `ui/Editor.kt`, `ui/InfiniteEditor.kt`,
`canvas/CanvasView.kt`, `gl/InfiniteCanvasView.kt`, `EditorActivity.kt` composables.

## Entry point

`com.xnotes.EditorActivity` (`app/src/main/java/com/xnotes/EditorActivity.kt`) is the only activity
declared in `AndroidManifest.xml`.

Startup:

1. `onCreate` initialises `FontCatalog`, `TemplateLibrary`, `AudioPlayback`, `AudioRecording`.
2. The launch theme is replaced with `Theme_Xnotes`; fullscreen is applied provisionally.
3. A PDF/markdown `VIEW`/`SEND` intent is captured once (`pendingImport`), not again on recreation.
4. `RetiredEditors.inProcess.await()` lets a previous editor finish background saves, then Compose
   content is installed.
5. `compose()` creates one `Editor`, restores the saved session off the main thread, prewarms the
   backstage, and shows `PixoraSplash` until the first frame is ready.

Hardware stylus-button keys and volume keys are handled in `EditorActivity.dispatchKeyEvent` and
forwarded to the focused pane (`editor.active`).

## Compose shell

The shell is in `EditorActivity.kt`:

- `EditorScreen(...)` — activity-level composition: backstage, note stack, SAF launchers, export
  dialogs, snackbar, and split-pane arrangement.
- `EditorPane(...)` — one pane; installs focus handling, the toolbar, the canvas `AndroidView`,
  and all floating Compose overlays.
- `Backstage` / `BackstageContent` / `BackstageMain` (`ui/Backstage.kt`) — home/explorer/preferences
  root. The editor is pushed on top only while `Editor.noteOpen`.
- `SplitDivider` — draggable seam between two panes.

The backstage is the root. Opening a note or canvas sets `noteOpen`; closing returns to backstage.

## Editor objects

`ui/Editor.kt` (`class Editor`) is the paged-note orchestrator. It owns or wires:

- `CanvasState` — layout, viewport, page caches.
- `History` — undo/redo command stack.
- `CanvasView` — the paged canvas `View`.
- `GlWetPad` — optional front-buffer surface for wet ink.
- `surfaces` (`FrameLayout`) — `CanvasView` plus `GlWetPad`, handed to Compose via `AndroidView`.
- `InteractionController` — all paged pointer/gesture logic.
- `FrontInk` — decides wet ink on the pad versus the ordinary canvas path.
- `DocumentCodec`, `CanvasCodec` — `.xnote` and `.xcanvas` read/write.
- `PdfSource` — the open note's PDFium-backed source.
- `FlowLayout` / `FlowTextController` — typed text and inline editing.
- `SessionStore`, `CanvasSessionStore`, `ViewStateStore` — working-session and per-note view state.
- `SettingsRepository` and process-wide `LiveSettings` — app preferences.

`Editor.pane` is `PRIMARY` or `SECONDARY`. A split is one primary `Editor` with `secondary` and
`sibling` references; the primary owns app-level actions, while each pane owns its own document
and history. `Focused pane` is tracked by `focusedPane` / `Editor.active`.

The infinite canvas is a sibling orchestrator, `ui/InfiniteEditor.kt`. It is created lazily by
`Editor.infinite` (`infiniteOrNull`) because `Editor`'s constructor purges shared temp directories;
creating a second editor earlier would delete the open note's live files. It shares:

- image temp directory (`imageDir`),
- settings-derived tool configs and palette,
- input-customization state,
- audio recording state where applicable.

`Editor.canvasOpen` selects the surface: `InfiniteToolbar` + `InfiniteCanvasView` when true,
otherwise `Toolbar` + `CanvasView`. Opening a canvas goes through
`openCanvasAsync` → `openCanvasDocument`, which swaps the document and sets `canvasOpen`.

## Surfaces and overlays

Paged note:

- `canvas/CanvasView.kt` draws paper, page background cache, ink cache, sharp viewport, live
  overlay, borders, scrollbar.
- `gl/GlWetPad` is a sibling surface above the view. `canvas/FrontInk.kt` decides when wet ink is
  drawn there.
- Compose overlays sit above the `AndroidView`: text editor, selection menu, crop, screenshot
  menu, PDF text/markup menus, slash/emoji menus, table chrome, calculator, input-customization
  panel, and `CanvasRulerOverlay` for the canvas only.

Infinite canvas:

- `gl/InfiniteCanvasView.kt` is a `GLSurfaceView` in `RENDERMODE_WHEN_DIRTY`, switching to
  continuous rendering only during pan/pinch/glide.
- Compose overlays include `CanvasRulerOverlay`, text editor, selection menus, crop, long-press,
  style bars, and the infinite toolbar.
- `ui/CanvasRulerOverlay.kt` draws the ruler and finite geometry guides for the infinite canvas;
  the paged ruler/guides are drawn by `InteractionController.drawOverlay`.

## Opening, saving and sessions

Paged note open (`Editor.openAsync`):

1. `DocumentCodec.read` runs on `Dispatchers.IO`, streaming embedded PDF/images to temp files.
2. `replaceDocument(doc)` swaps the model on the main thread, invalidates caches, rebuilds the PDF
   source, clears pending commits, refreshes the flow/search, and requests a render.
3. `SessionStore` may restore unsaved edits on launch; `ViewStateStore` restores per-note zoom,
   scroll and `ViewOverrides`.

Canvas open (`Editor.openCanvasAsync`):

1. `CanvasCodec.read` runs on IO.
2. `openCanvasDocument` calls `InfiniteEditor.replaceDocument`, applies palette/input/zoom prefs,
   binds autosave, and sets `canvasOpen`/`noteOpen`.

Writes use private temp files and `copyOver` where possible, so a failed encode cannot truncate a
good note. `SessionStore` stores `document.xnote` plus `session.json`; `CanvasSessionStore` stores
`canvas.xcanvas` plus `canvas-session.json`.

## Threads at the shell level

- Main thread: Compose, model mutation, `CanvasState` maps, `InteractionController`.
- IO / coroutines: note/canvas decode and encode, thumbnails, PDF export.
- Paged canvas workers: `CanvasView` creates one daemon executor for ink caches and one for
  background/PDF work.
- PDFium: one process-wide priority thread (`platform/PdfiumThread.kt`).
- GL: `GLSurfaceView` render thread; `GlWetPad` has its own EGL/GL thread.
- Infinite image decode: one low-priority `xnotes-canvas-decode` executor.

See [`performance-and-memory.md`](performance-and-memory.md) for limits and trimming.

## Change guidance

- Activity-level intents/SAF flows → `EditorActivity.kt`.
- Pane composition, toolbar hosting, overlay order → `EditorPane` in `EditorActivity.kt`.
- Paged document lifecycle, settings application, PDF source wiring → `Editor.kt`.
- Canvas document lifecycle and model/renderer synchronization → `InfiniteEditor.kt`.
- Surface-level drawing/input → `CanvasView.kt`, `InfiniteCanvasView.kt`, and their controllers.
