# Where to Change What

Status: **Verified** file/class map. Use this to avoid broad exploration; open only the relevant
files, then verify against the implementation.

| Task | Primary files | Also inspect |
|---|---|---|
| Add/modify an ink tool | `core/tools/Tool.kt`, `core/tools/ToolConfig.kt`, `canvas/InteractionController.kt`, `ui/Toolbar.kt`, `ui/Popups.kt` | `ui/Labels.kt`, `core/tools/ToolConfig.kt` (`ToolDefaults`), `ui/InfiniteToolbar.kt`, `ui/InfiniteInteraction.kt` |
| Toolbar placement/visibility | `core/tools/ToolbarLayout.kt`, `ui/ToolbarCustomizer.kt`, `ui/PreferencesPane.kt` | `ui/Toolbar.kt`, `ui/InfiniteToolbar.kt`, `settings/Settings.kt` |
| Add a toolbar action/menu | `core/tools/ToolbarLayout.kt`, `ui/Toolbar.kt` | `ui/InfiniteToolbar.kt`, `ui/ToolbarCustomizer.kt`, `ui/Labels.kt`, icons |
| Geometry guide/tool change | `canvas/GeometryTools.kt`, `canvas/geometry/*`, `canvas/Ruler.kt`, `ui/GeometryToolsMenu.kt` | `canvas/InteractionController.kt`, `ui/InfiniteInteraction.kt`, `ui/CanvasRulerOverlay.kt`, `ui/InfiniteEditor.kt`, `ui/Editor.kt`, `canvas/geometry/*Test` |
| Change paged page layout | `canvas/CanvasState.kt` (`relayout`, `rowRanges`, transforms) | `canvas/CanvasView.kt`, `canvas/ViewSettings.kt`, tests in `canvas/*LayoutTest` |
| Change paged drawing order | `canvas/CanvasView.kt` (`onDraw`) | `canvas/CanvasState.kt` (cache layers), `canvas/InteractionController.kt` (`drawOverlay`) |
| Add/modify page cache | `canvas/CanvasState.kt`, `canvas/InkGrid.kt` | `canvas/CanvasView.kt`, `canvas/WetInkCache.kt`, cache tests |
| Change PDF raster rendering | `platform/PdfSource.kt`, `platform/PdfiumDocument.kt`, `platform/PdfiumThread.kt` | `ui/Editor.kt` (`paintBackground`), `canvas/PdfColorFilter.kt` |
| Change PDF text/markup | `core/pdf/*`, `canvas/PdfTextController.kt`, `canvas/MarkupOverlay.kt`, `platform/PdfMarkups.kt` | `ui/Editor.kt` (PDF source/menus), `ui/Popups.kt` |
| Change PDF export | `platform/Pdf.kt`, `platform/PdfBoxRenderer.kt`, `platform/PdfItemRaster.kt`, `platform/PdfBands.kt` | `platform/PdfExportContext.kt`, `platform/PdfTags.kt`, `platform/PdfTags` |
| Change infinite canvas model | `core/infinite/InfiniteDocument.kt`, `core/infinite/SpatialIndex.kt` | `ui/InfiniteEditor.kt` (listener), history commands |
| Change infinite rendering | `gl/InfiniteCanvasView.kt`, `gl/GlRenderer.kt`, `gl/CanvasScene.kt` | `gl/GeometryStore.kt`, `core/infinite/ItemMesher.kt`, shaders |
| Change infinite gesture/selection | `ui/InfiniteInteraction.kt`, `core/infinite/CanvasSelection.kt` | `ui/InfiniteEditor.kt`, `core/infinite/EraseSession.kt`, `core/infinite/LiftTransform.kt` |
| Change stylus/palm handling | `canvas/StylusButtons.kt`, `EditorActivity.kt` (input buffer/provisional), `canvas/InputTouchRewriter.kt` | `core/tools/InputCustomization.kt`, `canvas/InteractionController.kt`, `ui/InfiniteInteraction.kt` |
| Change finger-draw/pinch rules | `core/tools/Tool.kt`, `canvas/InteractionController.kt` (`handleDown`/`handlePointerDown`), `ui/InfiniteInteraction.kt` | `canvas/FreePointer.kt`, `ui/Editor.kt` (`fingerDraws`) |
| Add a preference | `settings/Preferences.kt`, `ui/PreferencesPane.kt` | `ui/Editor.kt` (`applyPreferences`/`applyPagePrefsToState`), `ui/InfiniteEditor.kt`, `SettingsBackup.kt` |
| Add a settings-level default | `settings/Settings.kt` (`fromJson`), `settings/Preferences.kt` | tests in `settings/SettingsTest`, migration rules |
| Change toolbar/session persistence | `settings/Settings.kt`, `platform/ViewSettingsJson.kt`, `platform/SessionStore.kt`, `platform/CanvasSessionStore.kt` | `core/tools/ToolbarLayout.kt`, `platform/JsonStore.kt` |
| Change note/canvas file format | `format/DocumentCodec.kt` / `format/CanvasCodec.kt`, `format/JsonWrite.kt` | model classes, `app/proguard-rules.pro`, codec tests |
| Change app shell / pane layout | `EditorActivity.kt` (`EditorScreen`, `EditorPane`) | `ui/Backstage.kt`, `ui/ThreeStateToolbar.kt`, `ui/ToolbarFrame.kt` |
| Change dialogs/popups | `ui/Popups.kt`, `ui/CanvasMenus.kt`, feature-specific popup files | `ui/ColorPicker.kt`, `ui/ShapePopup.kt`, `ui/TemplatePicker.kt` |
| Change audio | `core/audio/*`, `platform/AudioRecorder.kt`, `platform/AudioFiles.kt`, `ui/AudioPlayback.kt` | `ui/InfiniteEditor.kt` / `ui/Editor.kt`, recording service |
| Memory/performance tuning | `canvas/CanvasState.kt`, `canvas/WetInkCache.kt`, `gl/GeometryStore.kt`, `gl/InfiniteCanvasView.kt` | `docs/architecture/performance-and-memory.md`, relevant tests |

## Rules for working here

- Read this directory and the root `AGENTS.md` first; do not re-explore the whole repo per task.
- Inspect both paged and infinite paths when touching shared tools, input, ink or export.
- Keep `com.xnotes.core` Android-free.
- Preserve persisted ids and CRLF files.
- Run focused tests first, then the full JVM test + `assembleDebug` gate.
