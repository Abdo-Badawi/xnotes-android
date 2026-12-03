# Front-Buffer Visual Artifacts — Low-Latency Fix Investigation

**Repository:** `D:\xnotes\v1\xnotes-android`  
**Investigated tree:** `/mnt/d/xnotes/v1/xnotes-android`  
**Branch / HEAD:** `feature/ballpoint-pen` @ `eb3f4ddb`  
**Date:** 2026-12-02  
**Task:** Investigate low-latency ways to remove the temporary visual interference over front-buffered ink **without sacrificing handwriting quality or responsiveness**.  
**Status:** Investigation and recommendation only. No source code was modified. Awaiting explicit approval before any implementation.

---

## 1. Hard Constraints Used for This Investigation

The following constraints were treated as non-negotiable:

1. Preserve the `EGL_SINGLE_BUFFER` architecture if possible.
2. Preserve the current low-latency input and rendering pipeline.
3. Preserve stroke geometry, interpolation, and live-ink quality.
4. Do not add a full frame of latency.
5. Do not introduce double or triple buffering.
6. Do not change Input Customization behavior.
7. Do not degrade the current writing experience.
8. Keep compatibility across the project’s supported Android range and preserve existing fallbacks.
9. Keep CPU, GPU, and memory cost low.
10. Preserve all existing functionality.

**Compatibility note:** the current build has `minSdk = 26` (`app/build.gradle.kts:26`). The front-buffer path itself is gated to API 30+ by `FrontBufferPolicy` and `Editor.frontBufferOn()` (`Editor.kt:2874-2885`). Android 6 / API 23 is below the current project floor. Any recommendation below should preserve the existing fallback and must not reduce the supported API range.

---

## 2. Executive Summary

The current front-buffer path is deliberately built for minimum latency:

- The pad is a real `EGL_SINGLE_BUFFER` window surface.
- A present is published with `glFlush()` only.
- There is no fence handed to SurfaceFlinger and no wait for scanout.
- The pad is kept visible by `EGL_FRONT_BUFFER_AUTO_REFRESH`.
- A window frame is queued every vsync while the pad is live.

That design is why writing feels fast. It is also why a visual artifact can appear while the stroke itself remains excellent.

The investigation found **three credible artifact mechanisms**, in this order:

1. **Frame-buffer compression / AFBC artifacts on the single-buffer window surface.**  
   AndroidX explicitly avoids this by using a `HardwareBuffer` with `USAGE_FRONT_BUFFER`, or `USAGE_CPU_WRITE_OFTEN` as the fallback “to prevent arm frame buffer compression from causing visual artifacts on certain devices like the Samsung Galaxy Tab S6 lite” (`FrontBufferUtils.kt:98-108`). The current pad allocates its buffer through an EGL window surface and cannot request either usage flag. On an affected Mali device this alone can look like intermittent “TV interference.”

2. **Unsynchronized scanout / multi-blit presentation.**  
   The pad writes into the buffer being scanned out. `glFlush()` does not wait for GPU completion or scanout. When a present is split into multiple damage tiles, each tile has its own final blit to the front buffer (`GlWetPadInk.kt:295-330`). The display can scan between tiles. This is a real tearing mechanism, even if it is not the only one.

3. **Visibility/transition writes without a fence.**  
   At stroke start the pad clears the surface and then shows the layer (`GlWetPad.kt:240-269`). At pen-up the cover pass flushes but does not wait before the handover proceeds (`GlWetPad.kt:466-486`). A clean clear/cover can be latched by the compositor before the GPU has finished writing it. This produces artifacts at stroke boundaries rather than continuously.

Input Customization is an **amplifier**, not the cause. It raises the sample/present rate, but it does not draw the corrupted pixels. Front Buffering OFF is clean because it avoids the front-buffer scanout path; it is rougher because it also loses unbuffered stylus sampling (`FrontInk.kt:207`; `CanvasView.kt:990-994`).

**Recommendation:** start with the two no-extra-frame, no-extra-buffer changes:

- **Anisotropic scratch sizing + one front-buffer blit for the common case.**
- **A GPU-completion fence only at visibility transitions** (clear→show and cover→hide).

If the artifact survives those, and the device is a Mali/Samsung panel, move to the **single-buffer HardwareBuffer usage-flag path** to disable AFBC. Do not add continuous `glFinish`/fences, disable auto-refresh, remove container invalidation globally, or introduce double buffering.

---

## 3. Current Pipeline, With Exact References

### 3.1 Pad creation and layer

- `Editor.kt:406-414` — pad added above the paged canvas.
- `GlWetPad.kt:162-163` — `setZOrderOnTop(true)` for paged, translucent format.
- `GlWetPad.kt:207-220` — API 31+ creates a child `SurfaceControl` layer and an EGL window surface on it.
- `GlWetPad.kt:229-231` — child layer released on teardown.

### 3.2 Single-buffer transition

- `GlWetPad.kt:649-666` — `enterSingleBuffer()`:
  - requests `EGL_SINGLE_BUFFER`;
  - sets `EGL_FRONT_BUFFER_AUTO_REFRESH`;
  - clears once;
  - calls `eglSwapBuffers` once for the mode transition;
  - reads the actual mode back.

### 3.3 Live present

- `GlWetPad.render()` (`GlWetPad.kt:604-618`):
  - calls `GlWetPadInk.draw(...)`;
  - records present rate;
  - calls `GLES30.glFlush()` only.
- `GlWetPadInk.draw()` (`GlWetPadInk.kt:254-331`):
  - drains queued runs/tail;
  - computes damage;
  - ensures scratch;
  - for each tile: clear scratch, draw geometry, resolve MSAA, final blit to framebuffer 0.

### 3.4 Auto-refresh

- `GlWetPad.setAutoRefresh()` (`GlWetPad.kt:676-679`) toggles `EGL_FRONT_BUFFER_AUTO_REFRESH`.
- It is turned on in `beginStroke()` and off in the delayed wipe path (`GlWetPad.kt:360-393`).

### 3.5 Container invalidation

- `Editor.onRender()` (`Editor.kt:1620-1621`):
  ```kotlin
  if (controller.frontInk?.live == true) surfaces.postInvalidateOnAnimation() else view.requestRender()
  ```
- This was added by `732654a3` because some devices only composite the front buffer when another layer queues a buffer.

### 3.6 Stroke start / end

- `GlWetPad.beginStroke()` (`GlWetPad.kt:240-269`) posts:
  ```text
  releaseGen++
  covered = false
  clearSurface()
  setAutoRefresh(true)
  setLayerVisible(true)
  ```
- `GlWetPad.drawCover()` (`GlWetPad.kt:466-486`) draws the captured canvas under the ink, then `glFlush()`, then sets `covered = true`.
- `GlWetPad.wipe()` (`GlWetPad.kt:360-393`) hides the layer, then later clears and disables auto-refresh.
- `GlWetPad.standDown()` (`GlWetPad.kt:434-444`) hides at a vsync, waits two refreshes, then hands over.

### 3.7 Host-level low-latency behavior

- `FrontInk.start()` (`FrontInk.kt:320-327`) calls `pad.beginStroke` and `view.setUnbufferedStylus(true)`.
- `FrontInk.join()` (`FrontInk.kt:260`) also calls `setUnbufferedStylus(true)`.
- `FrontInk.decide()` (`FrontInk.kt:207`) returns before `start()` when `pad.frontBuffering` is false.
- `CanvasView.setUnbufferedStylus()` (`CanvasView.kt:990-994`) requests unbuffered dispatch for `SOURCE_STYLUS` only while the pad is live.

---

## 4. Findings by Requested Area

## A. Reduce Front-Buffer Blit Operations

### A.1 Current damage handling

`GlWetPadInk` does **not** keep a list of separate damage regions. It keeps one `PixelRect`:

- `private val damage = PixelRect()` (`GlWetPadInk.kt:97`).
- `damage.union(...)` for runs and for the tail’s old/new bounds (`GlWetPadInk.kt:382-402`).
- `lastTail` is unioned so a retracting tail is repainted (`GlWetPadInk.kt:393-398`).

So “merge nearby damage regions” is already largely done: damage is a single bounding rectangle. The only split happens in `ScratchTiles.forEach(...)` when the rectangle exceeds the scratch.

### A.2 Current tiling

- `ScratchTiles.forEach(box, maxW, maxH, emit)` (`ScratchTiles.kt:13-27`) cuts the damage into non-overlapping whole-pixel regions.
- Each tile performs:
  - `glClear` of the whole scratch;
  - geometry draw into the tile viewport;
  - `glBlitFramebuffer` scratch→resolve;
  - `glBlitFramebuffer` resolve→framebuffer 0 (`GlWetPadInk.kt:295-330`).

For damage that fits in the scratch, there is already exactly **one final front-buffer blit**. For oversized damage, there is one final blit per tile.

### A.3 Current scratch shape is square-biased

- `SCRATCH_MAX = 1024` (`GlWetPadInk.kt:552-553`).
- `bucket(need)` caps each axis at 1024 (`GlWetPadInk.kt:522-526`).
- `peakW`/`peakH` are tracked independently, but both cap at 1024.
- A long, thin stroke — the common handwriting case — can have a damage box like `128 × 3000`. The current scratch becomes `1024 × 1024` and the stroke is split into several row tiles. This costs more memory than necessary **and** creates several front-buffer blits.

### A.4 The best simple change: anisotropic scratch under a pixel budget

Replace the fixed per-axis cap with a **total pixel budget** and let the scratch be long and thin:

- Keep the same scratch/resolve FBOs; no extra buffer.
- Allow e.g. `128 × 4096` instead of `1024 × 1024`.
- Enforce a cap such as `scratchW * scratchH <= 1,048,576` pixels, close to the current 1024² budget.
- If damage fits under the budget, use one tile; otherwise fall back to `ScratchTiles`.

Memory comparison for 4× MSAA + single-sample resolve:

- Current `1024×1024`: about 16 MiB MSAA + 4 MiB resolve ≈ 20 MiB.
- Proposed `128×4096`: about 8 MiB MSAA + 2 MiB resolve ≈ 10 MiB.
- Proposed `4096×128`: same ≈ 10 MiB.
- Worst case at the same 1M-pixel budget: same ≈ 20 MiB as today.

This is a rare change that can **reduce memory** while reducing the number of front-buffer blits. It is the simplest potentially effective change that does not add latency or buffers.

### A.5 “Larger scratch when memory permits”

Do not simply raise `SCRATCH_MAX` to 2048 or 4096 as a square. At 4× MSAA:

- `2048×2048` ≈ 64 MiB MSAA + 16 MiB resolve ≈ 80 MiB.
- `4096×4096` ≈ 256 MiB MSAA + 64 MiB resolve ≈ 320 MiB.

That violates the low-memory requirement. Use the anisotropic pixel budget instead.

### A.6 “One blit per update whenever practical”

- For damage within the scratch: already one final front blit.
- For oversized damage: still multiple. Staging all tiles into a single damage-sized resolve FBO would make one front blit, but adds a damage-sized buffer and more GPU work. It is a second-stage option only if measurements show the multi-tile present is the artifact source.
- **A single blit does not by itself eliminate scanout tearing.** It reduces the number of writes and the window during which the buffer is partially updated.

---

## B. Lightweight GPU Synchronization

### B.1 The current publish is not a fence

`GlWetPad.render()` calls `glFlush()` (`GlWetPad.kt:618`). `glFlush` submits commands; it does not wait for GPU completion and does not synchronize with display scanout. There is no `glFinish`, `eglWaitSync`, `EGLSync`, or `glFenceSync` in `app/src/main/java`.

`eglSwapBuffers` is used only for the one-time single-buffer transition (`GlWetPad.kt:659`), not per present.

### B.2 The three different “sync” concepts

They are not interchangeable:

1. **GPU command completion**  
   `glFinish`, `EGL_KHR_fence_sync`, or a native fence. Tells you the GPU finished writing. Does not by itself tell the display not to scan during the write.

2. **Compositor synchronization**  
   Passing a fence to SurfaceFlinger via `SurfaceControl.Transaction.setBuffer(..., fence)` or a buffer queue. The compositor waits for the fence before displaying. This is the mechanism that can protect the visible buffer.

3. **Display scanout synchronization**  
   HWC/display latching at vsync. This is the only thing that actually prevents the panel from reading a buffer mid-update. A GPU completion fence helps only if the compositor uses it.

### B.3 What fences can and cannot do in the current architecture

- **`EGL_KHR_fence_sync`** can create a GPU completion fence. You can wait on it (`eglClientWaitSyncKHR`) or export it (`eglDupNativeFenceFDANDROID`).
- **`EGL_ANDROID_native_fence_sync`** gives a native fence fd that can be passed to a compositor transaction.
- But the current pad renders into an **EGL window surface**. There is no `SurfaceControl.Transaction.setBuffer(HardwareBuffer, fence)` call because there is no HardwareBuffer; the EGL surface owns its buffer queue.
- Therefore, a per-present fence created in the current path can only be **waited on by the pad thread**. That introduces CPU/GPU blocking and does not guarantee the display sees a complete frame.

### B.4 AndroidX `FrontBufferSyncStrategy` — what it actually does

Source: `androidx/graphics/lowlatency/FrontBufferSyncStrategy.kt:60-70`.

Its behavior:

- **Layer invisible → visible:** always create a native sync fence. The fence is passed to `setBuffer`.
- **Layer already visible and `USAGE_FRONT_BUFFER` supported:** `glFlush()` and return `null` — **no fence**.
- **Layer already visible and `USAGE_FRONT_BUFFER` not supported:** create a native fence and close it to force a flush; return `null` — **no fence handed to the compositor**.

So AndroidX does **not** continuously synchronize active front-buffer frames. It synchronizes the **visibility transition**. This is important: adding a fence after every present is not the AndroidX strategy and would risk latency.

### B.5 AndroidX fence placement

- `FrameBufferRenderer.onDrawFrame()` (`androidx/graphics/opengl/FrameBufferRenderer.kt:102-153`) creates the fence only if the strategy says so. If native fence creation is unavailable, it falls back to an EGL fence and waits on the GL thread, or `glFinish`.
- `GLFrameBufferRenderer.onDrawComplete()` (`.../GLFrameBufferRenderer.kt:407-431`) calls `setBuffer(surfaceControl, hardwareBuffer, syncFence)` and the compositor waits for the fence before display.
- `FrontBufferSyncStrategy` (above) suppresses that fence for already-visible front-buffer frames.

### B.6 Conclusion for B

- **Continuous synchronization:** adds latency or is ineffective in the current EGL-window design. Do not add `glFinish` after every present.
- **Transition synchronization:** yes, this is the right place. It is lightweight, does not add a frame, and matches AndroidX behavior.
- **Per-present synchronization that protects scanout:** only possible if the pad moves to a HardwareBuffer + `SurfaceControl.setBuffer` path. That is the larger solution, not the first step.

---

## C. `EGL_FRONT_BUFFER_AUTO_REFRESH`

### C.1 Is it required?

Yes for the current architecture. `enterSingleBuffer()` sets `EGL_FRONT_BUFFER_AUTO_REFRESH` before the transition swap (`GlWetPad.kt:654-659`). `setAutoRefresh()` toggles it while the pad is live (`GlWetPad.kt:676-679`). Without it, the compositor may not keep reading the single-buffered layer, and ink can stop appearing.

The Android CDD also requires devices exposing `EGL_KHR_mutable_render_buffer` to support `EGL_ANDROID_front_buffer_auto_refresh`. The current pairing is correct.

### C.2 Does it contribute to the artifacts?

It makes the compositor sample the front buffer continuously, which is necessary for the feature. It also exposes any unsynchronized write or AFBC problem. But disabling it would not be a fix; it would likely stop updates or force a slower path.

### C.3 Interaction with container invalidation

`Editor.onRender()` queues a window frame every vsync while the pad is live (`Editor.kt:1620-1621`). This workaround exists because some devices (Honor, TCL) only composite the pad when another layer queues a buffer. It increases exposure to the front-buffer write race but is not the source of the pixels.

### C.4 Safer configuration?

No safer general configuration was found. Keep:

- auto-refresh on only while a stroke is live;
- auto-refresh off after the wipe;
- container invalidation while live.

Possible device-specific experiments (not recommendations):

- Gate container invalidation by device/capability.
- Replace the full container invalidation with a minimal cue layer.
- Use `SurfaceControl.Transaction.setFrameRate` as AndroidX does (`FrontBufferUtils.configureFrontBufferLayerFrameRate`, `FrontBufferUtils.kt:48-66`), but this does not queue a buffer and is not a substitute for the current compositor-awake workaround.

---

## D. Blending and Damage Handling

### D.1 Frame-buffer format and alpha

- `GlWetPad` sets `PixelFormat.TRANSLUCENT` (`GlWetPad.kt:163`, `:213`).
- EGL config requests RGBA 8/8/8/8 (`GlWetPad.kt:539-557`).
- The scratch/resolve FBOs are `GL_RGBA8` (`GlWetPadInk.kt:496-520`).
- The shader emits non-premultiplied color; the scratch blend uses separate alpha:
  ```text
  srcAlpha, oneMinusSrcAlpha, one, oneMinusSrcAlpha
  ```
  (`GlWetPadInk.kt:280-288`). This produces premultiplied output, which is what a translucent compositor layer expects.
- `clearSurface()` clears to `(0,0,0,0)` (`GlWetPadInk.kt:341-346`).

No alpha/premultiplication defect was found.

### D.2 Clear, source/destination rectangles, y-flip

- Each tile clears the whole scratch, sets viewport `(0,0,tw,th)`, draws with `uOrigin=tile.left/tile.top`.
- The resolve blit is identical source/destination `(0,0,tw,th) → (0,0,tw,th)`; GLES3 requires this form for a multisampled read.
- The final blit uses:
  ```text
  (0,0,tw,th) → (tile.left, surfaceH - tile.bottom, tile.left+tw, surfaceH - tile.top)
  ```
  (`GlWetPadInk.kt:320-328`). This correctly flips top-down damage coordinates into bottom-up surface coordinates.

The mapping is consistent. No off-by-one that would produce horizontal bands was found.

### D.3 Scissor and tile boundaries

- Scissor is disabled (`GlWetPadInk.kt:276`); tiles use viewport clipping.
- Tiles are non-overlapping whole-pixel rectangles (`ScratchTiles.kt:13-27`); tests verify exact tiling and no overlap (`ScratchTilesTest.kt`).
- Each tile is fully cleared and rebuilt from the same geometry, so there is no carried-over stale tile content.

No tile-content inconsistency was found in the code.

### D.4 Damage completeness

- `lastTail` is unioned before the new tail so a retracting tail is repainted (`GlWetPadInk.kt:393-398`).
- Appended runs union their own bounds (`GlWetPadInk.kt:382-389`).
- Bounds are expanded outward by `WetDamage.OUTSET + InkShader.MIN_HALF_WIDTH_PX` (`GlWetPadInk.kt:560-564`).
- `WetDamage.map` floors the left/top and ceils the right/bottom (`WetDamage.kt:70-100`).

This is the correct direction for avoiding a rim of stale ink. No missing-damage defect was found.

### D.5 Potential driver-sensitive points worth testing, not proven defects

1. `glInvalidateFramebuffer(GL_READ_FRAMEBUFFER, ...)` immediately after the scratch→resolve blit (`GlWetPadInk.kt:315-318`). It is after the blit in the command stream and should be safe, but some tiler drivers may treat it aggressively. Test removing it as a diagnostic only.
2. `glClear` of the entire scratch for every tile (`GlWetPadInk.kt:299`). Not a visual bug; with multiple tiles it is extra bandwidth. With anisotropic scratch this is mostly avoided.
3. Tile boundary MSAA coverage. The geometry is clipped by viewport at whole-pixel boundaries; this should be watertight, but only a visual/device test can prove it.
4. `glFinish`/fence absent at cover/hide. This is more a transition issue (see B/C).

### D.6 AFBC / frame-buffer compression

This is the most important non-obvious finding in the blending/damage area.

AndroidX’s `FrontBufferUtils.obtainUsageFlagsV33()` (`FrontBufferUtils.kt:98-108`):

- If `HardwareBuffer.USAGE_FRONT_BUFFER` is supported, use it.
- Otherwise use `HardwareBuffer.USAGE_CPU_WRITE_OFTEN` specifically **“to prevent arm frame buffer compression from causing visual artifacts on certain devices like the Samsung Galaxy Tab S6 lite.”**

The current pad uses an EGL window surface and cannot request either flag. If the affected device is a Mali-based Samsung panel, this is a leading alternative cause of “TV interference” that no amount of tiling or transition fencing will fully fix.

**Detection:** use `adb shell dumpsys SurfaceFlinger` on the pad layer and look for `AFBC` in the buffer format; check `ro.hardware` / `ro.board.platform` and the `GL_RENDERER` logged by `GlWetPad.kt:518`.

---

## E. AndroidX Low-Latency Rendering

### E.1 What AndroidX provides

- `GLFrontBufferedRenderer` (`androidx.graphics.lowlatency`, API 29+):
  - a parent multi-buffered layer;
  - a child front-buffered layer;
  - a single `HardwareBuffer` for the front layer (`setMaxBuffers(1)`);
  - `FrontBufferSyncStrategy`;
  - usage flags for the front buffer;
  - callbacks for front/multi-buffered drawing and layer transactions.
- `FrontBufferSyncStrategy` (API 19+ class, used by the renderer):
  - fences only the invisible→visible transition;
  - no per-frame fence while visible with front-buffer usage support.
- `FrontBufferUtils`:
  - `USAGE_FRONT_BUFFER` on API 33+ where supported;
  - `USAGE_CPU_WRITE_OFTEN` fallback to avoid AFBC artifacts.

### E.2 Relevant AndroidX references

- `androidx/graphics/lowlatency/GLFrontBufferedRenderer.kt:496-509` — `setMaxBuffers(1)`, usage flags, sync strategy.
- `androidx/graphics/lowlatency/FrontBufferSyncStrategy.kt:60-70` — transition-only fence logic.
- `androidx/graphics/lowlatency/FrontBufferUtils.kt:98-108` — AFBC-avoidance usage flags.
- `androidx/graphics/opengl/GLFrameBufferRenderer.kt:407-431` — `setBuffer(..., syncFence)`.
- `androidx/graphics/opengl/FrameBufferRenderer.kt:102-153` — fence creation and fallback.

### E.3 Does it solve our active-stroke artifact?

**Not by itself.**

- Its active front buffer still uses `glFlush()` without a fence when the layer is already visible and front-buffer usage is supported.
- It mitigates artifacts by periodically committing content to a **multi-buffered layer** and hiding the front layer. Our app already has a multi-buffered canvas underneath and a handover at pen-up.
- Its real advantages for us are:
  1. control over `HardwareBuffer` usage flags (AFBC avoidance);
  2. a proper fence on visibility transitions;
  3. a single front buffer, no double buffering of the front layer.

### E.4 Should we replace our renderer?

No, not as a first step.

- It would require moving the custom ink renderer into AndroidX callbacks, adding a dependency, and reworking the pad/handover lifecycle.
- It would not remove the active-stroke front-buffer race.
- It would raise the API floor for that path to 29 and add significant integration risk.
- The useful ideas can be adopted selectively without replacing the renderer.

---

## 5. Root-Cause Discrimination

The evidence does not yet distinguish the mechanisms on the target device. Use these signatures:

| Signature | Most likely mechanism | First test |
|---|---|---|
| Artifact only at stroke start or pen-up | Transition clear/show or cover/hide without fence | Transition-only fence |
| Continuous horizontal bands during long/fast strokes; worse when damage is large | Multi-tile front-buffer writes / scanout | Anisotropic scratch + one front blit |
| Continuous “TV interference” on a Mali/Samsung device; blocky or striped corruption | AFBC / frame-buffer compression | HardwareBuffer usage-flag path / `dumpsys SurfaceFlinger` AFBC check |
| Artifact appears only when container invalidation is active | Compositor/scanout exposure | Temporarily gate/disable container invalidation as a diagnostic |
| Artifact disappears with `glFinish` after present | GPU completion/scanout race | Do not ship `glFinish`; use transition fence or HardwareBuffer + fence |
| Artifact unchanged by `glFinish` | AFBC or display/compositor issue | Usage flags / SurfaceFlinger trace |

The user’s description — smooth stroke geometry, temporary visual corruption — is consistent with all three. The device/GPU and damage-size correlation are the missing evidence.

---

## 6. Ranked Solutions

Ordering follows the required priority: no extra latency/buffers first, then minimal sync, then minimal changes, then larger architecture.

| Solution | Expected Artifact Reduction | Added Latency | CPU/GPU Cost | Memory Cost | Android Compatibility |
|---|---|---|---|---|---|
| **1. Anisotropic scratch + one front blit for common damage** | Medium if artifacts correlate with multi-tile presents; low otherwise | None | Slightly lower (fewer clear/blit passes for thin strokes) | Often lower than current; capped at current budget | API 26+; no new APIs |
| **2. Transition-only GPU fence (clear→show, cover→hide)** | Medium for start/end flashes; none for continuous tearing | Only at stroke start/end; no per-sample/frame delay | Very low; one fence per transition | None | API 30+ for EGL fence path; fallback to current behavior |
| **3. Device/capability gate for container invalidation** | Low/medium if compositor exposure is the trigger | None | Lower UI/GPU work if skipped | None | API 30+; risks pad invisibility on some devices |
| **4. Single-buffer HardwareBuffer front layer with usage flags + transition fence** | High on AFBC devices; medium on scanout; preserves quality | No full frame; fence only on transitions (or per present via `setBuffer` if desired) | Moderate implementation; GPU cost similar | One full-screen RGBA buffer (same as current front buffer; replaces EGL window buffer) | API 29+ NDK / API 33+ Java for `setBuffer`; fallback below |
| **5. Stage all tiles into one damage-sized resolve, then one front blit** | Medium for oversized damage; no effect on small damage | None | More GPU work for large damage | Extra damage-sized buffer | API 26+ |
| **6. Per-present `eglSwapBuffers` in single-buffer mode** | Unknown; likely no-op on some drivers | Unknown; may queue | Low | None | API 30+; test only |
| **7. Per-present `glFinish` / continuous `eglClientWaitSync`** | May reduce GPU/scanout overlap; blocks the pen thread | High and variable | High CPU/GPU synchronization | None | Not recommended |
| **8. Double/triple-buffered pad** | High (no scanout race) | Adds at least one frame | Low | Extra buffer(s) | Violates requirements; last resort only |
| **9. Replace with AndroidX `GLFrontBufferedRenderer`** | Low/medium; does not remove active front-buffer race | No full frame, but new multi-buffer handover path | High integration cost; dependency | One front + multi-buffer layers | API 29+; not a drop-in |

---

## 7. Practical Recommendation

### 7.1 Simplest potentially effective solution

**Anisotropic scratch sizing with one front-buffer blit for the common case.**

Why:

- It does not add latency, frames, or buffers.
- It often **reduces** memory versus the current square 1024² scratch.
- It directly reduces the number of writes to the scanned-out buffer for long, thin strokes, which are the common handwriting case.
- It is a small, contained change in `GlWetPadInk.ensureScratch`/`bucket` and the scratch constants.

Expected limit:

- For damage that already fits in 1024², nothing changes.
- It will not fix AFBC or a pure scanout race for small damage.

### 7.2 Lowest latency risk

**Transition-only GPU fence + anisotropic scratch, with no per-present fence.**

Why:

- The fence waits only when the layer is becoming visible or the cover is about to hand over, not during the stroke.
- AndroidX uses the same transition-only philosophy (`FrontBufferSyncStrategy.kt:60-70`).
- It avoids the user’s explicit “do not simply add `glFinish` after every operation” trap.

Caveat:

- If the artifact is continuous during long strokes, this will not remove it. Use it only after confirming a start/end signature, or in parallel with T1.

### 7.3 Best balance between artifact reduction and performance

**Single-buffer HardwareBuffer front layer with usage flags + transition fence**, if and only if the simpler changes do not remove the artifact and the device is AFBC-sensitive.

Why:

- It preserves the single-buffer, no-extra-frame architecture.
- It allows `USAGE_FRONT_BUFFER` on supported API 33+ devices, or `USAGE_CPU_WRITE_OFTEN` on older devices to disable AFBC.
- It allows a proper `SurfaceControl.Transaction.setBuffer(..., fence)` on visibility transitions and, if desired, per-present fences that the compositor honors without blocking the app.
- It is the AndroidX-proven approach for this exact class of problem (`FrontBufferUtils.kt:98-108`; `GLFrameBufferRenderer.kt:407-431`).

Costs/risks:

- Requires rendering into a HardwareBuffer via EGLImage/FBO instead of an EGL window surface.
- Java `SurfaceControl.Transaction.setBuffer` is API 33+; the NDK path is API 29+. The current project’s front-buffer path is API 30+, so a spike could cover the main devices, but it is not a small change.
- Do this only after the simple experiments and only on a reproducible affected device.

### 7.4 Solutions unlikely to work or likely to hurt

- **`glFinish` after every present:** blocks the pad thread, adds latency, and does not synchronize scanout. Diagnostic only.
- **Continuous `eglClientWaitSync`:** same problem; removes the main advantage of the front buffer.
- **Disabling auto-refresh:** likely makes the pad invisible or forces a slower path. Keep it.
- **Removing container invalidation globally:** makes the pad disappear on Honor/TCL-class devices. Gate it only if testing proves it helps and visibility is preserved.
- **Blindly raising `SCRATCH_MAX` to a huge square:** memory blow-up.
- **Replacing the renderer with AndroidX:** large integration, dependency, API floor, and no guarantee against active front-buffer tearing.
- **Double buffering:** violates the no-extra-frame requirement. Keep as a last-resort fallback for devices that cannot be fixed otherwise.

---

## 8. Minimal Testing Plan

### T0 — Capture device facts

- `adb shell getprop ro.hardware`
- `adb shell getprop ro.board.platform`
- `adb shell dumpsys SurfaceFlinger --list`
- `adb shell dumpsys SurfaceFlinger` and look for `AFBC` on the pad layer.
- Read `GlWetPad` log line `wet pad surface up on ...: <GL_RENDERER>` (`GlWetPad.kt:518`).
- Check whether `EGL_KHR_fence_sync`, `EGL_ANDROID_native_fence_sync`, `EGL_ANDROID_get_native_client_buffer`, and `EGL_ANDROID_front_buffer_auto_refresh` are present.

### T1 — Classify the artifact

Record a high-speed video (240/960 fps) with the debug HUD visible:

- Does the corruption occur at stroke start, during the stroke, or at pen-up?
- Is it horizontal bands, blocky tiles, flashes, or stale ink?
- Does it correlate with the pad’s `presents/s` and `lastDamage` (`GlWetPad.hud`, `GlWetPad.kt:702-716`)?
- Does it happen more on long vertical strokes (row tiles) or long horizontal strokes (column tiles)?
- Does it happen with Input Customization ON and OFF?
- Does it happen on all apps/notes or only PDF pages?

### T2 — Anisotropic scratch experiment

- Replace the per-axis `SCRATCH_MAX` with a pixel-budgeted anisotropic scratch.
- Keep the same single buffer and no new synchronization.
- Verify:
  - number of tiles per present from `lastDamage`/trace;
  - memory via `dumpsys meminfo`;
  - artifact count at 240 fps;
  - stroke quality unchanged.
- Pass if artifacts drop without latency or quality change, or if memory drops with no regression.

### T3 — Transition-only fence experiment

- Add an EGL fence after `clearSurface` (and after the first draw, if needed) and wait before `setLayerVisible(true)`.
- Add a fence before `covered = true`/`done` in `drawCover`, or before the hide in `wipe`.
- Measure:
  - start/end artifact count;
  - stroke-start latency with high-speed video;
  - whether the fence is available on the device.
- Pass if start/end artifacts drop with no measurable steady-state latency and no regression in stroke quality.

### T4 — AFBC / HardwareBuffer usage-flag spike

Only if T2/T3 fail and T0 shows a Mali/AFBC-sensitive device.

- Allocate one front `HardwareBuffer` with:
  - `USAGE_GPU_SAMPLED_IMAGE | USAGE_GPU_COLOR_OUTPUT | USAGE_COMPOSER_OVERLAY`;
  - plus `USAGE_FRONT_BUFFER` if supported (API 33+);
  - otherwise `USAGE_CPU_WRITE_OFTEN` (API 26+).
- Bind it through EGLImage/FBO.
- Present with `SurfaceControl.Transaction.setBuffer(..., fence)` on visibility transitions (and optionally per present).
- Compare artifact count, latency, memory, and stroke quality.
- Pass if AFBC artifacts disappear and latency is unchanged.

### T5 — Diagnostic controls (do not ship)

- Add `glFinish()` after a present and re-record. If artifacts vanish, the GPU/scanout race is confirmed. Remove `glFinish`; use the appropriate fence/usage path.
- Temporarily disable `surfaces.postInvalidateOnAnimation()` and re-record. If artifacts change, the container invalidation is an amplifier. Do not ship if the pad disappears.
- Temporarily call `eglSwapBuffers` after each present. If artifacts change, the driver is honoring swap; test carefully, but do not assume it fixes scanout.

### T6 — Regression gates

- Stroke geometry and smoothing unchanged.
- Input latency unchanged or improved.
- No dropped strokes, no pad blanking, no handover blink.
- Memory not higher than the current budget.
- CPU/GPU frame time not worse by more than noise.
- All existing unit tests still pass.
- Android 26+ fallback unchanged.

---

## 9. Approval Gates

1. **No source changes until one candidate is explicitly approved.**
2. Approve **T2** (anisotropic scratch + one front blit) first if the goal is the simplest no-latency change.
3. Approve **T3** (transition-only fence) separately if start/end artifacts are observed.
4. Approve **T4** (HardwareBuffer usage flags) only after T0/T1/T2/T3 evidence points to AFBC or persistent scanout artifacts.
5. Do not bundle multiple mechanisms into one change; each must be measured independently.

---

## 10. Exact References

### Current implementation

- `app/src/main/java/com/xnotes/gl/GlWetPad.kt:27-30` — front-buffer design statement: no queue, no fence, no refresh boundary.
- `app/src/main/java/com/xnotes/gl/GlWetPad.kt:162-163` — z-order and translucent format.
- `app/src/main/java/com/xnotes/gl/GlWetPad.kt:207-220` — child `SurfaceControl` layer / EGL window surface.
- `app/src/main/java/com/xnotes/gl/GlWetPad.kt:240-269` — `beginStroke`, clear/show without a fence.
- `app/src/main/java/com/xnotes/gl/GlWetPad.kt:329-354` — `coverWith`, cover handover.
- `app/src/main/java/com/xnotes/gl/GlWetPad.kt:360-393` — `wipe`, hide/clear timing.
- `app/src/main/java/com/xnotes/gl/GlWetPad.kt:406-414` — `setLayerVisible`.
- `app/src/main/java/com/xnotes/gl/GlWetPad.kt:434-444` — `standDown`.
- `app/src/main/java/com/xnotes/gl/GlWetPad.kt:466-486` — `drawCover`, `glFlush`, `covered=true`.
- `app/src/main/java/com/xnotes/gl/GlWetPad.kt:604-618` — `render`, `glFlush` only.
- `app/src/main/java/com/xnotes/gl/GlWetPad.kt:635-639` — `clearSurface`, `glFlush`.
- `app/src/main/java/com/xnotes/gl/GlWetPad.kt:649-666` — `enterSingleBuffer`.
- `app/src/main/java/com/xnotes/gl/GlWetPad.kt:676-679` — `setAutoRefresh`.
- `app/src/main/java/com/xnotes/gl/GlWetPadInk.kt:254-331` — damage draw.
- `app/src/main/java/com/xnotes/gl/GlWetPadInk.kt:295-330` — per-tile clear/draw/resolve/final blit.
- `app/src/main/java/com/xnotes/gl/GlWetPadInk.kt:382-402` — damage union / last tail.
- `app/src/main/java/com/xnotes/gl/GlWetPadInk.kt:470-493` — scratch allocation.
- `app/src/main/java/com/xnotes/gl/GlWetPadInk.kt:522-526` — per-axis `bucket`.
- `app/src/main/java/com/xnotes/gl/GlWetPadInk.kt:552-564` — `SCRATCH_MAX`, `SCRATCH_MIN`, outset.
- `app/src/main/java/com/xnotes/gl/ScratchTiles.kt:13-27` — tile partition.
- `app/src/main/java/com/xnotes/core/infinite/WetDamage.kt:20-30` — damage model comment.
- `app/src/main/java/com/xnotes/core/infinite/WetDamage.kt:70-100` — outward pixel mapping.
- `app/src/main/java/com/xnotes/ui/Editor.kt:1620-1621` — container invalidation while pad live.
- `app/src/main/java/com/xnotes/ui/Editor.kt:2874-2885` — front-buffer capability policy.
- `app/src/main/java/com/xnotes/canvas/FrontInk.kt:198-230` — `decide`.
- `app/src/main/java/com/xnotes/canvas/FrontInk.kt:260` — join + unbuffered dispatch.
- `app/src/main/java/com/xnotes/canvas/FrontInk.kt:320-327` — start + unbuffered dispatch.
- `app/src/main/java/com/xnotes/canvas/FrontInk.kt:341-430` — hold/capture/finish.
- `app/src/main/java/com/xnotes/canvas/InteractionController.kt:270-274` — `liveStroke = null` → `frontInk.abandon()`.
- `app/src/main/java/com/xnotes/canvas/CanvasView.kt:967-994` — `publishThen`, `setUnbufferedStylus`.
- `app/src/main/java/com/xnotes/EditorActivity.kt:279-319` — dispatch routing.
- `app/src/main/java/com/xnotes/EditorActivity.kt:459-485` — provisional resolve/replay.
- `app/src/main/java/com/xnotes/canvas/InputTouchRewriter.kt:153-190` — event rebuild/history.
- `app/build.gradle.kts:20-27` — `compileSdk`, `minSdk`, `targetSdk`.

### AndroidX comparison

- `androidx/graphics/lowlatency/GLFrontBufferedRenderer.kt:496-509` — single front buffer (`setMaxBuffers(1)`), usage flags, sync strategy.
- `androidx/graphics/lowlatency/FrontBufferSyncStrategy.kt:60-70` — fence only on invisible→visible; `glFlush` for visible front-buffer frames.
- `androidx/graphics/lowlatency/FrontBufferUtils.kt:39-44` — base usage flags.
- `androidx/graphics/lowlatency/FrontBufferUtils.kt:98-108` — `USAGE_FRONT_BUFFER` / `USAGE_CPU_WRITE_OFTEN` AFBC fallback.
- `androidx/graphics/opengl/GLFrameBufferRenderer.kt:407-431` — `setBuffer(..., syncFence)`.
- `androidx/graphics/opengl/FrameBufferRenderer.kt:102-153` — fence creation and fallback.
- `androidx/graphics/opengl/FrameBufferRenderer.kt:210-225` — `SyncStrategy` interface / `ALWAYS`.

### External precedent

- Paint Tool SAI front-buffer implementation: draws offscreen and copies to the front buffer in one blit to avoid half-drawn frames; uses `EGL_SINGLE_BUFFER` + `EGL_ANDROID_front_buffer_auto_refresh` (`FrontBuffer.java` in the SAI Pen project). This supports the “one completed composite/blit” direction, but it also shows that single-buffer presentation still requires care.

---

## 11. Bottom Line

The current writing quality and responsiveness come from the single-buffer, no-wait design. The artifact is a presentation problem, not a stroke problem.

The lowest-risk path that preserves everything:

1. **Anisotropic scratch + one front blit** — fewer writes to the scanned-out buffer, often less memory.
2. **Transition-only GPU fence** — protect clear→show and cover→hide without a per-frame wait.
3. **If artifacts persist on an AFBC-sensitive device:** single-buffer `HardwareBuffer` with `USAGE_FRONT_BUFFER` / `USAGE_CPU_WRITE_OFTEN` and `setBuffer(..., fence)`.

Do not use continuous `glFinish`, continuous fences, disabled auto-refresh, globally removed container invalidation, double buffering, or a wholesale AndroidX renderer replacement as the first move. They either add latency, risk regressions, or do not address the actual active front-buffer race.

No implementation should start until one candidate and its test plan are explicitly approved.
