# Vintage Cam — Project Memory & Navigation Map

Android CCD-compact camera app (Canon IXUS, Sony Cyber-shot, Fuji FinePix, Nikon Coolpix, Kodak EasyShare, plus simulated `FLASH`/`FLASH+` relighting). Kotlin 2.5.0, Jetpack Compose (`2026.12.00`), CameraX 1.7.0, OpenGL ES 3, LiteRT 2.5.0, ML Kit Selfie Segmentation. **UI text is Vietnamese; code and comments are English.**

Read this file instead of scanning the repo. Open only the specific files listed under **Where to work** for the current task.

## Modules & Stack

- `filter/`: pure Kotlin/JVM (no Android). Complete image-look engine, desktop-testable via `:filter:test`.
- `app/`: Android app (`minSdk 29`, `targetSdk 35`, `compileSdk 37.1`, AGP `9.5.3`, Java 17). Release APK ships `arm64-v8a` only with R8 + shrinkResources (`app/build.gradle.kts`).
- Versions: single source of truth in `gradle/libs.versions.toml`.
- Bundled ML assets (`app/src/main/assets/`, kept uncompressed via `noCompress += listOf("tflite", "binarypb")`):
  - `modnet.tflite` (~26 MB) — 512×512 NCHW portrait matting (primary person matte).
  - `depth_anything_v2_small_wi8_afp32.tflite` (~27.7 MB) — 686×518 NCHW relative inverse depth (primary 3D depth for `FLASH+` relighting; INT8 weights / FP32 interface, Apache-2.0).
  - `midas_small_256_fp16.tflite` (~33 MB) — 256×256 fallback depth model if Depth Anything V2 fails to load.

## Architecture: Lightweight Preview vs Full Capture/Import

- **Live preview** (`VintageCamera` + `GlViewfinder`): intentionally lightweight (no live `ImageAnalysis` / MODNet inference stream; `GlViewfinder.relightAt` skips heavy 8-tap `BaseLuma` and 4-tap specular fetches). Keeps framing cool and smooth at 30–60 FPS while showing LUT, vignette, grain, bloom, and rough flash falloff.
- **Capture & Import** (`PhotoDeveloper` → `CaptureGlRenderer` with CPU `VintageEngine` fallback): runs the full pipeline — 2-pass ROI MODNet + `Depth Anything V2 Small` (686×518) + linear-space diffuse fill + 3D surface normals (`max(w, h) >= 400`) + positive-only specular sheen + highlight roll-off (`knee = 0.84`) + bloom + high-threshold CCD halation (`RGBA16F` FBO, `RGBA8` fallback).

## Core Order (CPU ↔ GPU Capture Parity)

`VintageEngine` (CPU, `filter/`) and `CaptureGlRenderer` (GPU offscreen, `app/`) **apply the same steps in the same order**, reading from the same `Look` and `Scene`:

1. **Optics**: lateral chromatic aberration (`Preset.aberration`) → unsharp mask / soften (`Look.softK` centre, `Look.softKEdge` corners; sharpening cut on skin by `Scene.skinGuard × Scene.skin`) → micro-contrast (`Preset.microContrast`; GPU uses 4 diagonal taps at `microRadius * 0.6455f`, i.e., `MICRO_TAP_SPACING`).
2. **Colour**: `Scene` step (`Scene.light` flash map / `FLASH+` linear-light relighting with `uMask` + `uDepth` + positive-only specular, then `Scene.shoulder` highlight shoulder on max channel) → 33³ 3D LUT (`Preset.grade`), mixed by `Look.intensity`.
3. **Finish**: glow/bloom → high-threshold CCD halation (when `glowAmount > 0 && scene.relight > 0`) → vignette → grain (scaled by `Look.cellScale` for resolution invariance) + chroma noise.

Thermal/battery back-off: `PowerGuard` sets `GlViewfinder.setQuality(q)` (`q≥1` drops sharpening/edge softness/micro-contrast; `q≥2` drops glow/aberration) and caps sensor FPS to 24 only when hot (`VintageCamera.setMaxFrameRate` via `applyInterop`). Saved photos always run the full pipeline. Before/after hold on dial sets `GlViewfinder.compare` (`Look.original()`).

## Where to Work (File Map)

| Task / Feature | Primary Files | Key Symbols / Notes |
|---|---|---|
| **Built-in looks & tuning** | `filter/.../filter/Preset.kt` | 10 presets: `IXUS`, `FLASH`, `FLASH_PLUS` (`flash_plus`), `GRD`, `FXN_R`, `GOLD`, `SUPERIA` (adaptive 3-LUT: natural/indoor/flash), `MEMORY`, `CYBER`, `DIGI`. `sharpCopy` strips grain/bloom/blur/CA for `keepSharpness`. Keep KDoc character descriptions in sync. |
| **Color math & 3D LUT** | `filter/.../filter/ColorGrade.kt`, `Lut3D.kt`, `filter/src/main/resources/luts/*.bin` | `apply` / `bake` (33³ LUT with per-channel CCD highlight clip & well-bleed) + `Lut3D` **tetrahedral** `sample`/`sample8` + `parseBinary`/`loadResource`. Gamut soft-limit + `HIGHLIGHT_KNEE` keep LUT error < 2 levels (`bakedLutMatchesThePipeline`). |
| **Look & user tweaks** | `filter/.../filter/Look.kt` | `Look` (incl. `iso` log₂ scaling for luma grain & CCD chroma blotches around ISO 400), `keepOriginalSharpness()`, `original()`, `DEFAULT_SOFTNESS`. |
| **Scene, flash & FLASH+ relighting** | `filter/.../filter/Scene.kt`, `VintageEngine.kt`, `DepthMap.kt` | `Scene`, `SceneAnalyzer`, `SubjectMask` (`near`, `tight`), `relightPixel` (reflectance-safe smooth-base Xenon flash over mask-weighted `BaseLuma` with dark-material protection & highlight taper), depth-aware foreground falloff. Saved photos feed chroma-first `ShadowDenoise` into `relightPixel`. **Mirror any formula change in `GlViewfinder.kt` (`uRelightIntrinsic`, `uBaseX`, `uBaseY`).** |
| **Edge-preserving matting & denoising** | `filter/.../filter/GuidedFilter.kt`, `ShadowDenoise.kt` | `GuidedFilter.refineToBytes` (3-ch RGB Fast Guided Filter snapping low-res masks to full-res edges). `ShadowDenoise` (multi-scale chroma denoise + gentle deep-shadow luma speckle coring so `FLASH+` preserves fine texture). |
| **Tone matching preview ↔ still** | `filter/.../filter/ToneMatch.kt` | Histogram-matches still capture to GPU-readback raw frame (`GlViewfinder.onReference`, pass 3). |
| **Date stamp** | `filter/.../filter/DateStamp.kt` | Seven-segment pixel imprint. |
| **LiteRT 2.5.0 inference wrapper** | `app/.../camera/LiteRtRunner.kt` | `CompiledModel` loader with dedicated single-thread affinity, GPU (`preferFp32Gpu` for Depth Anything V2, FP16 for MODNet) + persistent cache in `codeCacheDir`, emulator SwiftShader skip, XNNPACK CPU fallback, reusable `TensorBuffer`s. |
| **Person matting (MODNet + ML Kit)** | `app/.../camera/SubjectFinder.kt` | `find()` (2-pass ROI zoomed MODNet 512×512 → ML Kit Selfie fallback with flip TTA). Runs on Capture & Import only (not live preview). |
| **3D depth estimation (Depth Anything V2)** | `app/.../camera/DepthFinder.kt` | `find()` runs `depth_anything_v2_small_wi8_afp32.tflite` (686×518 NCHW, `preferFp32Gpu = true`) via `LiteRtRunner` with MiDaS 256 fallback + `DepthMap.normalizeRobust` / `refineWithGuide`. |
| **Live GPU viewfinder & shaders** | `app/.../camera/GlViewfinder.kt` | GLSurfaceView renderer, lightweight `FRAGMENT_SHADER` (`relightAt` drops 8-tap `BaseLuma` + 4-tap specular; `MICRO_TAP_SPACING`), frost blur behind glass UI. |
| **CameraX & capture pipeline** | `app/.../camera/VintageCamera.kt` | Preview → `GlViewfinder` (no live `ImageAnalysis` / MODNet stream). Capture (`CAPTURE_MODE_MAXIMIZE_QUALITY`, JPEG 100) → `ToneMatch` (skipped on `FLASH+` to keep full ISP dynamic range) → `PhotoDeveloper` (quick preview + full-res `developExecutor` → `saveExecutor` + `JpegExif`). Handles AE/AF lock, Bokeh extension, `applyInterop`. |
| **Developing, saving & EXIF** | `app/.../camera/PhotoDeveloper.kt`, `CaptureGlRenderer.kt`, `JpegExif.kt`, `Gallery.kt`, `LutStore.kt`, `PowerGuard.kt`, `FrameRates.kt` | `prepare`, `sceneOf` (accepts `cachedMask`/`cachedDepth`), `exifIso`, linear DNG (`RGBA_F16` `LINEAR_EXTENDED_SRGB`) import, `CaptureGlRenderer` (offscreen EGL ES 3.0 + PBO + full-res `RGBA16F` linear/relight intermediate + `RGBA16F` glow/halation + RGB-guided `uMask` + `uDepth`; also runs when `ToneMatch` is pre-applied; CPU fallback), MediaStore save + EXIF splice. |
| **Settings & persistence** | `app/.../settings/AppSettings.kt` | `AppSettings` (incl. `smart`, `keepSharpness` / "Giữ nét gốc", `bokeh`, `lowLight`, `wb`, `ev`), `SettingsStore` (SharedPreferences → `StateFlow`). |
| **Main camera UI & gestures** | `app/.../MainActivity.kt`, `ui/CameraScreen.kt`, `ui/ViewfinderOverlays.kt`, `ui/PresetCarousel.kt`, `ui/PresetSwatch.kt`, `ui/SettingsSheet.kt`, `ui/Widgets.kt`, `ui/DeviceTurn.kt` | `MainActivity` warms LUTs (`Presets.warmUp()`), handles volume shutter & orientation (`turnWithDevice`). `PresetSwatch` calls `ColorGrade.apply` directly. |
| **Gallery import & batch develop** | `app/.../ui/ImportFlow.kt` | Multi-photo `HorizontalPager` + batch strip with per-item status badges, `PREVIEW_SIDE = 1600`, `THUMB_SIDE = 220`, `STRIP_THUMB_SIDE = 140`, `IMPORT_MAX_SIDE = 8192`, `IMPORT_JPEG_QUALITY = 99` (always preserves native res up to 8K & native sharpness). Stays on screen after saving and uses a dynamic queue so users can keep importing/enqueuing more photos mid-save. Reuses preview mask/depth when saving. |
| **Photo viewer** | `app/.../ui/PhotoViewer.kt`, `ui/Photo.kt` | Pull-down close, undo delete, info card, pre-decodes neighbours, hides `GlViewfinder` (`hidden = true`, unbinds after 1.5 s). |
| **Self-updater & CI** | `app/.../update/AppUpdater.kt`, `.github/workflows/build-apk.yml` | Push to `main` (ignoring `**.md`, `samples/**`) builds release APK `VintageCam-1.0.<run>.apk` + `version.json` on GitHub Releases. |
| **Tests** | `filter/src/test/...`, `app/src/test/...` | `LookTest`, `Lut3DTest`, `SceneTest`, `FilterPreviewTest` (contact sheet); `ShaderCompileTest` (needs `glslangValidator`; CI sets `REQUIRE_GLSLANG=1`), `CropSizeTest`, `FrameRatesTest`, `JpegExifTest`, `SubjectFinderTest`, `DeviceTurnTest`, `AppUpdaterTest`. |

*(Package roots: `filter/src/main/kotlin/com/vintagecam/filter/` and `app/src/main/java/com/vintagecam/app/`.)*

## Critical Gotchas

- **R8 & release ML**: Keep `app/proguard-rules.pro` rules for `ComponentRegistrar`, `com.google.mlkit.**`, mediapipe/segmentation, and `org.tensorflow.lite.**`; otherwise release APKs silently break segmentation and fall back to an unmasked circle.
- **Uncompressed models**: Keep `noCompress += listOf("tflite", "binarypb")` in `app/build.gradle.kts` so `AssetManager.openFd` succeeds.
- **LiteRT thread safety**: Never touch `CompiledModel` or `TensorBuffer` outside `LiteRtRunner`'s single daemon thread (GPU GL/CL context affinity).
- **Shaders**: `ShaderCompileTest` checks syntax/interfaces only; visual shader changes still need a phone test.
- **Line endings & git**: Repo uses LF (`.gitattributes` `text=auto`). Solo project — commit straight to `main` with a clear title + body. Note: `.md`-only pushes do not trigger CI.

## Commands (JDK 17 required)

```powershell
./gradlew :filter:test                 # engine tests + samples/out/contact_sheet.jpg (if samples/ present)
./gradlew :app:compileDebugKotlin      # fast app compile check
./gradlew :app:testDebugUnitTest       # app unit tests + glslang shader compile (if installed)
./gradlew :app:assembleDebug           # debug APK (all ABIs)
```

## Keeping This File Fresh

When adding/removing files, changing bundled models, dependencies, pipeline steps, or settings flags, update `AGENTS.md` in the same task (keep it concise and under 24 KB).
