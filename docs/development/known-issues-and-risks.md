# Known Issues and Open Risks

Status: **Mixed** — each item is labelled. Do not treat historical handoff claims as confirmed
current defects without reproducing them.

## Verified current constraints

- **No instrumentation suite.** `app/src/androidTest` does not exist; only JVM unit tests exist.
  Gesture, stylus, pressure, PDFium and GL behaviour still need device/emulator verification.
- **Lint backlog.** `:app:lintDebug` currently fails on pre-existing errors (first:
  `platform/AndroidRenderer.kt` API-29 `Paint.setBlendMode` with minSdk 26). Lint is not a usable
  gate unless the task is lint cleanup.
- **Device-dependent input paths.** The target panel reportedly reports the pen as
  `TOOL_TYPE_FINGER`; Input Customization exists to compensate. Provisional classification and
  palm rejection are inherently device-sensitive.
- **PDFium is single-threaded process-wide.** Any new PDF feature must use `PdfiumThread` and
  `CancelToken`; blocking callers can stall all PDF work.
- **2 GB-class memory pressure.** Page caches are capped (`maxCachePx` 2048 default) and there is a
  sharp-viewport fallback plus trim path, but large/tall multi-page views can still approach heap
  limits. Treat cache growth and preview rendering as high-risk.
- **Front buffer is optional.** `FrontBufferPolicy` requires API-30 unbuffered dispatch and a
  mutable render buffer; many devices fall back to the ordinary canvas. Do not assume the pad path
  is active.
- **CRLF source files.** See `build-test-and-debug.md`; editors can create huge unrelated diffs.

## Historical claims needing re-verification

- **Palm/second pointer before provisional WRITE (F1, "High open" in `PROJECT_STATE.md`).**
  A second pointer can pinch before a provisional finger stroke resolves to WRITE and discard the
  handwriting. The code still has provisional/`strokePinchable` logic; this has not been reproduced
  or fixed here. Verify on the target panel before relying on palm rejection during handwriting.
- **Page-cache peak memory on tall/multi-page views.** `docs/phase-3-pdf-rendering-audit.md`
  identified this as the main OOM risk and noted band/byte formulas are known but real PSS was not
  measured. Re-measure on the 2 GB target before optimizing.
- **Performance measurements in `docs/phase-*` and `docs/front-buffer-*`.** They describe earlier
  branches/benchmarks. They are useful context but not current guarantees.

## Documentation hygiene risks

- `PROJECT_STATE.md` and `docs/phase-*` are handoffs/spec history; branch/status lines are stale.
  Current architecture is documented under `docs/architecture/`.
- `writing&performance_edits.txt` (untracked/local) is a planning artifact, not a source of truth.
- Comments in code are usually high-signal but can describe historical intent; verify behaviour in
  the implementation before repeating a comment as fact.

## Release / F-Droid risks

- Release reproducibility depends on pinned AGP/R8/Gradle behavior, disabled baseline-profile
  tasks, excluded dependency-info metadata and narrow ProGuard keeps. Changing any of these can
  break F-Droid verified builds.
- Release signing is optional via gitignored `keystore.properties`; F-Droid builds unsigned.
- Do not add reflective loading of persisted model classes; persist by explicit id.
