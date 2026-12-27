# gamescope WSI and Mali/Venus patches (ported from DroidDeck)

These patches come from DroidDeck's `tools/gamescope/patches` (gamescope 3.16.29). They are the
WSI-layer patches (0117, 0119), the non-Adreno/Mali-Venus series (0920-0936) and the forwarded
producer fence patches (0998, 0999). They are kept here as source for a patched gamescope build.

**Status in VoxDeck:** VoxDeck ships two bionic gamescope payloads in the APK assets
(`app/src/main/assets/`):

* `gamescope-gamenative-20261226.1-voxdeck.tzst` is the standard payload for non-Mali GPUs. It is
  unchanged from the previous VoxDeck set: GameNative `20261121.1` gamescope `b3b7d732`, the old
  WSI proxy `8bcc7d8e`, the old `libgndrm_shim.so`, the old daemon `libgamenative_drm.so`, plus
  VoxDeck's rebuilt `bin/Xwayland`.
* `gamescope-gamenative-20261227.2-mali.tzst` is the Mali payload: upstream GameNative `20261223.1`
  (gamescope `9bae61d2` with GameNative/gamescope#44's optional dma-buf export and modifiers,
  gn-vkshim WSI proxy `libadrenotools_gamescope.so` `4186083e` with AHB import for the gamescope
  process, `libgndrm_shim.so` `5f6d557a`) with VoxDeck's rebuilt `bin/gamescope` (`e49d87f2`;
  GameNative/gamescope `f604d2d` plus patch train 0001-0059, adding A59 = DroidDeck 0927,
  A60 = shm imports are not scan-out images on a gamenative-drm session, A61 = a scan-out
  image whose pool stride is the tight pitch keeps its DRM modifier list so the ICD backs it
  with a daemon pool buffer, A62 = present-path diagnostics and the pool-safe scan-out
  storage shadow on a gamenative-drm session, and A63 = a shm Wayland commit is signaled ready
  on a gamenative-drm session instead of polling a memory fence, with a waiter-failure fallback
  and commit/focus diagnostics) and
  rebuilt `bin/Xwayland` (`b3e027e7`) swapped in. It is paired with the upstream daemon `libgamenative_drm_mali.so` from GameNative
  main `49fde4326f` (4-argument `nativePointerAbsolute`, `nativeText`, `GNDRM_LOG_DAEMON`/
  `GNDRM_LOG_SHIM`); the old daemon stays as `libgamenative_drm.so` for non-Mali GPUs.
  `GamescopePayload` stages this payload for every Mali gamescope session (Venus on or off);
  non-Mali GPUs stage the standard payload.

On the Gamescope + Venus route the ICD is split per process: gamescope and Xwayland use the normal
Mali gamescope stack (the `adrenotools_gamescope` shim ICD + gndrm), and only the Wine/game command
gets the Venus env (`VK_ICD_FILENAMES=<files>/venus/virtio_icd.json`, `VN_DEBUG=vtest`,
`VTEST_SOCKET_NAME`, `MESA_VK_WSI_DEBUG=sw`) through `/system/bin/env` in the guest command.
`applyGamescopeEnv` always sets the gamescope ICD shim; the old "keep `VK_ICD_FILENAMES` when
`VTEST_SOCKET_NAME` is set" branch is gone. X11 with Venus keeps the Venus env for the whole
session.

Both payloads replace `bin/Xwayland` with a rebuild that takes the payload directory from
`WLR_XWAYLAND` (see "Xwayland payload path" below). GameNative's published payload
`gamescope-gamenative-20261121.1.tzst` remains only as a download fallback when a build ships no
standard asset. The previous Mali payloads `20261223.1-mali` (upstream gamescope `9bae61d2`
without A59/A60), `20261223.2-mali` (A59 only; the daemon scan-out pool filled with one
1920x1080 buffer per shm commit), `20261223.3-mali` (A59 and A60; the scan-out image was still
created with an explicit LINEAR modifier instead of the DRM modifier list, see A61),
`20261223.4-mali` (A59-A61; the present path never published a composed frame, see A62), and
`20261227.1-mali` (A59-A62; the first Wayland commit never became done, so no window got
focus, see A63), and the DroidDeck-patched Mali build `20261226.2-mali` are
superseded and kept only in history; the patch notes below document those builds and the source
patches kept in `tools/gamescope/patches`.

### A63 in the current Mali payload (`20261227.2-mali`)

`bin/gamescope` is rebuilt from GameNative/gamescope `f604d2d` with the patch train 0001-0059
(0001-0058 as in `20261227.1-mali`, plus A63). The vc33 log accepted one Wayland commit for the
game window (`drm=0x34325258`, Xwayland's shm buffer), then reported `waitable: Failed to add
waitable: Bad file descriptor`, and every paint skipped with `layers=0 focus=0x0 valid=0`. The
Xwayland shm import is a plain device-local image (A60) and the Adreno ICD has no dma-buf export
(A56), so `vulkanTex->memoryFence()` returned -1; `AddWaitable(-1)` failed with EBADF, the commit
never became done, `window_has_commits()` stayed false, no window got focus and nothing was
composited. A63 (`0059-A63-shm-commit-ready-and-waitable-fallback.patch`) changes only a
gamenative-drm session (`GAMENATIVE_DRM_SOCKET` set): a non-dmabuf commit with no explicit-sync
event fd is marked ready and signaled at once (the shm pixels were already uploaded and waited at
import), a commit whose fence the waiter refuses is still signaled, and a done commit for a
window that is not yet focused requests a focus reroll. It adds rate-limited `gamenative A63:`
lines on stderr for the shm commit signal, the waiter fallback, commit done, and the focus
reroll result. All other payload files are unchanged from upstream `20261223.1` (libraries, shim,
daemon, Xwayland). The payload is `gamescope-gamenative-20261227.2-mali.tzst` (built 2026-12-27;
`bin/gamescope` sha256 `e49d87f2`), repacked with `--mtime=@1798329600` (2026-12-27 00:00 UTC).

### A62 in the previous Mali payload (`20261227.1-mali`)

`bin/gamescope` is rebuilt from GameNative/gamescope `f604d2d` with the patch train 0001-0058
(0001-0057 as in `20261223.4-mali`, plus A62).
A62 (`0058-A62-present-path-diagnostics-and-pool-safe-scanout-shadow.patch`) has two parts, both
limited to a gamenative-drm session (`GAMENATIVE_DRM_SOCKET` set; real KMS sessions and the other
backends are unchanged):

* **Diagnostics.** Rate-limited `gamenative A62:` lines on stderr (the session's
  `wine_debug.log`) at the present boundary: the DRM format pick (primary/overlay format,
  storage-shadow flag, modifiers), `paint_all` (layer count, why a paint was skipped, held base
  commit), Wayland commit intake (no window, duplicate buffer ignored, texture import failed,
  commit accepted), liftoff prepare (a layer without a framebuffer, the assignment result,
  whether composition is needed), `Present` (layers and layer 0 texture, the direct prepare, the
  composite result, the composite prepare), `Commit` (the atomic result, the flip wait
  begin/end), output-image creation (format, usage flags, failure, ready), output-image ensure
  failure, and `vulkan_composite` entry/exit. On vc32 no output image (fmt=37 usage=0xd) and no
  committed frame appeared in `wine_debug.log` while the blanks and cursor were pool-backed, and
  the log could not say which step stopped; these lines answer that in the next session's log.
* **Pool-safe scan-out image.** A61 made the output image a daemon pool buffer (an
  `AHardwareBuffer` import in the ICD's export-emu route), and the composite shaders write the
  output image as a storage image (usage 0xd). The driver has never been shown to accept that
  `AHardwareBuffer` import with STORAGE usage; a refusal leaves no output image at all, so every
  composite fails and nothing is presented. On a gamenative-drm session the DRM backend now
  takes its existing storage-shadow path whenever a copy-capable primary format with a usable
  shadow format exists (`g_bOutputStorageShadow`): the composite writes an optimal-tiled
  device-local shadow and copies or blits it into the scan-out image, which then only needs
  TRANSFER_DST. When that pick does not exist the plain path stays.

All other payload files are unchanged from upstream `20261223.1` (libraries, shim, daemon,
Xwayland). The payload is `gamescope-gamenative-20261227.1-mali.tzst` (built 2026-12-27;
`bin/gamescope` sha256 `92763b69`), repacked with
`--mtime=@1798329600` (2026-12-27 00:00 UTC).

### A61 in the previous Mali payload (`20261223.4-mali`)

`bin/gamescope` is rebuilt from GameNative/gamescope `f604d2d` with the patch train 0001-0057
(0001-0056 as in `20261223.3-mali`, plus A61). A61
(`0057-A61-tight-pool-stride-keeps-the-modifier-list.patch`) keeps the DRM modifier-list create
for a scan-out image when the pool buffer's row stride is the tight pitch (1920 px -> 7680 B,
1280 px -> 5120 B). A51 (`0049`) replaced the modifier list with an explicit LINEAR modifier for
every output image to carry a padded gralloc stride. The gn-vkshim ICD's export-emu route
(`libadrenotools_gamescope.so`) recognises an exportable scan-out image by that modifier list:
the list node is what makes it back the image with a buffer from the daemon scan-out pool and
answer `vkGetMemoryFdKHR` with the pool buffer's fd. With the list node gone the image was a
plain driver image whose dma-buf the daemon does not own, so the committed framebuffer was not a
pool buffer the presenter could publish; vc31 stayed black and never raised a published frame
(no `ClearBootingSplash`, no `GamescopeGameContent`). A61 applies the explicit layout only when
the pool stride differs from `width * 4`; a padded stride keeps A51's behaviour. All other
payload files are unchanged from upstream `20261223.1` (libraries, shim, daemon, Xwayland). The
build used the recipe below without the DroidDeck delta
(`tools/gamescope/bionic/droiddeck-on-gamenative.patch`).

### A60 in the previous Mali payload (`20261223.3-mali`)

`bin/gamescope` is rebuilt from GameNative/gamescope `f604d2d` with the patch train 0001-0056
(0001-0055 as in `20261223.1`, plus A59, plus A60). A60
(`0056-A60-shm-imports-are-not-scanout-images.patch`) stops the wlr_buffer shm import from asking
for a flippable (exportable DRM-modifier) image on a gamenative-drm session (detected with the
same weak `gamenative_drm_scanout_pitch` symbol A51 uses; real KMS sessions and the other
backends keep the flippable import). On vc30 (A59 only), every shm commit created a new
flippable texture, the gn-vkshim ICD backed it with a buffer from the daemon scan-out pool
(export-emu), and the daemon retires a pool buffer only after it was published as a plane. A
composited shm layer is never published, so one 1920x1080 pool buffer (8,359,936 bytes of
AHardwareBuffer pinned in the app process that hosts the daemon) leaked per commit until the
64-buffer pool was full; the log ended on the first `export-emu: pool allocation 1920x1080
refused; driver create` fallback and the app closed. With A60 the shm import is a plain
device-local image that is composited as before; the pool holds only the three output images.
All other payload files are unchanged from upstream `20261223.1` (libraries, shim, daemon,
Xwayland). The build used the recipe below without the DroidDeck delta
(`tools/gamescope/bionic/droiddeck-on-gamenative.patch`).

### A59 in the previous Mali payload (`20261223.2-mali`)

`bin/gamescope` is rebuilt from GameNative/gamescope `f604d2d` with the patch train 0001-0055 (the
same tree and train that builds upstream `20261223.1`, gamescope `9bae61d2`), with A59 as the only
addition. A59 is DroidDeck 0927: with no DRM node Xwayland has no glamor and commits a small pool
of `wl_shm` buffers over and over with new pixels; gamescope memoized one texture per `wlr_buffer`
and a shm buffer's texture is a copy taken at import, so the screen stayed on the first frames.
Only dma-buf textures are memoized now and a shm buffer is uploaded on every commit. All other
payload files are unchanged from upstream `20261223.1` (libraries, shim, daemon, Xwayland). The
build used the recipe below without the DroidDeck delta (`tools/gamescope/bionic/droiddeck-on-gamenative.patch`).

### Xwayland payload path

GameNative's payload `bin/Xwayland` is built with
`GN_XWAYLAND_PREFIX=/data/user/0/app.gamenative/files/gamescope` and bakes that prefix into
Xwayland (`XKB_BASE_DIRECTORY`/`XKB_BIN_DIRECTORY`, the xkbcomp output directory, the server lock
directory and the adm file). VoxDeck's package is `app.voxdeck` (test build `app.voxdeck.hstest`),
so Xwayland cannot read `share/X11/xkb`, cannot run `bin/xkbcomp` and fails the virtual core
keyboard (`XKB: Failed to compile keymap` / `Failed to activate virtual core keyboard: 2`), then
wlroots reports `Xwayland startup failed, not setting up xwm` and gamescope
`Failed to initialize wlserver`.

The payload `bin/Xwayland` is rebuilt from GameNative/xserver branch `gamenative-xwayland-24.1.15`
(project version 24.1.15) with these changes on top of its Android tree:

* new `os/gn_runtime.h`: `gn_runtime_prefix()` reads `VOXDECK_GAMESCOPE_DIR`, else
  `WLR_XWAYLAND` with `/bin/Xwayland` removed, else the compile-time GameNative prefix;
* `xkb/xkbInit.c`: a constructor sets `XkbBaseDirectory=<prefix>/share/X11/xkb` and
  `XkbBinDirectory=<prefix>/bin` from `gn_runtime_prefix()`;
* `xkb/ddxLoad.c`: `OutputDirectory()` uses `<prefix>/tmp/xkb` first;
* `os/utils.c`: the server lock directory uses `<prefix>/tmp`;
* `os/osinit.c`: the adm file uses `<prefix>/adm`.

Build environment: NDK 27.3.13750724; Termux aarch64 prefix from `termuxfs-aarch64.tar` plus
`android/ci/termux-prefix.sh` (needs host `m4`); host `wayland-scanner` 1.24 (its pkg-config file
visible to the build and `hw/xwayland/meson.build`'s scanner lookup pointed at it);
`android/build-xwayland.sh` environment with `GN_XWAYLAND_DEPS_PREFIX` pointing at the Termux
prefix; after `meson setup`, remove the empty `-Wl,-rpath, ` from `build-android/build.ninja` and
run `ninja -C build-android`. The result keeps the stock `NEEDED` list and 16 KB page alignment.
Payloads: the stock payload tree (GameNative `20261121.1`) and the Mali payload tree (GameNative
`20261223.1`) extracted, `bin/Xwayland` replaced, repacked deterministically
(`tar --sort=name --mtime=@<epoch> --owner=0 --group=0 --numeric-owner -C stage -cf - bin lib share
tmp | zstd -19`) as `gamescope-gamenative-20261226.1-voxdeck.tzst` and
`gamescope-gamenative-20261223.1-mali.tzst` (built 2026-12-23; `bin/Xwayland` sha256 `b3e027e7`).

### Bionic build recipe (superseded DroidDeck-patched build)

This was the recipe for the superseded `20261226.2-mali` payload (rebuilt gamescope `f604d2d` with
the DroidDeck patches). The current Mali payload uses upstream GameNative's `20261223.1` gamescope
instead; the recipe and patch notes are kept for reference.

Source: `https://github.com/GameNative/gamescope`, branch `gamenative`, commit `f604d2d`
(submodules including `thirdparty/SPIRV-Headers`). Build environment:

* NDK 27.3.13750724; termux aarch64 prefix from GameNative's `termuxfs-aarch64.tar`
  (`android/ci/termux-prefix.sh` builds wayland-protocols 1.49, luajit, hwdata, libXres,
  libxkbfile, xcb-util-wm, libXfont2, libxcvt and GL headers).
* Host tools: wayland-scanner 1.24, glslangValidator; a host `xwayland.pc` and a host hwdata.pc
  are needed by wlroots/libdisplay-info (the prefix's own wayland-scanner is aarch64 and cannot
  run on the build machine). wlroots' generated `include/wayland-protocols/*-enum.h` were made
  with `wayland-scanner enum-header` because the prefix's wayland-protocols was built without a
  host scanner.
* `android/build-gamescope.sh --setup-only` applied the GameNative patch train (0001-0054);
  wlroots patches W1-W4 (`android/patches/wlroots`) were applied to the wlroots submodule.
  Then `tools/gamescope/bionic/droiddeck-on-gamenative.patch` (the DroidDeck delta adapted to
  that tree, relative to GameNative's patched `src/`) was applied with `git apply`.
  It touches only `src/rendervulkan.cpp`/`.hpp`, `src/steamcompmgr.cpp`, `src/waitable.h`,
  `src/Backends/WaylandBackend.cpp`, `src/Backends/SDLBackend.cpp` and five new headers.
* Meson options: `--cross-file android/cross/aarch64-linux-android.txt --buildtype=release
  -Ddrm_backend=enabled -Dsdl2_backend=disabled -Denable_openvr_support=false
  -Denable_gamescope_wsi_layer=false -Denable_tests=false -Denable_zenity=false
  -Dpipewire=disabled -Dinput_emulation=disabled -Davif_screenshots=disabled -Drt_cap=disabled
  -Dwlroots:backends= -Dwlroots:session=disabled -Dwlroots:examples=false`.
* Build only the servers: `ninja -C build-android src/gamescope src/gamescopereaper`. The build
  recipe must remove the empty ` -Wl,-rpath, ` argument Meson emits in `build.ninja` (lld then
  reports `stray --end-group`); libliftoff examples are not built.
* Payload: for `20261226.2-mali`, the then-current payload extracted, `bin/gamescope` replaced
  with the built binary, repacked deterministically (`tar --sort=name --mtime=@<epoch> --owner=0
  --group=0 --numeric-owner -C stage -cf - bin lib share tmp | zstd -19`) as the Mali payload
  (`gamescope-gamenative-20261226.1-mali.tzst`, superseded by `20261226.2-mali.tzst` with the
  rebuilt `bin/Xwayland`; then superseded by upstream `20261223.1` in
  `gamescope-gamenative-20261223.1-mali.tzst`). For `20261227.1-mali` (A62), the
  `20261223.4-mali` payload tree was extracted, `bin/gamescope` (patch train 0001-0058) replaced,
  and the tree repacked with the same recipe as
  `gamescope-gamenative-20261227.1-mali.tzst` (`--mtime=@1798329600`). For `20261227.2-mali`
  (A63), the `20261227.1-mali` payload tree was extracted, `bin/gamescope` (patch train
  0001-0059) replaced, and the tree repacked with the same recipe as
  `gamescope-gamenative-20261227.2-mali.tzst` (`--mtime=@1798329600`).

### Patch status in the superseded DroidDeck-patched build

| Patch | Status in `20261226.2-mali` (historical) |
| --- | --- |
| 0117, 0119 | Not compiled: they patch the gamescope WSI layer, and GameNative builds with `-Denable_gamescope_wsi_layer=false` (its `libadrenotools_gamescope.so` shim replaces the layer). |
| 0921 | Applied (Imagination vendor ID 0x1010 uses the single-pixel RCAS shader). |
| 0922 | Applied (PowerVR linear DMA-BUF import, FD memory type intersection; `dmabuf_import.hpp`). |
| 0923 | Applied (`nested_surface_format.hpp` keeps an RGBA SDR copy surface for PowerVR). |
| 0924, 0925 | Applied to source; SDL backend is disabled in the bionic build (`-Dsdl2_backend=disabled`), so they are not in the binary. |
| 0926 | Applied (`GAMESCOPE_DISABLE_EXPLICIT_SYNC=1` turns explicit sync off in Wayland/SDL backends). |
| 0927 | Applied (shm buffers are not memoized; every shm commit uploads). |
| 0928 | Native equivalent in GameNative (`m_bNullDescriptor`, `nullImageView`/`nullYcbcrImageView`); DroidDeck's duplicate was not added. |
| 0929 | Applied on top of GameNative's existing pipeline-failure log (adds SPIR-V capability list). |
| 0930 | Adapted: GameNative's `GAMESCOPE_MALI_NO_IMMUTABLE_YCBCR` path also accepts VoxDeck's `GAMESCOPE_NO_YCBCR_SAMPLERS=1` and skips the probe. |
| 0931 | Adapted into GameNative's `findMemoryType`: host-visible fallback without DEVICE_LOCAL and memory-type failure log. |
| 0932 | Applied (waitable name/fd/target in the hung-up log; Wayland input thread names its display error). |
| 0933, 0934, 0935, 0936 | Applied (flippable image modifier fallbacks + linear retry + swapchain remake retries/release); 0936's include hunk added by hand. |
| 0998, 0999 | Skipped: they target DroidDeck's Wayland-host `droiddeck_frame_acquire_v1` producer-fence protocol, which GameNative's Android DRM backend does not implement. |

Descriptions below are DroidDeck's, with the app name adjusted.

## WSI layer

- `0055-A59-shm-buffer-uploaded-every-commit.patch` (source copy in `tools/gamescope/patches`,
  port of DroidDeck 0927): in `import_commit`, check `wlr_buffer_get_dmabuf` before the buffer
  memo lookup and memoize only dma-buf buffers, so a shm buffer's texture is refreshed on every
  commit.
- `0056-A60-shm-imports-are-not-scanout-images.patch` (source copy in `tools/gamescope/patches`,
  VoxDeck): in `vulkan_create_texture_from_wlr_buffer`, a shm import is created with
  `bFlippable = gamenative_drm_scanout_pitch == nullptr`, so on a gamenative-drm session the
  import is a plain device-local image instead of an exportable DRM-modifier image backed by a
  daemon scan-out pool buffer. See "A60 in the current Mali payload".
- `0057-A61-tight-pool-stride-keeps-the-modifier-list.patch` (source copy in
  `tools/gamescope/patches`, VoxDeck): in `CVulkanTexture::BInit`'s scan-out image block, the
  explicit LINEAR layout override is applied only when the pool's row stride differs from
  `width * 4`, so a tight pool stride keeps the DRM modifier list and the gn-vkshim ICD backs the
  output image with a daemon pool buffer. See "A61 in the current Mali payload".
- `0058-A62-present-path-diagnostics-and-pool-safe-scanout-shadow.patch` (source copy in
  `tools/gamescope/patches`, VoxDeck): rate-limited `gamenative A62:` present-path diagnostics on
  a gamenative-drm session (`paint_all`, Wayland commit intake, liftoff prepare, `Present`,
  `Commit`, output-image creation, `vulkan_composite`), and the scan-out image takes the
  storage-shadow path on such a session when a copy-capable format and a shadow format exist, so
  the pool-backed scan-out image only needs TRANSFER_DST. See "A62 in the previous Mali payload".
- `0059-A63-shm-commit-ready-and-waitable-fallback.patch` (source copy in
  `tools/gamescope/patches`, VoxDeck): on a gamenative-drm session, signal a shm Wayland commit
  ready at intake instead of waiting on `memoryFence()` (which has no fd on this route), signal
  a commit whose `AddWaitable` fails, request a focus reroll when a done commit's window is not
  focused, and log the commit/focus chain as `gamenative A63:` lines. See "A63 in the current
  Mali payload".

- `0117-wsi-cache-present-bypass-check.patch`: `QueuePresentKHR` in the WSI layer calls
  `canBypassXWayland` for every swapchain on every present, making several synchronous X requests.
  `DROIDDECK_WSI_BYPASS_CHECK_MS` keeps the result for that many milliseconds (unset/0 keeps the
  per-present check; surface creation and capability queries still check every time).
- `0119-wsi-default-images-under-limiter.patch`: while Steam's frame limiter forces FIFO, the
  layer reports and enforces its default minimum of 3 images instead of the raised
  `GAMESCOPE_WSI_MIN_IMAGE_COUNT` (8), so a limited game no longer queues up to seven frames
  inside gamescope. DXVK/VKD3D-Proton recreate their swapchain on the limiter change.

## Non-Adreno / Mali-Venus series

- `0920-nested-swapchain-capability-fallback.patch`: negotiate the surface's usages,
  mutable-format support, image count, alpha and extent; use offscreen composition and GPU copies
  when required.
- `0921-powervr-single-pixel-rcas.patch`: use the single-pixel RCAS shader on PowerVR, where the
  quad variant fails compilation.
- `0922-powervr-linear-dmabuf-import.patch`: retain the explicit linear layout when PowerVR
  rejects the mutable-format query, and intersect imported-image and FD memory-type masks.
- `0923-powervr-rgba-copy-surface.patch`: require an advertised RGBA SDR copy surface matching the
  shader's `rgba8` storage view.
- `0924-sdl-preserve-explicit-refresh.patch`, `0925-sdl-wait-before-present.patch`: preserve the
  configured refresh across SDL events and finish composition before presenting without a
  render-finished semaphore.
- `0926-explicit-sync-switch.patch`: `GAMESCOPE_DISABLE_EXPLICIT_SYNC=1` makes the nested
  (Wayland and SDL) backends report no explicit sync, so gamescope does not offer
  `wp_linux_drm_syncobj_manager_v1` and clients use implicit sync. The Venus route sets it
  because Mali has no DRM syncobjs.
- `0927-shm-buffers-upload-every-commit.patch` (David Cimo, for Mali through Venus): with no DRM
  node, Xwayland has no glamor and commits a few `wl_shm` buffers over and over with new pixels.
  gamescope memoizes one texture per `wlr_buffer`, and a shm buffer's texture is a copy taken at
  import, so the screen cycled through the first frames. Only dma-buf textures are memoized now;
  a shm buffer is uploaded on every commit.
- `0928-robustness2-optional.patch`: treats `VK_EXT_robustness2` as optional.
- `0929-log-failing-compute-pipeline.patch`: when `vkCreateComputePipelines` fails, one extra line
  per shader type names the pipeline and the SPIR-V capabilities its shader declares.
- `0930-composite-without-immutable-ycbcr-samplers.patch`: when the driver refuses the start-up
  composite pipeline, rebuild the descriptor layout without binding 4's immutable YCbCr samplers
  and probe again; `GAMESCOPE_NO_YCBCR_SAMPLERS=1` forces it (set by the Venus route).
- `0931-memory-type-fallback-keep-probe.patch`: `findMemoryType` asks for
  DEVICE_LOCAL|HOST_VISIBLE memory and falls back to host-visible memory without DEVICE_LOCAL,
  logging the requested properties, type bits and every memory type when it fails; keeps 0930's
  probe pipeline instead of destroying it (destroying a pipeline the Venus host refused killed
  the render server) and skips it when `GAMESCOPE_NO_YCBCR_SAMPLERS=1`.
- `0932-name-hung-up-waitable.patch`: "IWaitable hung up. Aborting." names the waitable's class,
  its fd and what the fd is; the Wayland input thread says why the compositor connection ended.
- `0933-flippable-image-unexportable-modifiers.patch`: a flippable (dma-buf exported) image whose
  modifiers the driver supports but does not report EXPORTABLE uses them anyway; an image with no
  usable modifier fails with a log line instead of asserting in `CVulkanTexture::BInit`.
- `0934-flippable-image-no-backend-modifiers.patch`: when the nested backend offers no modifier
  for a flippable image's format, `BInit` tries linear and logs instead of asserting
  `!modifiers.empty()` (NieR Replicant on a Pixel 9a under Venus).
- `0935-flippable-image-linear-when-driver-rejects-all.patch`: when the driver rejects every
  offered modifier and linear was among them, try linear anyway.
- `0936-nested-swapchain-remake-retries.patch`: log the VkResult of failed swapchain calls,
  release a half-built swapchain so retries succeed, retry up to 10 times 100 ms apart, end
  gamescope with a logged reason instead of an assertion if it still cannot be made, and destroy
  a texture's `VkImage` when memory allocation fails.

## Forwarded producer fences

- `0998-forward-verified-producer-acquire-fences.patch`: when the host advertises
  `droiddeck_frame_acquire_v1`, validate a native sync_file against one surface attachment and
  commit generation and forward it only for a forwarded, unchanged source buffer.
- `0999-forward-pending-producer-fences.patch`: a host offering version 2 accepts a pending
  fence, so a frame goes on at once while its producer is still writing (version 1 hosts still
  get signaled fences only; a failed fence is never shown).
