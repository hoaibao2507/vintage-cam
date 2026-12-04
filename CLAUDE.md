# Vintage Cam

Android camera app that renders photos like an early-2000s CCD compact (Canon IXUS, Sony Cyber-shot, Fuji FinePix, Nikon Coolpix, Kodak EasyShare). Kotlin, Jetpack Compose, CameraX, OpenGL ES 3. UI text is Vietnamese; code and comments are English.

## Modules

- `filter/`: pure Kotlin/JVM, no Android. It holds the whole image look, so it can be tested and previewed on a desktop.
- `app/`: the Android app (camera, GPU viewfinder, UI, saving, self-update).

## The one rule: CPU and GPU must stay in step

`VintageEngine` (CPU, `filter/`) renders saved photos and the "LCD" viewfinder. `GlViewfinder.FRAGMENT_SHADER` (GPU, `app/`) renders the smooth viewfinder. They apply the **same steps in the same order**. Any change to one must be mirrored in the other, and both read their parameters from the same `Look` and the same per-picture `Scene`.

Pipeline order (both sides):
0. **Lens accessories** (`Lens.kt`, user settings, not scaled by intensity): the fisheye (`Look.fisheye`) bends the picture first, a full-frame (diagonal) fisheye that keeps the corners (source radius = tan(ρΘ)/tanΘ of the half diagonal, Θ = `Lens.FISHEYE_ANGLE`); on the CPU it remaps the pixels and the `Scene` (person mask, subject) with them (`Lens.fisheyeScene`), on the GPU every camera read goes through `lensUv`.
1. **Optics**: lateral chromatic aberration (`Preset.aberration`), then unsharp mask / soften, with a centre amount `Look.softK` and a corner amount `Look.softKEdge` (from `Preset.edgeSoftness`) blended by squared radius (sharpening, k > 0, is cut by `Scene.skinGuard` × `Scene.skin` on skin), then micro-contrast (`Preset.microContrast`, a wider second mask), then the edge blur accessory (`Look.edgeBlur`): a wide blur (`Lens.EDGE_BLUR_SIGMA` of the short side, taken small from the lens image before the optics, like the glow map) mixed in by `Lens.edgeWeight` of the squared radius.
2. **Colour**: the scene step (flash light map `Scene.light`, then the highlight shoulder `Scene.shoulder` on the brightest channel, one factor for all channels), then one 3D LUT lookup (`Preset.grade`), mixed with the scene-adjusted input by `Look.intensity`.
3. **Finish**: glow/bloom (built small and blurred) → vignette → grain (per-pixel, or clumped value noise when `Preset.grainSize` > ~1.2 px; weighted toward the shadows, or spread over every tone by `Preset.grainEven`) + chroma noise (soft blotches of `Look.CHROMA_SIZE`). Noise patterns have a fixed size relative to the picture; when a cell is under a pixel the amount is scaled by the cell size (`Look.cellScale`), so a 1440 px viewfinder and a 4000 px photo shown fit-to-screen carry the same grain.

The GPU drops work when `PowerGuard` reports heat (thermal status, or the 10 s thermal-headroom forecast, polled while the app is on screen) or Battery Saver (`quality` q): q≥1 drops sharpening, edge softness and micro-contrast; q≥2 also drops glow and aberration. The sensor is also capped (24 fps warm, 15 fps hot) through `VintageCamera.setMaxFrameRate`, sent together with white balance and the AE lock in one Camera2 interop request (`applyInterop`). Saved photos always get everything.

Before/after: holding the chosen look on the dial sets `compare` on both viewfinders (`GlViewfinder.compare`, `VintageCamera.compare` for LCD), which draw with `Look.original()` (intensity 0, no effects or accessories, neutral softness), no scene and no date stamp. Photos are never affected.

The `Scene` (smart look and simulated flash, `filter/Scene.kt`) is worked out per picture by `SceneAnalyzer`: the shoulder is fitted to the skin highlights only (walls and sky may still clip) so faces stay under the look's clip point (`Preset.clipLevel`); the flash (`Preset.flash`, FLASH only) lifts the subject, drops the background with distance and adds a hot spot. The viewfinder's scene comes from the small tone-reference frames (eased over frames) with a centred stand-in subject. Saved photos also get a person mask (`SubjectMask` from ML Kit selfie segmentation, `app/camera/SubjectFinder.kt`), so their subject and skin follow the actual person: the one deliberate difference from the viewfinder. A real flash that fired (EXIF) turns the simulated one off.

The GPU approximates the CPU's box blurs with a few taps of matching spread (variance): the micro-contrast mask is the centre plus four diagonal taps at `Look.microRadius` × √(5/12) (`MICRO_TAP_SPACING`). Keep that match if a radius changes. With the fisheye on, the GPU's optics taps sit around the bent read point at their usual texture spacing (the CPU's are in the bent picture's pixels); the aberration is done exactly through `camUv`.

## Colour engine (`filter/`)

- `Preset.kt`: `Preset` (one look's parameters) and `Presets` (the 10 built-in looks: IXUS, FLASH, MEMORY, CYBER, FINEPIX, COOLPIX, EASYSHARE, FRESH, DIGI, MONO/"B&W"; `ALL`, `byId`, `fromLut`, `warmUp`). Each look's KDoc states the camera character it aims for. These are the user's target descriptions, so keep them in sync when retuning.
- `ColorGrade.kt`: the colour pipeline per pixel (`apply`) and its bake into a 33³ LUT (`bake`). Steps: white balance × exposure → 3×3 channel mixer → **per-hue tune** → (mono) → tone curve (`Preset.tone`) → saturation → shadow/highlight tint.
  - `HueTune` / `HueBand`: 8 hue ranges in OkLCh (centres in `HueTune.CENTERS`: red 25°, orange 60°, yellow 105°, green 142°, aqua 195°, blue 255°, purple 295°, magenta 335°). Each band has hue shift (degrees), sat (relative chroma) and lum (relative lightness), blended smoothly between neighbours. The edit fades out for near-greys (`CHROMA_FULL`).
  - Added chroma is soft-limited toward the sRGB gamut edge, and boosts fade out above `HIGHLIGHT_KNEE`. Without this, bright yellows produced steep regions that a 33³ LUT cannot represent. Test `bakedLutMatchesThePipeline` guards it (p99 < 2 levels).
  - In MONO the hue tune runs before the grey conversion, so it acts like a lens colour filter (orange filter: lighter skin, darker sky).
- `Preset.grade` is a lazy LUT (an imported `.cube` LUT is used as is). `Presets.warmUp()` (called in `MainActivity.onCreate`) bakes all of them on a background thread. `PresetSwatch` calls `ColorGrade.apply` directly so the UI thread never bakes.
- `Scene.kt`: `Scene` (per-picture adaptation, formulas shared with the shader), `SceneAnalyzer`, `SubjectMask`.
- `Look.kt`: a preset plus user tweaks (`smart` = the smart look setting) (intensity scales grain, vignette, glow, micro-contrast, edge softness and aberration). Sharpness = preset base `Preset.softness` + the user's slider as an offset from `Look.DEFAULT_SOFTNESS`.
- `Lens.kt`: the lens accessories (fisheye, edge blur), their formulas shared with the shader.
- `Lut3D.kt`: `.cube` parser and trilinear sampler (also the GPU texture data, RGB16F).
- `ToneMatch.kt`: histogram-matches the still capture to a preview frame before the look (phones tune preview and still ISP differently). In SMOOTH mode that reference frame is read back from the GPU itself (`GlViewfinder.onReference`, shader pass 3: the raw camera texture, uncropped, read back a frame late through a pixel buffer so the CPU never waits on the GPU), not from an ImageAnalysis stream: the external texture and CameraX's RGBA conversion turn YUV into RGB differently, which used to give photos a different contrast than the viewfinder. LCD mode uses its own analysis frames, which are also what it shows.
- `DateStamp.kt`: seven-segment date imprint drawn into pixels.

## App (`app/src/main/java/com/vintagecam/app/`)

- `MainActivity.kt`: entry; Compose root, volume-key shutter, LUT warm-up.
- `camera/VintageCamera.kt`: CameraX wrapper. SMOOTH mode = Preview → `GlViewfinder`; LCD mode = small ImageAnalysis frames through `VintageEngine` on the CPU. Capture → `ToneMatch` → `PhotoDeveloper`. Per shot: a quick look (small decode, tone curves, person mask, scene) runs while the full-size JPEG is already decoding; the full photo is developed on `developExecutor` and encoded on `saveExecutor` (into memory, then written to MediaStore in one piece with the EXIF block spliced in by `JpegExif`), with at most one developed photo waiting there. Stills use `CAPTURE_MODE_MINIMIZE_LATENCY`, not zero shutter lag: ZSL's always-running full-resolution ring buffer lowered the viewfinder's frame rate. `focusAt(lock = true)` (long press) holds focus (no auto-cancel) and exposure (`CONTROL_AE_LOCK`) until the next tap or a rebind (`aeAfLocked`). The optional "Xóa phông" setting binds through CameraX Extensions (`ExtensionMode.BOKEH`), the phone maker's portrait mode, only where the phone offers it (`bokehSupported`); Camera2 options (white balance, fps cap) may be refused under it.
- `camera/GlViewfinder.kt`: GLSurfaceView renderer. Shaders are string constants at the bottom (`VERTEX_SHADER`, `FRAGMENT_SHADER`, blur shaders). Uniforms are set in `draw()`. It also renders the blurred "frost" behind glass UI panels.
- `camera/PhotoDeveloper.kt`: applies the look + date stamp and saves the JPEG to MediaStore (the look and strength go into EXIF ImageDescription, `describe`); also re-develops imported photos (`decodeImport`, `previewImport` for the import screen, `importPhoto`).
- `camera/SubjectFinder.kt`: person mask for saved photos (ML Kit selfie segmentation, model bundled in the APK).
- `camera/PowerGuard.kt` (thermal/battery back-off), `camera/LutStore.kt` (imported `.cube` looks), `camera/Gallery.kt` (reads back the app's photos and their `Info` for the viewer).
- `settings/AppSettings.kt`: settings data class, enums, and `SettingsStore` (SharedPreferences → StateFlow).
- `ui/CameraScreen.kt`: the main screen (top bar, viewfinder, tune panel, dock with the look dial and shutter); also owns delete-with-undo for the viewer. The saving ring around the thumbnail only appears once photos have been saving for `SLOW_SAVE_MS` without a break. `ui/ViewfinderOverlays.kt`: the viewfinder's gesture detector (tap focus, long-press AE/AF lock, vertical drag = exposure while the focus mark is up, pinch zoom), the focus mark with its exposure scale, and the LCD status strip (`ShotEstimate` for the photo count). `ui/PresetCarousel.kt`: the endless look dial (hold the centre look = compare). `ui/PhotoViewer.kt`, `ui/Photo.kt`: in-app viewer (pull down to close, undo delete, info card) and film strip. `ui/ImportFlow.kt`: re-colouring gallery photos (pick the look on the first photo, then a stoppable batch). `ui/DeviceTurn.kt`: the UI stays portrait; icons turn with the phone (`turnWithDevice`, fed by `MainActivity`'s orientation listener). `ui/SettingsSheet.kt`. `ui/Widgets.kt`: design tokens (colours, type, motion) and shared glass widgets.
- `update/AppUpdater.kt`: self-update from the GitHub Releases that CI publishes.
- `app/src/main/baseline-prof.txt`: hand-written Baseline Profile (all of `com/vintagecam/**`), installed on the phone by `profileinstaller` (comes with Compose).

## Build, test, preview

JDK 17 is required. If `JAVA_HOME` is not set, set it for the command (see the local memory for this machine's path).

```bash
./gradlew :filter:test                 # engine unit tests + contact sheet
./gradlew :app:compileDebugKotlin      # quick compile check of the app
./gradlew :app:testDebugUnitTest       # app unit tests (pure helpers, shader compile check)
./gradlew :app:assembleDebug           # APK
```

- `:filter:test` also renders `samples/out/contact_sheet.jpg`: every look over the photos in `samples/` (not committed; the test skips if empty). Use it to judge colour changes; inspect 100 % crops for optics and grain. It applies the `Scene` as the app does, minus the person mask (no segmentation on a desktop). `smart_compare.jpg` shows FRESH and FLASH with and without the scene.
- The GLSL shaders are compiled by the phone's driver at runtime. `ShaderCompileTest` compiles and links them with `glslangValidator` (skipped if it is not installed; CI installs it and sets `REQUIRE_GLSLANG=1`). That catches syntax and interface errors, not driver quirks or wrong output, so shader changes still need a run on a phone.
- CI (`.github/workflows/build-apk.yml`): every push to `main` runs `:filter:test :app:testDebugUnitTest :app:assembleRelease` and publishes `VintageCam-1.0.<run>.apk` as a GitHub Release, which `AppUpdater` installs. Version = `1.0.<CI run number>`.
- APK size: the release build ships `arm64-v8a` only (`ndk.abiFilters` in `app/build.gradle.kts`, ~25 MB). ML Kit's segmentation runtime `libxeno_native.so` is 16–22 MB per ABI, so all four ABIs made it ~78 MB. Debug keeps every ABI so emulators still work; the release APK does not install on 32-bit or x86 devices.

## Conventions

- Comments explain why, in plain English; keep KDoc on public parameters (preset fields document their units and ranges).
- Repo files use LF (`.gitattributes` `text=auto`); avoid rewriting whole files with CRLF.
- Solo project: commits go straight to `main` with a descriptive title line plus a paragraph body.
