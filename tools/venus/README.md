# Mali (Venus) Vulkan stack for VoxDeck

Ported from DroidDeck (`Droid-Deck/DroidDeck`, `tools/venus`, `VenusComponent.kt`,
`MaliCompatLayer.kt`, `MaliAutoRoute.kt`). On a Mali GPU, VoxDeck's modern (bionic) container
routes Vulkan through Mesa's Venus ICD, over a unix socket to virglrenderer's vtest server on the
Android side, which replays the calls on the phone's own Mali driver. Every other GPU keeps
VoxDeck's normal wrapper path; see "Where it is wired" below.

## Libraries: all built from source, pinned

Nothing in `app/src/main/assets/venus` or the four Mali `jniLibs` is taken prebuilt. Every
library is compiled here from the revisions in `tools/venus/pins.env`:

| File | Built from | Recipe |
| --- | --- | --- |
| `assets/venus/libvulkan_virtio.so` | Mesa `MESA_VERSION` (`MESA_REPO` tag commit `MESA_COMMIT`, release archive checked against `MESA_TARBALL_SHA256`) + DroidDeck's `tools/venus/mesa-venus-vtest.patch` at `DROIDDECK_COMMIT` + `mesa-bionic-pthread.patch`; X11 headers from zchwen `HELPERS_COMMIT` | `build-icd.sh` (NDK API 35, `-Dplatforms=android,x11 -Dplatform-sdk-version=35`, `vk_icd*` exports added, XCB linked against empty SONAME stubs) |
| `assets/venus/linuxfs/usr/local/lib/droiddeck-mali/libVkLayer_droiddeck_mali_compat.so` and its `.json` manifest | DroidDeck `tools/venus/layer` at `DROIDDECK_COMMIT`, plus `layer-bionic.patch` (`getprogname()`) and `layer-device-fix.patch` (`geometryStreams`) | `build-layer.sh` (NDK clang, 16 KB alignment) |
| `jniLibs/arm64-v8a/libvirgl_test_server.so`, `libvirgl_render_server.so`, `libvenus_virglrenderer.so` | virglrenderer `VIRGLRENDERER_VERSION` at its tag + DroidDeck's three `virglrenderer-*.patch` at `DROIDDECK_COMMIT` | `build-vtest.sh` (NDK, `-Dvenus=true`, vtest server) |
| `jniLibs/arm64-v8a/libepoxy.so` | libepoxy `LIBEPOXY_VERSION` | `build-vtest.sh` (NDK, meson) |

The virglrenderer library is renamed to `libvenus_virglrenderer.so` (SONAME and the test
server's `NEEDED` changed with `patchelf`) so VoxDeck's own `libvirglrenderer.so` for
`VirGLRendererComponent` stays untouched.

`tools/venus/pins.env` also keeps `DROIDDECK_COMPONENTS_TAG`/`DROIDDECK_COMPONENTS_SHA256` for
reference only: that is the `Droid-Deck/DroidDeck-Components` release (`venus.tzst`) that held
these bionic vtest files before VoxDeck built them from source. No VoxDeck build step uses it.

The bionic ICD is built for Android API 35. Mesa 26.2.5's
`src/virtio/vulkan/vn_instance.h` caps `VN_MAX_API_VERSION` under `ANDROID_STRICT` to Vulkan 1.1
below API 33, 1.3 from API 33 and 1.4 from API 36; its Android strict extension whitelist
(`src/vulkan/util/vk_extensions.py`) exposes `VK_KHR_maintenance5`, `VK_KHR_maintenance6` and
`VK_KHR_load_store_op_none` only from API 35 (and `VK_KHR_pipeline_library` from API 31). The
previous API 29 build reported Vulkan 1.1.354, so DXVK 2.0+ skipped the Venus device ("Skipping:
Device does not support Vulkan 1.3"). The API 35 build reports Vulkan 1.3.354, the minimum of
`VN_MAX_API_VERSION`, the host/protocol version (host Mali reports 1.4.343) and Mesa's 1.4.354
headers. DroidDeck's glibc ICD has no Android cap and reports 1.4; VoxDeck's bionic NDK r27
toolchain tops out at API 35, which is enough for DXVK 2.x and 3.x. `MaliVenus.venusDxvk` now
keeps the configured DXVK 2.x or newer build on Venus; DXVK 1.x picks still fall back to
`dxvk-1.11.1-sarek` for the 1.10.x Mali shader bug described below.

At API 35 Mesa's build enables Android's native C11 `<threads.h>` (`thrd_create@LIBC_R`, ...),
which bionic only has from API 30; the modern flavor still supports `minSdk 29` (Android 10).
`mesa-bionic-pthread.patch` stops Mesa's `meson.build` from setting `HAVE_THRD_CREATE` on Android,
so it compiles its pthread-based C11 emulation (`src/c11/impl/threads_posix.c`), as the API 29
build did. The ICD's undefined libc symbols stay at `@LIBC`/`@LIBC_O` only.

The hashes of the staged Venus files (ICD, layer, layer manifest and the four `jniLibs`) are
recorded in `tools/venus/venus.sha256`; verify them from the repo root with
`sha256sum -c tools/venus/venus.sha256`.

### Rebuilding and updating

`ci-build.sh` fetches DroidDeck at `DROIDDECK_COMMIT` (`fetch-droiddeck.sh`, applying
`layer-bionic.patch` and `layer-device-fix.patch`), the upstream sources, then builds and stages
everything. It needs
`ANDROID_NDK_HOME` (VoxDeck pins NDK 27.3.13750724), `meson`/`ninja` and a python3 with
`mako`/`pyyaml`/`packaging` first on `PATH`, `patchelf` (`pip install patchelf`), `git`, `curl`,
`tar` and `patch`.

* Manual: set the pins in `tools/venus/pins.env`, run
  `tools/venus/ci-build.sh --stage`, commit the pin and the rebuilt files together.
* Release builds: pass `-PrefreshMaliVenus=true` to an `assemble*Release` / `bundle*Release` task
  (for example `./gradlew -PrefreshMaliVenus=true :app:bundleModernRelease`) to make it depend on
  the Gradle task `refreshMaliVenusLibraries`, which runs `ci-build.sh --stage` first, so that
  release never ships libraries that differ from `pins.env`. Without the property, release builds
  ship the committed, pinned files and need no extra tools; debug builds always reuse the
  committed files.
* Drift report: `tools/venus/check-updates.sh` compares the pins with upstream (DroidDeck
  `tools/venus` and `tools/gamescope` changes since `DROIDDECK_COMMIT`, DroidDeck-Components'
  newest `venus.tzst` release, Mesa, virglrenderer, libepoxy and Vulkan-Headers tags). The
  `Mali Venus pins` workflow runs it on PRs that touch `tools/venus` and weekly, and writes the
  report to the job summary. It exits non-zero when DroidDeck changed under `tools/venus` or
  `tools/gamescope`.

To take a newer DroidDeck or upstream version: bump the matching value in `pins.env` (and copy
any new DroidDeck patch names into `ci-build.sh`/`build-vtest.sh`/`build-icd.sh` if DroidDeck adds
files), run `tools/venus/ci-build.sh --stage`, run the Mali unit tests and a build, then commit
the pin and the rebuilt libraries together.

## Where it is wired

* `app/src/main/java/app/gamenative/mali/`
  * `VenusComponent.kt`: the ported DroidDeck component. Stages the ICD and the compat layer into
    `filesDir/venus` and `imagefs/usr/local/lib/droiddeck-mali`, writes both manifests, starts
    `libvirgl_test_server.so --venus --no-virgl --socket-path <files>/venus/vtest.sock` with
    `LD_LIBRARY_PATH=nativeLibraryDir`, `RENDER_SERVER_EXEC_PATH=<nativeLibraryDir>/libvirgl_render_server.so`,
    `TMPDIR=cacheDir`, and stops it with the session. Implements `EnvironmentComponent`, so
    `XEnvironment` starts it before the guest and stops it on exit.
  * `MaliAutoRoute.kt`: ported auto-route rules (DroidDeck's `BRIDGE` is VoxDeck's `NORMAL`).
  * `MaliCompatLayer.kt`: ported layer manifest/disable env.
  * `MaliVenus.kt`: the decision (Mali GPU + bionic container + toggle + component present) and
    the spoken/logged status.
* `XServerScreen.kt` (`setupXEnvironment`): decides the route on Mali, stages the component, adds
  `VenusComponent` to the `XEnvironment`, applies the Venus env after
  `extractGraphicsDriverFiles` and all container env vars, keeps the compat layer idle with
  `DROIDDECK_MALI_COMPAT_DISABLE=1`/`DROIDDECK_MALI_COMPAT=0` when a Mali session uses the normal
  path, and calls `VoxDeckSpeechRouter.announce` with "Mali Venus graphics active." or
  "Mali normal graphics active. …". On non-Mali GPUs nothing is decided or announced.
* `BionicProgramLauncherComponent.applyGamescopeEnv`: always sets `VK_ICD_FILENAMES` to the
  `adrenotools_gamescope` shim ICD. On Gamescope + Venus, `setGamescopeGuestEnv` prefixes only the
  guest command with `/system/bin/env ...` carrying the Venus env, so gamescope and Xwayland stay
  on the normal Mali gamescope stack (shim ICD + gndrm).
* `FossilizeManager`: skips its capture layer and the wrapper shader replay on a Venus session
  (Mesa's own shader cache is used); the normal path is unchanged.
* `GraphicsTab.kt` + `ContainerData.maliVenus` (stored as container extra `maliVenus`): a
  "Mali Venus (Vulkan)" switch shown only on Mali. Unset = auto (on unless the GPU is a G2-Ultra),
  matching DroidDeck's `MaliAutoRoute.venusStallsOn`. Toggling speaks "Mali Venus graphics on/off
  for the next launch".
* Env vars on the Venus route (`VenusComponent.guestEnv`, DroidDeck's list plus explicit sync):
  `VK_ICD_FILENAMES=<files>/venus/virtio_icd.json`, `VN_DEBUG=vtest`,
  `VTEST_SOCKET_NAME=<files>/venus/vtest.sock`, `MESA_VK_WSI_DEBUG=sw,noshm` on X11 (and
  `MESA_VK_WSI_DEBUG=sw` on gamescope), `DROIDDECK_MALI_COMPAT=1`, `DD_VENUS=1`,
  `GAMESCOPE_NO_YCBCR_SAMPLERS=1`, `GAMESCOPE_DISABLE_EXPLICIT_SYNC=1`. On X11 the whole session
  gets them. On Gamescope + Venus only the guest command (Wine/game) gets them; the session env
  sets `DROIDDECK_MALI_COMPAT=0`/`DD_VENUS=0` and gamescope/Xwayland use the shim ICD. VoxDeck
  already sets `XWAYLAND_NO_GLAMOR=1` on non-Adreno gamescope sessions and `GALLIUM_DRIVER=zink`.

On X11, Mesa's software WSI would otherwise pick its SHM pixmap path: VoxDeck's X server
advertises MIT-SHM, DRI3 and Present, but `MITSHMExtension` has no CreatePixmap (opcode 5), so
`x11_image_init`'s `xcb_shm_create_pixmap` fails, `PresentExtension.presentPixmap` throws
`BadPixmap` on the missing pixmap, and no frame reaches the window while the game keeps
running. `noshm` clears `wants_shm`/`has_mit_shm`, so `x11_present_to_x11_sw` uses
`xcb_put_image`, which the X server implements (`DrawRequests.putImage`). Gamescope stays on
`sw` because its Wayland backend presents through shared memory.

## gamescope WSI patches and Mali payload

`tools/gamescope/patches` carries the GameNative/VoxDeck bionic build train `0001`-`0059` plus the
WSI-layer and Mali/Venus gamescope patches from DroidDeck (0117, 0119, 0920-0936, 0998, 0999),
with `tools/gamescope/PATCHES.md`. VoxDeck ships two bionic gamescope payloads in
`app/src/main/assets`:

* non-Mali GPUs stage `gamescope-gamenative-20261226.1-voxdeck.tzst` (unchanged standard payload
  with VoxDeck's rebuilt Xwayland);
* Mali GPUs stage `gamescope-gamenative-20261227.2-mali.tzst`: upstream GameNative `20261223.1`
  (gn-vkshim WSI proxy `4186083e`, `libgndrm_shim.so` `5f6d557a`) with VoxDeck's rebuilt
  `bin/gamescope` (`e49d87f2`; adds A59 = DroidDeck 0927: shm buffers upload on every commit, and
  A60: a shm import is not an exportable scan-out image on a gamenative-drm session, so it asks
  the daemon scan-out pool for no buffer per commit, A61: a scan-out image whose pool row
  stride is the tight pitch keeps its DRM modifier list, so the gn-vkshim ICD backs it with a
  daemon pool buffer the presenter publishes, A62: present-path diagnostics on stderr and the
  pool-safe scan-out storage shadow, so the pool-backed scan-out image only needs TRANSFER_DST,
  and A63: a shm Wayland commit is signaled ready on a gamenative-drm session instead of waiting
  on a memory fence that has no fd, with a waiter-failure fallback and commit/focus diagnostics)
  and its rebuilt `bin/Xwayland` (`b3e027e7`) swapped in. It must stay with the matching upstream daemon
  `libgamenative_drm_mali.so` (GameNative main `49fde4326f`); the old daemon stays as
  `libgamenative_drm.so` for non-Mali. The superseded `20261223.4-mali`, `20261223.3-mali` and
  DroidDeck-patched `20261226.2-mali` builds are
  documented in `PATCHES.md` for history.

The source pins, hash list and rebuild/verify script for the Mali payload are
`tools/gamescope/rebuild-payload.sh` and `tools/gamescope/payload-20261227.2-mali.sha256`; see
`PATCHES.md`, "Reproducible build and verification". The script rebuilds both `bin/gamescope` and
`bin/Xwayland` from source; the Xwayland change is xserver patch X1 in
`tools/gamescope/patches/xserver`.

`GamescopePayload.ensure(context, mali = ...)` stages the payload per GPU and the Mali status line
adds "Mali gamescope payload active." on every Mali gamescope session. On X11 with Venus the Venus
env is applied to the whole session. On Gamescope + Venus the ICD is split per process: gamescope
and Xwayland use the normal Mali gamescope stack (shim ICD + gndrm) and only the Wine/game command
gets the Venus env. A Pixel 9a (Mali-G715, Android 17) phone test ran Gamescope + Venus +
Wrapper-gamenative + DXVK 3.2.1-1-gplasync-0 for a long session; Gamescope with Venus off and
X11 with Venus on were not tested in that run.

## DXVK 1.10.3 and geometryStreams

DXVK 1.10.3 (VoxDeck's default DXVK on non-Turnip GPUs) always requests `geometryStreams` with
`transformFeedback`, although it only checks `transformFeedback` and never uses geometry streams.
Mali-G715 drivers report `transformFeedback` true and `geometryStreams` false (one stream), so
the Venus ICD refused `vkCreateDevice` with `VK_ERROR_FEATURE_NOT_PRESENT` on the phone.
`layer-device-fix.patch` clears the `geometryStreams` request for the driver call when the driver
reports it false, and puts it back afterwards, like the `robustBufferAccess2` handling. The layer
now also logs the result, gaps, feature chain and enabled extensions when `vkCreateDevice` fails.

## Host Vulkan probe

Before routing to Venus, `MaliVenus.decide` runs `HostVulkanProbe` (`libhostvkprobe.so`, source
and build script in `tools/hostvkprobe`). It probes the phone's real Vulkan driver for Vulkan 1.2,
`VK_KHR_external_memory_fd`/`VK_KHR_external_semaphore_fd`, and device-local/host-visible memory
types. The six DXVK-required features (`fillModeNonSolid`, `multiViewport`, `shaderClipDistance`,
`shaderCullDistance`, `textureCompressionBC`, `robustBufferAccess2`) are written to the output as
`feat_*` lines for diagnostics only and never fail the probe: Mali drivers lack them, and the
Mali compat Vulkan layer that the Venus route stages in the guest reports and emulates them for
DXVK. The full probe output is logged, so the next launch log shows every `feat_*` value. Only a
passing probe routes to Venus. A failure speaks one short line naming the failed check ("Mali
normal graphics active. Venus probe failed: ...") and uses the normal path; load, call and parse
failures are caught, so an unexpected Mali driver does not crash.

## Verification

The ICD, layer, server libraries and gamescope payloads were built and inspected (`readelf`:
bionic, arm64, 16 KB-aligned LOAD segments, expected `NEEDED`/exports; the Mali payload carries
upstream gamescope `9bae61d2` and VoxDeck's rebuilt `bin/Xwayland`, and both binaries in the Mali
payload rebuild byte-for-byte with `rebuild-payload.sh`). The API 35 ICD is built from the verified
Mesa 26.2.5 archive and inspected (compile flags `-DANDROID_API_LEVEL=35 -DANDROID_STRICT`, exported
`vk_icd*` entry points); the layer asset rebuilds byte-for-byte from the pinned DroidDeck source
plus VoxDeck's patches (sha256 `34224a52d99e6fc115df9873196f7305f16a0b95d0b60a1ceac1a9e4c8ed7325`).
The host Vulkan probe was built and its parser/status logic unit-tested.

Phone test on a Pixel 9a (Mali-G715, Android 17), Hearthstone container, Gamescope,
Wrapper-gamenative, DXVK-GPLASYNC 3.2.1-1 (`dxvk-3.2.1-1-gplasync-0`), Mali Venus on:

* `dxgi.log`: `DXVK: v3.2.1-1-gplasync` and
  `Found device: Virtio-GPU Venus (Mali-G715) (venus 26.2.5)`.
* `d3d11.log`: `D3D_FEATURE_LEVEL_11_0`, 1280x720 swapchain, 32 cached shaders, 8 compiler threads,
  no DXVK errors.
* Session ran a long time (gn-vkshim proxy submit #67532, ATOMIC heartbeat #67519), with only
  `VK_LAYER_DROIDDECK_mali_compat` loaded and no `libbcn_layer`. It ended with
  `[gamescopereaper] reaper: No guest process left. Ending session.` and
  `[gamescope] launch: Primary child shut down!`, with no BCN mutex crash, no fdsan error and no
  new crash logcat entries.
* Exit-time noise: after the game exited, Wine aborted on
  `unimplemented function UIAutomationCore.DLL.UiaDisconnectAllProviders` (from Hearthstone.exe),
  and gamescope printed `drmModeRmFB failed: Bad file descriptor` during teardown.

DXVK 2.7.1 on Mali Venus, X11 with Venus on and Gamescope with Venus off were not tested in this
run. If Gamescope still reports ENOTCONN, set container env `GNDRM_LOG_DAEMON=1` and
`GNDRM_LOG_SHIM=1` (both known env vars in the app) and send the Wine log.
