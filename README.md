# Marvelous Marble

Android live wallpaper that renders a 3D Earth with Filament. The wallpaper
shows seasonal day cube maps, night city lights,
atmosphere, ocean specular, NASA MODIS cloud cover with bundled detail
shading, an aurora curtain driven by the real planetary Kp index, and a "you
are here" location marker.

## Current State

- Kotlin Android app with a direct Filament live-wallpaper renderer.
- The application owns the shared location provider and refresh scheduler.
- Networking runs directly on `Dispatchers.IO` through Android HTTPS connections.
- NOAA and bundled country data use small format-specific parsers.
- Date/time math uses `java.time`.
- Runtime permission screen is a plain `View`.
- Seasonal Earth uses Google cloud imagery with a NASA GIBS MODIS fallback.
- Aurora activity is polled from the NOAA SWPC planetary Kp-index feed while
  the wallpaper is visible, and paused otherwise.
- The location marker shares one app-scoped `UserLocationEarth` instance
  across every wallpaper engine (home, lock screen, preview) in
  the process, instead of each engine loading its own permission/location
  state.
- Release builds are signed with the debug signing config.
- Runtime checked on a connected Android phone after release install.
- Default app strings are English.

## Requirements

- Bazel 9.1.1 (pinned in `.bazelversion`).
- Git LFS for textures, the Earth mesh, and precompiled Filament materials.
- JDK 17 for the Bazel Kotlin/Java toolchains.
- Android SDK API 36 installed (`android-36` platform and `36.0.0` build-tools).
- Android NDK 25b+ installed (arm64 CC toolchain for the platform-based build).
- `ANDROID_HOME` pointing to the Android SDK root and `ANDROID_NDK_HOME` to the NDK.

## Build

Fetch the binary assets after cloning the repository:

```sh
git lfs install --local
git lfs pull
```

Copy the user-specific Bazel config template and fill in your local paths:

```sh
cp user.bazelrc.template user.bazelrc
# edit user.bazelrc
```

Then build the release APK:

```sh
bazel build //:app --compilation_mode=opt
adb install -r bazel-bin/app.apk
```

If you prefer to keep paths in environment variables instead of `user.bazelrc`,
export them in your shell (see the comments in `user.bazelrc.template`).

Generated APK:

- Release: `bazel-bin/app.apk`

Open **Live wallpapers** in Google Wallpapers, or launch Android's live
wallpaper picker over ADB:

```sh
adb shell am start -a android.service.wallpaper.LIVE_WALLPAPER_CHOOSER
```

Choose **Earth**, **Earth Detail**, or **Seasonal Earth** and tap **Set wallpaper**.

## Live wallpaper collection

Marvelous Marble installs all three live wallpapers in a single APK. Each
entry opens its own preview. Use the preview gear to enable approximate
location for the entire app. Earth uses the time zone or region as a fallback.

- **Earth** uses the imported day, night-light and cloud textures for a full
  view of the rotating globe.
- **Earth Detail** shares the same three textures and holds a close view
  centered on the viewer's location as the sunlight changes.
- **Seasonal Earth** uses the original seasonal surface textures with satellite
  clouds from Google or NASA GIBS. This entry keeps the original Android
  service name so Android can still resolve it after an upgrade.

All three use the NOAA aurora feed. Bazel packages the textures in
`assets/astronomy/` and `assets/earth/`, the Earth mesh, and the compiled
materials in `assets/filament/` directly into the APK. Git LFS stores these files.

## Test

Run the unit tests with Bazel:

```sh
bazel test //:app_test
```

## Toolchain

| | Version |
|---|---|
| Bazel | **9.1.1** |
| rules_android | **0.7.3** |
| rules_android_ndk | **0.1.5** |
| Android NDK | **27.2.12479018** |
| rules_kotlin | **2.4.0** |
| rules_jvm_external | **7.0** |
| Kotlin | **2.4.0** |
| compileSdk / targetSdk / minSdk | **36** / **36** / **36** |
| JVM target | **17** |
| Filament | **1.72.0** |
| Kotlin Coroutines | **1.11.0** |
| HTTP | Android `HttpsURLConnection` on `Dispatchers.IO` |

Application id and package: `com.phuchienngo.marblemarvelous`.

## Architecture

- `MarbleApplication.kt` provides the application-scoped objects used by the
  wallpaper services and the location settings screen.
- `filament/FilamentWallpaperService.kt` is an `@AndroidEntryPoint` and hosts the
  live wallpaper service; it drives the Choreographer frame loop and gates
  the aurora/cloud refresh coroutines on wallpaper visibility.
- `filament/FilamentEarthRenderer.kt` owns each wallpaper's swap chain, camera,
  scene, and frame rendering. Home, lock screen, and preview renderers share
  the Filament engine, meshes, material definitions, and matching textures through
  `FilamentRuntime`.
- `location/UserLocationEarth.kt` is an app-scoped wrapper around
  `LocationManager`, permission state, and the bundled country-fallback
  table; injected once and shared by every renderer instance.
- `space/AuroraActivityProvider.kt` fetches the NOAA planetary Kp index and
  maps it to a 0..1 aurora activity level.
- `materials/*.mat` holds the Filament material sources, and
  `assets/filament/*.filamat` holds the precompiled Vulkan and OpenGL mobile
  material packages loaded by the renderer.
- `filament/FilamentKtxCubeTextureArrayLoader.kt` uploads compressed KTX cube
  faces as native cubemaps so filtering remains continuous across face edges.
- `filament/FilamentEarthMesh.kt` streams the packed vertex and index buffers to
  Filament. The repository keeps `earth.g3db` as the source mesh.
- `weather/GoogleClouds.kt` downloads and caches the red channel of the Google cloud cubemap.
- `weather/NasaClouds.kt` builds cached raw cloud-mask faces from public NASA
  GIBS MODIS imagery over the Android HTTPS stack.

## Weather And Clouds

Seasonal Earth checks the Google cloud feed every 15 minutes while it is visible.
The renderer uses the cubemap intensity directly for clouds and shadows. A failed
download or a snapshot at least eight hours old selects the NASA GIBS fallback.

The NASA fallback uses three cloud inputs.

- `cloudMaskMap`: recent NASA MODIS coverage generated in the app cache.
- `cloudDetailMap`: local cloud texture used for fine detail.
- `cloudPropertiesMap`: optional Aqua MODIS cloud-top height and cloud
  optical thickness from the same observation day.

Cloud mask cache:

- `NasaClouds` downloads keyless 4096 x 2048 global WMS images for MODIS Aqua
  and Terra day/night cloud-fraction layers.
- Standard NASA RGBA PNGs are decoded one row at a time. Coverage merges
  track newly filled pixels in a bit set so an incomplete download can be undone.
  Other image encodings use Android's bitmap decoder.
- The latest complete UTC day is merged first, then one older day fills any
  remaining satellite swath gaps. Complete six-face caches are reused for the
  rest of that observation day.
- The equirectangular source is sampled into six cube faces: `px`, `nx`, `py`,
  `ny`, `pz`, `nz`.
- Each face is `1024 x 1024` and stored as single-channel raw bytes. The date
  and all six faces are published together in `nasa-clouds-v6.r8`. A render
  always reads a single generation even if an update is in progress.
- Row smoothing and edge shaping run while writing each raw face.
- `FilamentEarthTextures` validates the six raw faces, builds the complete R8
  mip chain off the main thread, uploads it as a Filament cubemap, and skips
  the GPU rebuild when the freshly generated faces are byte-identical (CRC32)
  to what's already shown.
- Missing or invalid cached faces use the available local cloud texture.
- Cloud coverage is published on its own before the optional Aqua daytime
  products are fetched. Their 512px cubemap is cached separately. Each
  measurement has a validity channel, so filtering preserves the value
  near missing pixels without applying it to the entire swath gap.

### Cloud rendering

Until the renderer uploads all six weather faces, the local cloud texture
supplies both density and detail. All wallpapers use the imported
`astronomy/clouds.ktx.xz` when available, with `earth/clouds.ktx.xz` as fallback.
The surface and cloud shell switch together. In weather mode, the shader
blends near-native MODIS samples with lower-resolution coverage. Contrast
from the local texture and several scales of 3D noise give the clouds
smaller features even where MODIS reports full cover. Opposing samples at
two distances bridge small gaps inside cloud groups. Dense groups keep a
continuous base whose height and lighting vary with the cloud lobes.
A smooth roll-off preserves differences in height and shading. Low sunlight dims the
cloud tops and the surface receives a soft shadow from the weather map.
Cloud-top heights control the shadow offset where available. Optical thickness
adjusts cloud opacity and shadow strength. The shader falls back separately
for each missing channel. The [NASA GIBS color tables](https://gibs.earthdata.nasa.gov/colormaps/v1.3/)
are stored as compact lookup tables in `assets/weather/`. The height palette
saturates at 12 km and the opacity response saturates at optical thickness 32.
The [DSCOVR EPIC view of Africa](https://epic.gsfc.nasa.gov/epic-galleries/2022/blue_marble/full/epic_1b_20221207093937.png)
is a visual reference for cloud highlights.

NASA GIBS is public and requires no account, API key, generated secret resource,
or build-time environment variable. If both feeds are temporarily unavailable, the
renderer uses its last valid NASA cache or the bundled cloud texture.

## Aurora And Location Marker

- `AuroraActivityProvider` polls
  `https://services.swpc.noaa.gov/products/noaa-planetary-k-index.json` every
  30 minutes while the wallpaper is visible, and stops polling when it isn't.
  The feed can return either a newer (array-of-objects) or legacy
  (array-of-arrays-with-header) shape; both are parsed defensively.
- The shader renders an animated auroral-oval curtain on the night side,
  gated on a cheap night-side check so the day hemisphere skips the aurora
  math entirely.
- `UserLocationEarth` resolves the device's last-known location, with a
  time zone or country fallback. The cloud material projects that geographic
  point onto the viewport and composites the marker over the clouds. Its
  antialiased ring keeps a consistent screen size across Earth and Earth Detail.

## Rendering And Power

- Filament uses OpenGL on the Galaxy S25 variant SM-S931B with the SM8750 SoC
  to reduce graphics memory use. Other devices use Vulkan. If OpenGL engine
  creation fails, Filament tries Vulkan.
- The wallpaper service renders through Android `Choreographer`, scheduling
  the next frame `postFrameCallbackDelayed` to keep the ~18 FPS idle target
  without extra vsync wake-ups.
- Rendering and cloud/aurora refresh coroutines stop when the wallpaper is hidden.
  A single thread owns the Filament engine and its renderers.
- The swap chain is released 200 ms after hiding a wallpaper. Returning to a
  still-live renderer recreates the swap chain with the current surface dimensions.
- A surface received while hidden is attached when the wallpaper becomes visible.
  After 8 seconds hidden, a renderer releases its GPU resources. On return,
  it resumes the globe motion and restores previously displayed NASA clouds
  before drawing a new frame.
- The engine and its GPU resources are retained across surface loss
  (lock/unlock, app switches) — only the swap chain is recreated — and the
  swap chain is torn down without a main-thread `flushAndWait()` to avoid an
  ANR during Surface teardown.
- Bundled cubemaps are stored as XZ-compressed KTX files. The `MarbleCubemapLayout`
  metadata describes the ETC2 tile dimensions and block order. The loader
  rebuilds the original block rows directly in each GPU upload region.
- Seasonal day maps share identical chunks in the bundled texture pack. The
  loader reconstructs the selected season's KTX stream as the cubemap uploads.

## Native Libraries

The `arm64-v8a` APK includes Filament and a streaming XZ decoder for the bundled
cubemaps and Earth mesh. The decoder builds from the pinned 0BSD sources in
[XZ Embedded](https://tukaani.org/xz/embedded.html).
Materials are precompiled with Filament `matc`, so the runtime APK does not
include `filamat-android`.

Regenerate the precompiled materials after editing any `materials`
source with the Filament `matc` command-line tool:

```sh
matc -p mobile -a vulkan -a opengl -o assets/filament/earth.filamat \
  materials/earth.mat
matc -p mobile -a vulkan -a opengl -o assets/filament/cloud-shell.filamat \
  materials/cloud-shell.mat
matc -p mobile -a vulkan -a opengl -o assets/filament/stars.filamat \
  materials/stars.mat
```

Then update `materials/checksums.sha256` with the new source
hashes. The checksum test verifies source hashes. Recompile the binaries before updating the hashes.
