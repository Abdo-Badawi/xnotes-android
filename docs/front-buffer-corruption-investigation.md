# Front-Buffer Ink Corruption — Investigation Report

**Repository:** `D:\xnotes\v1\xnotes-android`  
**Investigated tree:** `/mnt/d/xnotes/v1/xnotes-android`  
**Branch / HEAD:** `feature/ballpoint-pen` @ `eb3f4ddb`  
**Date:** 2026-12-02  
**Scope:** Why Front Buffering ON is responsive but visually corrupted, while Front Buffering OFF is clean but lower quality.  
**Method:** Static code inspection, history review, and control-flow tracing. No source files were changed. This report is the only new file.

---

## 1. Executive Summary

The corruption is **most likely caused by rendering ink directly into the buffer the display is scanning out, with no synchronization to scanout**.

The wet-ink pad is a real `EGL_SINGLE_BUFFER` front buffer. Its entire publish step is `glFlush()`: it does not wait for the GPU to finish, does not wait for a display fence, and does not hand a fence to SurfaceFlinger. The pad's ink is then blitted into that front buffer in multiple damage tiles. If the compositor scans the buffer while a present is in flight, the screen can show a mixture of the old and new stroke. That appears as horizontal tearing, bands, or “TV interference” rather than a geometry error.

The strongest code evidence:

- `GlWetPad` explicitly documents “no queue, no fence handed to SurfaceFlinger and no waiting for a refresh boundary” (`GlWetPad.kt:27-30`).
- `GlWetPad.render()` ends with `GLES30.glFlush()` only (`GlWetPad.kt:604-618`).
- `GlWetPadInk.draw()` clears, draws, resolves, and blits **per damage tile** directly into framebuffer 0 (`GlWetPadInk.kt:295-330`).
- Auto-refresh keeps the compositor reading the front buffer (`GlWetPad.kt:656`, `GlWetPad.kt:676-679`).
- A static search found no `glFinish`, `eglWaitSync`, `EGLSync`, or `glFenceSync` in `app/src/main/java`. `eglSwapBuffers` is used only for the one-time single-buffer transition (`GlWetPad.kt:649-666`).

Input Customization is **not the root cause**. It increases the number of presents per second because the front-buffer path requests unbuffered stylus dispatch. That makes the existing tearing more visible, but the tearing mechanism exists in the pad itself.

When Front Buffering is disabled, the app never calls `setUnbufferedStylus(true)` because `FrontInk.decide()` returns before `start()` (`FrontInk.kt:207`). The ordinary path therefore receives frame-batched samples and redraws live ink through the canvas/wet-cache path. That is why it is clean but rougher: fewer samples and a different rendering path, not a different input rewriter.

**Confidence:** High for the mechanism; not yet proven on a device trace. Runtime capture is still required to distinguish unsynchronized scanout from a driver-specific front-buffer bug.

---

## 2. Observed Symptoms

Reported behavior:

- Front Buffering ON:
  - Handwriting follows the pen smoothly and responsively.
  - The stroke occasionally looks corrupted, with horizontal bands/segments or “TV signal interference”.
  - Motion remains smooth; the problem is visual presentation, not lost input or delayed movement.
- Front Buffering OFF:
  - No corruption.
  - Handwriting is visibly rougher, more jagged, or less smooth.

These symptoms fit a presentation/synchronization problem:

- A geometry bug would usually move, clip, or miss the stroke consistently.
- A sample-loss bug would make the stroke rough or angular, not produce horizontal image corruption.
- A front-buffer scanout race produces exactly the combination of smooth input and intermittent horizontal visual artefacts.

---

## 3. Rendering Architecture

### 3.1 Two layers

The paged editor has two sibling surfaces:

- `CanvasView` — Skia, draws the page, page cache, backgrounds, and committed ink.
- `GlWetPad` — a `SurfaceView` above the canvas, transparent when idle, used for live wet ink.

The pad is added above the canvas in `Editor.kt:406-414`.

On Android 12/API 31+, the pad creates its own child `SurfaceControl` layer and draws EGL into that layer rather than the SurfaceView’s normal buffer queue (`GlWetPad.kt:207-220`).

### 3.2 The pad is a true front buffer

`GlWetPad` asks EGL for `EGL_SINGLE_BUFFER` and `EGL_FRONT_BUFFER_AUTO_REFRESH`:

- `GlWetPad.kt:649-666` — `enterSingleBuffer()`.
- `GlWetPad.kt:676-679` — `setAutoRefresh()`.

The class comment states the design directly:

> “This is a real front buffer, not a layer the compositor latches ... GL commands land in the buffer being displayed and a `glFlush` is the whole publish step. There is no queue, no fence handed to SurfaceFlinger and no waiting for a refresh boundary.”

That is a deliberate low-latency trade-off. It is also the exact condition under which tearing can occur.

### 3.3 How a live stroke reaches the pad

Typical path for a paged stroke:

1. `InteractionController.beginDraw()` creates the `Stroke`, sets `liveStroke`, and calls `frontInk.wet(...)` (`InteractionController.kt:1501-1519`).
2. `FrontInk.decide()` chooses the front buffer when the stroke is opaque, the view is upright, and the pad is ready (`FrontInk.kt:198-230`).
3. `FrontInk.start()` calls `pad.beginStroke(...)` and `view.setUnbufferedStylus(true)` (`FrontInk.kt:320-327`).
4. `GlWetPad.beginStroke()` starts a session and posts a clear/show (`GlWetPad.kt:240-269`).
5. `FrontInk.wet()` meshes settled runs and the live tail and calls `pad.appendRun(...)` / `pad.setTail(...)` (`FrontInk.kt:155-188`).
6. `GlWetPadInk` drains the queued batches, computes damage, draws the damage into an MSAA scratch, resolves it, and blits it into the front buffer (`GlWetPadInk.kt:254-331`).
7. `GlWetPad.render()` flushes and returns (`GlWetPad.kt:604-618`).

At pen-up, `FrontInk.hold()` freezes the pad, captures the canvas under the stroke, draws the capture behind the existing ink, then releases the pad after the canvas has published the committed stroke (`FrontInk.kt:341-430`).

---

## 4. What Was Found

### 4.1 No display synchronization in the present path

`GlWetPad.render()`:

```text
draw damage -> samplePresent() -> GLES30.glFlush()
```

`glFlush()` only tells the driver to submit queued commands. It does not:

- wait for the GPU to finish writing;
- wait for the display to finish scanning the previous contents;
- create or wait on an EGL/GL fence;
- schedule the write relative to vsync.

`GlWetPadInk.draw()` then writes the damage tiles into framebuffer 0. The default framebuffer is the front buffer that the display/compositor is already reading.

There is no `glFinish`, `eglWaitSync`, `EGLSync`, or `glFenceSync` in the app source. `eglSwapBuffers` appears only in `enterSingleBuffer()` for the one-time transition, not per present.

### 4.2 A present can be non-atomic across tiles

`GlWetPadInk` limits the scratch buffer to 1024 px per side and splits a larger damage box into tiles:

- `ScratchTiles.forEach(...)` (`ScratchTiles.kt:13-27`)
- per-tile clear/draw/resolve/blit (`GlWetPadInk.kt:295-330`)

For each tile, the code performs a separate `glBlitFramebuffer` into framebuffer 0. The display can scan out between tiles. That can show one part of the damage updated and another part still old.

Commit `76ae00da` (“Draw oversized wet-pad damage in bounded regions”) introduced this tiling. Before it, oversized damage was clamped to the scratch size, which was itself a correctness problem. The tiling fixed the clamping bug but made each present a sequence of front-buffer writes rather than one atomic write.

The class comment says “put it down in one blit” (`GlWetPadInk.kt:15-19`), but the implementation is one blit **per tile**, not one blit for the whole damage.

### 4.3 The compositor is deliberately kept reading the front buffer

`GlWetPad` enables `EGL_FRONT_BUFFER_AUTO_REFRESH` while a stroke is live (`GlWetPad.kt:676-679`). The pad layer is shown with a `SurfaceControl` transaction (`GlWetPad.kt:406-414`).

The editor also forces a window frame every vsync while the pad owns the stroke:

```kotlin
private fun onRender() {
    if (controller.frontInk?.live == true) surfaces.postInvalidateOnAnimation() else view.requestRender()
}
```

(`Editor.kt:1620-1621`)

This was added by commit `732654a3` (“Keep the compositor awake under front-buffered ink”) because some devices only composite the front buffer when another layer queues a buffer.

This invalidation does **not** normally re-record `CanvasView.onDraw`; it invalidates the container, and the canvas keeps its display list. Even if `onDraw` did run, the live stroke overlay is suppressed while the pad is live (`InteractionController.kt:4896-4901`), so it would not double-draw the live stroke.

However, the invalidation does make the window queue a frame every vsync. That forces the compositor to present/composite while the pad may still be writing its front buffer. It is an amplifier, not the originating bug. Removing it blindly would make the pad invisible on the devices the commit was written for.

### 4.4 Input Customization raises the present rate

Input Customization does not write pixels. It changes how `MotionEvent`s are delivered and rewritten:

- Provisional write path starts a stroke immediately (`EditorActivity.kt:329-376`).
- Ambiguous input is replayed after classification (`EditorActivity.kt:459-485`).
- `InputTouchRewriter` rebuilds events and replays historical samples (`InputTouchRewriter.kt:153-190`).

When a stroke is on the pad, `FrontInk.start()` and `FrontInk.join()` call `view.setUnbufferedStylus(true)` (`FrontInk.kt:260`, `FrontInk.kt:326`). `CanvasView.setUnbufferedStylus()` requests unbuffered dispatch for `SOURCE_STYLUS` (`CanvasView.kt:990-994`).

That gives the pad more samples and more presents per second. More presents mean more opportunities for the compositor to scan a front buffer that is mid-write. This is why the corruption is more noticeable with Input Customization enabled, but the underlying unsynchronized front-buffer write exists either way.

### 4.5 The input rewriter itself is not producing corrupted geometry

The rewriter:

- only changes tool type for pointers the platform reported as fingers;
- latches a pointer’s function so it is not reclassified mid-gesture;
- rebuilds historical samples with `MotionEvent.addBatch`;
- leaves real stylus/eraser pointers untouched.

The provisional cancel/replay path can restart a pad stroke when the classifier resolves to Pan/Erase or when the stroke crosses a page. That is a real state transition, but it is not the common writing path. A stable Write classification confirms the provisional stroke and does not replay it. This is a medium-low candidate for visible artefacts during classification flips, not the primary cause of continuous horizontal corruption.

---

## 5. Cause of the Problem

### Primary cause — unsynchronized front-buffer scanout

**High confidence.**

The pad draws into the buffer currently being scanned out and does not synchronize with the display. `glFlush()` is not a presentation fence. The display can read the buffer while the GPU is still writing the damage. That produces horizontal tearing/bands: part of the scanout shows the old stroke, part shows the new one.

The fact that the stroke’s motion remains smooth while its image is intermittently corrupted is the signature of a presentation race, not a stroke-geometry bug.

### Contributing cause — multi-tile, non-atomic presents

**High confidence as an amplifier.**

Even if a driver serializes individual blits, a present may consist of multiple tile blits. The display can scan out between them. A vertical stroke produces row-shaped damage tiles; a horizontal stroke produces column-shaped tiles. Either can appear as horizontal bands when mixed with scanout.

### Amplifier — compositor forced to composite every vsync

**High confidence as an amplifier; not the origin.**

`Editor.onRender()` queues a window frame every vsync while the pad is live. This is necessary on some devices to make the pad visible at all, but it also guarantees the compositor is active while the pad writes.

### Amplifier — Input Customization’s higher present rate

**Medium confidence.**

Unbuffered dispatch and provisional replay increase the number of pad presents. That makes the race easier to see, but disabling Input Customization would not remove the unsynchronized front-buffer design.

### Why disabling Front Buffering removes the corruption but worsens quality

With front buffering off:

- `FrontInk.decide()` returns at `FrontInk.kt:207`.
- `FrontInk.start()`/`join()` never run for the pad.
- `setUnbufferedStylus(true)` is never called.
- The ordinary `CanvasView` path receives frame-batched events and redraws live ink through the canvas/wet-cache path.

So the clean result is expected: there is no direct front-buffer scanout. The quality drop is also expected: fewer input samples and a different live-ink renderer. `InputTouchRewriter` can replay the history the platform delivered, but it cannot recover samples the platform never delivered.

---

## 6. Ranked Candidates

| Rank | Candidate | Confidence | Evidence | Notes |
|---|---|---|---|---|
| 1 | Unsynchronized front-buffer scanout / tearing | High | `GlWetPad.kt:27-30`, `:604-618`; no fence/sync calls; `GlWetPadInk.kt:295-330` | Best explanation for smooth motion + horizontal corruption. |
| 2 | Multi-tile presents are not atomic | High (amplifier) | `ScratchTiles.kt:13-27`; `GlWetPadInk.kt:295-330`; commit `76ae00da` | Display can scan between tile blits. |
| 3 | Container invalidation forces compositing during writes | High (amplifier) | `Editor.kt:1620-1621`; commit `732654a3` | Needed for visibility on some devices; increases exposure. |
| 4 | Provisional cancel/replay clears or restarts the pad | Medium-low | `EditorActivity.kt:459-485`; `InteractionController.kt:270-274`; `FrontInk.kt:173-190` | Only when classification flips/crosses a page; not stable writing. |
| 5 | Damage/tile mapping leaves stale or missed pixels | Low | `WetDamage.kt`; `GlWetPadInk.kt:404-420`; `ScratchTilesTest` | Geometry tests pass; no evidence of large horizontal corruption. |
| 6 | Pixel-grid mismatch between pad and canvas | Low for corruption | `CanvasState.kt:1978-2018`; `InkGrid.kt`; `GlWetPadInk.kt` | Can shift live ink by <1 px at handover; not bands. |
| 7 | Input rewriter corrupts sample order/pressure | Low | `InputTouchRewriter.kt:153-190` | Would affect stroke shape/width, not horizontal scanout. |

---

## 7. What Is Not the Cause

- **Not a stroke-geometry bug.** The tessellator and ribbon tests already cover coverage, joins, and bounds. The user reports smooth motion; geometry corruption would move or break the stroke.
- **Not simply `onRender` invalidating the container.** It forces a frame, but the pixels are written by the pad. The container invalidation does not itself write the pad’s front buffer.
- **Not the Input Customization rewriter by itself.** It changes dispatch and tool type; it does not draw pixels. It can amplify the front-buffer race by increasing present rate.
- **Not the page cache.** The pad is a separate layer above the canvas; page-cache resampling would affect the settled page, not just the live stroke’s horizontal bands.

---

## 8. Diagnostic Plan

The static evidence is strong, but a device trace should confirm the mechanism before changing the renderer.

### 8.1 Capture the visual artefact

- Record writing with a high-speed camera (240/960 fps) while the debug HUD is visible.
- Correlate corrupted frames with the pad’s presents/s (`GlWetPad.hud`, `GlWetPad.kt:702-716`).
- Test horizontal, vertical, and diagonal strokes separately. Vertical strokes should produce row-shaped damage tiles; horizontal strokes should produce column-shaped tiles.

### 8.2 Inspect SurfaceFlinger

```bash
adb shell dumpsys SurfaceFlinger --list
adb shell dumpsys SurfaceFlinger --latency <pad-layer-name>
adb shell dumpsys gfxinfo com.xnotes
```

Look for:

- whether the pad layer is being latched/composited every vsync;
- whether the pad’s present timestamps line up with the corrupted frames;
- whether the window and pad are latched in the same transaction.

### 8.3 GPU trace

Use Perfetto/GPU trace and look for:

- `glBlitFramebuffer` into framebuffer 0;
- multiple tile blits per present;
- overlap between pad blits and compositor reads;
- any driver-inserted fence or lack of one.

### 8.4 Controlled code experiments

Do these as temporary local experiments only, not committed fixes:

1. Add `GLES30.glFinish()` after the final blit and before `glFlush()`.
   - If corruption drops but latency rises, the GPU-completion race is confirmed.
   - If corruption remains, scanout is happening after GPU completion and the issue is display-side.
2. Force one tile per present by using a full-screen scratch for the damage.
   - If corruption drops, non-atomic multi-tile presents are confirmed.
3. Present only at vsync via `Choreographer`, with a `glFinish()` before the next vsync.
   - If corruption drops, unsynchronized present timing is confirmed.
4. Temporarily disable `surfaces.postInvalidateOnAnimation()` while the pad is live.
   - If corruption drops but the pad disappears on some devices, the container invalidation is an amplifier, not the root cause.
5. Switch the pad to a normal double-buffered surface with `eglSwapBuffers` (one frame latency).
   - If corruption disappears and quality stays high, the fix direction is a double-buffered pad.

### 8.5 Isolate Input Customization

- Test Front Buffering ON with Input Customization OFF.
- Test Front Buffering ON with Input Customization ON.
- Test Front Buffering OFF with Input Customization ON/OFF.

Expected result if the diagnosis is correct:

- Front Buffering ON corrupts in both customization states, but more often with customization ON.
- Front Buffering OFF is clean in both, with quality depending on sample delivery.

---

## 9. Fix Direction

### Preferred: stop writing the scanned-out buffer without synchronization

Options, in order of safety:

1. **Use a normal double-buffered pad surface.**
   - Render live ink into a back buffer and `eglSwapBuffers()`.
   - The compositor latches at vsync, so there is no mid-write scanout.
   - Cost: roughly one frame of latency.
   - Benefit: keeps the pad’s vector/scratch quality and removes tearing.

2. **Keep the front buffer but add explicit synchronization.**
   - Present through `eglSwapBuffers()` if the driver supports it for single-buffer mode.
   - Or use `eglCreateSyncKHR`/`eglWaitSyncKHR` with a display/compositor fence.
   - Or align presents to vsync and `glFinish()` before the next scanout.
   - This needs device validation; not all drivers behave the same.

3. **Make each present atomic.**
   - Accumulate all damage into one scratch surface and perform one blit.
   - If damage exceeds the scratch limit, fall back to the ordinary path for that frame rather than doing multiple front-buffer blits.
   - This reduces, but does not fully eliminate, the scanout race.

4. **Gate the front buffer by device capability and observed behavior.**
   - Keep the existing capability probe (`FrontBufferProbe`).
   - Add a runtime quality check or a per-device opt-out if corruption is observed.
   - Fall back to the clean ordinary path for affected devices.

### Do not simply remove the container invalidation

`surfaces.postInvalidateOnAnimation()` is needed on devices that only composite the front buffer when another layer queues a frame. Removing it may make the pad invisible until pen-up. Replace it only with a synchronization strategy that keeps the pad visible.

### Keep Input Customization separate

Do not “fix” this by disabling Input Customization or by changing the rewriter. The rewriter is not drawing the corrupted pixels. The corruption is in the front-buffer presentation path.

---

## 10. Key Code References

### Front buffer and presentation

- `app/src/main/java/com/xnotes/gl/GlWetPad.kt:27-30` — real front buffer, no queue/fence/refresh boundary.
- `app/src/main/java/com/xnotes/gl/GlWetPad.kt:240-269` — `beginStroke()`, async clear/show.
- `app/src/main/java/com/xnotes/gl/GlWetPad.kt:360-393` — `wipe()`, timed hide/clear.
- `app/src/main/java/com/xnotes/gl/GlWetPad.kt:406-414` — `setLayerVisible()`.
- `app/src/main/java/com/xnotes/gl/GlWetPad.kt:434-444` — `standDown()`.
- `app/src/main/java/com/xnotes/gl/GlWetPad.kt:604-618` — `render()`, `glFlush()` only.
- `app/src/main/java/com/xnotes/gl/GlWetPad.kt:649-666` — `enterSingleBuffer()`, one-time `eglSwapBuffers`.
- `app/src/main/java/com/xnotes/gl/GlWetPad.kt:676-679` — `setAutoRefresh()`.

### Damage and blits

- `app/src/main/java/com/xnotes/gl/GlWetPadInk.kt:254-331` — `draw()`.
- `app/src/main/java/com/xnotes/gl/GlWetPadInk.kt:295-330` — per-tile clear/draw/resolve/blit.
- `app/src/main/java/com/xnotes/gl/ScratchTiles.kt:13-27` — damage tiling.
- `app/src/main/java/com/xnotes/core/infinite/WetDamage.kt` — damage mapping and outward rounding.
- `app/src/main/java/com/xnotes/gl/GlWetPadInk.kt:404-420` — mesh bounds and damage mapping.

### Host integration

- `app/src/main/java/com/xnotes/ui/Editor.kt:406-414` — pad added above canvas.
- `app/src/main/java/com/xnotes/ui/Editor.kt:1620-1621` — container invalidation while pad live.
- `app/src/main/java/com/xnotes/ui/Editor.kt:2874-2885` — front-buffer capability policy.
- `app/src/main/java/com/xnotes/canvas/FrontInk.kt:198-230` — `decide()`.
- `app/src/main/java/com/xnotes/canvas/FrontInk.kt:320-327` — `start()`, unbuffered dispatch on.
- `app/src/main/java/com/xnotes/canvas/FrontInk.kt:155-188` — `wet()`, run/tail feeding.
- `app/src/main/java/com/xnotes/canvas/FrontInk.kt:341-430` — hold/capture/finish handover.
- `app/src/main/java/com/xnotes/canvas/InteractionController.kt:270-274` — `liveStroke = null` -> `frontInk.abandon()`.
- `app/src/main/java/com/xnotes/canvas/InteractionController.kt:1501-1539` — live stroke and `frontInk.wet()`.
- `app/src/main/java/com/xnotes/canvas/CanvasView.kt:990-994` — `setUnbufferedStylus()`.

### Input customization

- `app/src/main/java/com/xnotes/EditorActivity.kt:279-319` — dispatch routing.
- `app/src/main/java/com/xnotes/EditorActivity.kt:329-376` — provisional begin.
- `app/src/main/java/com/xnotes/EditorActivity.kt:459-485` — provisional resolve/replay.
- `app/src/main/java/com/xnotes/canvas/InputTouchRewriter.kt:153-190` — event rebuild and historical replay.
- `app/src/main/java/com/xnotes/core/tools/InputCustomization.kt` — signature matching.

### Relevant history

- `098e86c5` — auto-select front-buffer path by input capability.
- `732654a3` — keep compositor awake under front-buffered ink.
- `76ae00da` — draw oversized wet-pad damage in bounded regions.
- `7ec3ab4a` — anchor live wet ink to the sharp frame’s pixel grid.
- `f78967f9` — match live pixel-grid alignment to the sharp viewport.
- `3e63f8c2` — ballpoint pen and ink pixel-grid alignment.

---

## 11. Open Questions

1. Does the target device’s driver serialize front-buffer writes against scanout?
2. Does the corruption correlate with presents/s and with multi-tile damage?
3. Does `glFinish()` or vsync-aligned presentation remove it?
4. Does a double-buffered pad remove it while preserving quality?
5. Is the corruption present with Input Customization OFF but Front Buffering ON?
6. Is the corruption worse for long, fast strokes whose damage exceeds the 1024 px tile limit?
7. Does the pad’s own layer get composited in the same transaction as the window frame?

Until these are measured, the primary cause should be treated as **high-confidence but not yet device-proven**: direct front-buffer rendering without scanout synchronization, amplified by multi-tile presents and forced per-vsync compositing.

---

## 12. Bottom Line

The responsive-but-corrupted behavior is the expected consequence of the pad’s low-latency design:

> Draw directly into the scanned-out buffer, flush without a fence, and present multiple damage tiles while the compositor is reading it.

The clean-but-rougher behavior when Front Buffering is off is also expected: the app falls back to the frame-batched canvas path, which has no front-buffer scanout race but receives fewer samples and renders live ink differently.

The fix should preserve the pad’s quality while removing the unsynchronized scanout: preferably a double-buffered pad, or a front-buffer path with a real display fence and atomic presents. Input Customization should be left out of the fix except as a way to reproduce the issue faster.
