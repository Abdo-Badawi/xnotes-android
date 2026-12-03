# Typed Text, Templates, Images and Audio

Status: **Verified** against `core/text/*`, `canvas/FlowTextController.kt`, `ui/TextEditorOverlay.kt`,
`ui/PreferencesPane.kt`, `core/template/*`, `platform/TemplateLibrary.kt`,
`core/model/ImageItem.kt`, `platform/ImageDecoder.kt`, `gl/TextureCache.kt`, `core/audio/*`,
`platform/AudioRecorder.kt`, `platform/RecordingService.kt`, `ui/AudioPlayback.kt`.

## Typed text / flow

Paged notes store typed text in `Document.flow` (`core/text/TextFlow.kt`), separate from page ink
items. It is document-wide and is laid out across pages.

Key classes:

- `core/text/MarkdownParser.kt` — markdown → paragraphs/runs.
- `core/text/FlowEditor.kt` — immutable edit commands (insert/replace/paragraph/table style).
- `core/text/FlowLayout.kt` — measures/lays the flow into a `FlowFrame` per page.
- `core/text/FlowPainter.kt` — paints a page's flow slice; also draws code spans, tables, callouts,
  formulas placeholders.
- `canvas/FlowTextController.kt` — caret, selection, IME session, paste, table editing.
- `canvas/FlowInput.kt` — IME `InputConnection` mirror.
- `ui/TextEditorOverlay.kt`, `ui/TextFormatBar.kt`, `ui/TextStyleBar.kt`, `ui/SlashMenu.kt`,
  `ui/TableUi.kt` — editing chrome.
- `format/FlowXml.kt` — flow serialization inside `.xnote`.

Important execution rule: while a caret session is live, `CanvasState.flowLifted = true` and the
flow is painted live in `CanvasView` instead of being baked into page ink caches. `republishFlow`
publishes an immutable `PublishedFlow` snapshot read by cache threads. Do not read the live flow
model from a cache/background thread.

`FlowLayout` is also used by PDF export through `PdfExporter.FlowExport`; code highlighting is done
by `core/text/CodeHighlighter.kt` + `platform/TreeSitter.kt` (`TreeSitterHighlighter`). The
Preferences section for custom code themes/default language was removed; syntax highlighting itself
remains.

## Page templates

`PageStyle` (`core/model/PageStyle.kt`) holds a page's nullable page colour, template id, pattern
colour, spacing, accent colour and arbitrary template parameters. Resolution is page → document →
global preference/built-in default (`resolvedPageColor`, `resolvedTemplate`, etc.).

Template machinery:

- `platform/TemplateLibrary.kt` — built-in/imported template registry and painting entry point.
- `core/template/Template.kt`, `TemplateEval.kt`, `TemplatePainter.kt`, `TemplateOutput.kt` —
  `.xtemplate` parsing/evaluation/painting.
- `core/model/PagePatternPainter.kt` — simple line/dot/grid ruling.
- `ui/TemplatePicker.kt`, `ui/NewNoteScreen.kt`, `ui/AiTemplateTab.kt` — template selection/import.

The background cache (`CanvasState.bgCaches`) holds the rendered PDF/template layer; a template
setting change invalidates the background (`invalidateBackground`), a page colour change generally
only needs the sharp frame (`invalidatePaper`).

## Images and SVG

- `core/model/ImageItem.kt` stores image *file paths*, rect, orientation, crop/flip/angle; it does
  not hold decoded pixels.
- `platform/ImageDecoder.kt` decodes/probes files and trims its cache under memory pressure.
- `platform/ImageCropper.kt`, `platform/HardwareSvgRasterizer.kt`, `platform/VectorScenes.kt`.
- `gl/TextureCache.kt` decodes at the size the current canvas zoom needs.
- SVG on the infinite canvas is tessellated (`core/vector/VectorMesher.kt`) rather than texture
  scaled; a placeholder box holds its place until meshing lands on the decode thread.

Export embeds images as PDF XObjects. `PdfItemRaster` only rasterizes items whose look cannot be
vectorized (neon, highlighter multiply, translucent ink).

## Audio

- `platform/AudioRecorder.kt` + `platform/RecordingService.kt` record audio with a foreground
  service; `platform/AudioFiles.kt`, `AudioPeaks.kt`, `AudioRemux.kt` handle files/waveforms.
- `core/audio/AudioPill.kt`, `AudioTime.kt`, `InkFade.kt`, `SyncIndex.kt`,
  `core/model/SyncMark.kt` tie ink to recording time for replay.
- `ui/AudioPlayback.kt` drives playback and `InkFade`; `ui/AudioChip.kt` / `AudioPlayback.kt` host
  the pill UI.
- `EditorActivity.onStop` pauses playback when the app leaves the screen.

Audio files are STORED ZIP assets in `.xnote`/`.xcanvas`; recordings survive session recovery via
`CanvasSessionStore`/`SessionStore` and `recoverRecordings`.

## Risks

- Flow reads crossing threads must use the published `FlowFrame`, never the live `TextFlow`.
- Page-style resolution has three levels; a change must invalidate the right cache layer.
- Do not hold image/audio bytes in model items; paths/files are deliberate for memory.
- Template/background changes must cancel in-flight PDF/template builds via the cache tokens.
