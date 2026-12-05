# Architecture Documentation

This directory describes the **current implementation**, verified against source under
`app/src/main/java`. Paths are relative to the repository root.

Status labels used throughout:

- **Verified** — checked against the named source file(s).
- **Historical** — from a handoff/audit document; may not match the current branch.
- **Open question** — not established from code or device testing.

## Reading order

1. [`app-shell-and-editors.md`](app-shell-and-editors.md) — activity, Compose shell, paged editor,
   infinite canvas, sessions.
2. [`paged-canvas-and-pdf.md`](paged-canvas-and-pdf.md) — page layout, raster caches, PDFium,
   export.
3. [`ink-and-input.md`](ink-and-input.md) — touch rewriting, provisional strokes, wet ink,
   stroke commit lifecycle, stylus/palm handling.
4. [`infinite-canvas.md`](infinite-canvas.md) — GL renderer, mesh pipeline, viewport, scene.
5. [`tools-toolbar-geometry.md`](tools-toolbar-geometry.md) — tools, toolbar customization,
   persisted ids, ruler and geometry instruments (shared maths/paint model).
6. [`settings-and-persistence.md`](settings-and-persistence.md) — settings JSON, toolbar layouts,
   document formats, migration rules.
7. [`text-templates-media.md`](text-templates-media.md) — typed flow, templates, images, audio.
8. [`performance-and-memory.md`](performance-and-memory.md) — threads, cache budgets, low-end
   constraints, memory trimming.

Development workflow material lives in [`../development/`](../development/).

## Core facts

- Android app, package `com.xnotes`, single activity (`EditorActivity`), Compose chrome over
  custom canvas surfaces.
- Two document types with separate models, codecs and editors:
  - Paged note: `com.xnotes.core.model.Document`, `ui/Editor.kt`, `canvas/CanvasView.kt`.
  - Infinite canvas: `com.xnotes.core.infinite.InfiniteDocument`, `ui/InfiniteEditor.kt`,
    `gl/InfiniteCanvasView.kt`.
- `com.xnotes.core/**` is pure Kotlin and must stay free of Android imports.
- Paged rendering is Skia into a `View` plus an optional GL front-buffer pad for wet ink.
- The infinite canvas is GLES 3.0 with geometry tessellated once at commit time.

## Keeping this documentation true

When changing an architecture-level decision, update the matching document in this directory and
the root `AGENTS.md` if the change affects how future sessions should work. Do not add unverified
behaviour here; label genuinely uncertain claims as open questions.
