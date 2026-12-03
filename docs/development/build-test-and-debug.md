# Build, Test and Debug

Status: **Verified** against `build.gradle.kts`, `app/build.gradle.kts`, Gradle wrapper, and the
working environment. This repo is normally edited from WSL but built with the Windows toolchain.

## Toolchain (pinned)

- JDK 17 (build scripts target Java 17)
- Android compileSdk/targetSdk 36, minSdk 26
- NDK `27.0.12077973`, CMake `3.22.1`
- AGP `8.13.2`, Kotlin `2.2.21`, Gradle `8.13`
- ABIs: `arm64-v8a`, `armeabi-v7a`, `x86_64`
- UI: Jetpack Compose (`compose BOM` from `gradle/libs.versions.toml`), Material 3

`local.properties` is gitignored and points at the Windows Android SDK. Do not commit it.

## Running Gradle from WSL

Do **not** run `./gradlew` from WSL. The Windows `sdk.dir` and toolchain do not line up with a Linux
JDK. Use `cmd.exe`:

```bash
cd /mnt/d/xnotes/v1/xnotes-android
cmd.exe /c "gradlew.bat :app:testDebugUnitTest --offline --console=plain"
cmd.exe /c "gradlew.bat :app:assembleDebug --offline --console=plain"
```

Run both gates before declaring a change done:

```bash
cmd.exe /c "gradlew.bat :app:testDebugUnitTest :app:assembleDebug --offline --console=plain"
```

`--offline` works when dependencies are cached. Omit it only when adding/changing dependencies.

## Single tests

From a Windows shell:

```bat
gradlew.bat :app:testDebugUnitTest --tests "com.xnotes.canvas.RulerTest"
gradlew.bat :app:testDebugUnitTest --tests "com.xnotes.canvas.GeometryGuideTest"
gradlew.bat :app:testDebugUnitTest --tests "com.xnotes.settings.SettingsTest"
```

From WSL wrap in `cmd.exe /c`. There is no `androidTest` source set; verification is JVM unit tests
plus `assembleDebug`.

Tests live under `app/src/test/java` mirroring production packages. High-signal areas:

- ink geometry: `core/stroke/*Test`, `core/infinite/StrokeTessellatorTest`,
  `core/infinite/WetRunMeshTest`, `core/infinite/ItemMesherTest`, `canvas/WetInkCacheTest`,
  `canvas/LiveInkParityTest`
- paged caches/PDF scheduling: `canvas/CacheBandTest`, `canvas/MemoryPressureCacheTest`,
  `canvas/PdfRenderSchedulingTest`, `canvas/PdfColorFilterTest`
- infinite canvas: `core/infinite/*Test`, `canvas/RulerTest`
- tools/settings: `core/tools/ToolsTest`, `core/tools/ToolbarLayoutTest`,
  `core/tools/InputCustomizationTest`, `settings/SettingsTest`, `settings/SettingsBackupTest`
- geometry: `canvas/RulerTest`, `canvas/GeometryGuideTest`

No instrumentation/device test suite exists in this repo.

## Lint status

At the time of writing, `:app:lintDebug` fails on a large pre-existing backlog (first error:
`platform/AndroidRenderer.kt` call requires API 29 for `Paint.setBlendMode`, while minSdk is 26).
Treat lint as informational unless the task is lint cleanup. Do not claim a regression solely from
that failure.

## Install / run

```bat
gradlew.bat :app:assembleDebug
adb install -r app\build\outputs\apk\debug\app-debug.apk
```

Debug builds use application id suffix `.debug` (`com.xnotes.debug`). `adb` is available through
`cmd.exe`; no device was connected during recent documentation work.

## Debug tools

- Four-finger tap toggles the canvas debug HUD (`DebugOverlay`) on both surfaces.
- Log tags: `xnotes.input`, `xnotes.ink`, `xnotes.save`, `xnotes.gl`, `xnotes.ime`.
- `xnotes.ink` logs the chosen ink path (page cache/wet cache/live GL pad/sharp viewport), cache cap,
  blit exactness and MSAA.
- `xnotes.input` logs provisional classification resolution/latency and fallbacks.
- `PdfiumDocument.hud` and GL `GlStats` provide PDF/GL counters in the HUD.

## Release / F-Droid

`app/build.gradle.kts` is tuned for F-Droid reproducible builds:

- release is minified + resource-shrunk (R8); ProGuard keeps are intentionally narrow
  (`app/proguard-rules.pro`),
- AGP dependency-metadata block is excluded (`dependenciesInfo`),
- baseline profile tasks are disabled because they are not reproducible across hosts,
- release signing reads gitignored `keystore.properties` when present; F-Droid builds unsigned and
  verifies against the published signed APK,
- native packaging uses legacy packaging for compressed tree-sitter tables.

Do not casually change signing, dependency-info, baseline-profile disabling, packaging, or R8 keeps.

## Line endings

Some source files are CRLF and there is no `.gitattributes`. Preserve their endings; editors that
rewrite to LF produce whole-file diffs. Current CRLF files include:

```text
app/src/main/java/com/xnotes/EditorActivity.kt
app/src/main/java/com/xnotes/canvas/InteractionController.kt
app/src/main/java/com/xnotes/core/tools/ToolbarLayout.kt
app/src/main/java/com/xnotes/settings/Preferences.kt
app/src/main/java/com/xnotes/ui/Editor.kt
app/src/main/java/com/xnotes/ui/InfiniteEditor.kt
app/src/main/java/com/xnotes/ui/InfiniteInteraction.kt
app/src/main/java/com/xnotes/ui/Labels.kt
app/src/main/java/com/xnotes/ui/Toolbar.kt
app/src/main/java/com/xnotes/ui/ToolbarCustomizer.kt
app/src/main/java/com/xnotes/ui/icons/XnotesIcons.kt
app/src/main/res/values/strings.xml
```

## Native code

`app/src/main/cpp` contains vendored PDFium and tree-sitter plus `CMakeLists.txt`/`pdfium.cmake`.
Use `tools/pdfium-sync.sh` / `tools/pdfium_vendor.py` for PDFium changes; avoid hand-editing
vendored sources.
