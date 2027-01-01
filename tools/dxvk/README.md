# DXVK packages

## DXVK-GPLASYNC 3.2.1-1 (manifest id `3.2.1-1-gplasync-0`)

Adds DXVK-GPLASYNC 3.2.1-1 for Mali Venus. DXVK 2.7.1 stays the default; on Venus, DXVK 2.x and
3.x keep the configured build once the API 35 Venus ICD reports Vulkan 1.3.354, and DXVK 1.x
still uses DXVK-Sarek 1.11.1 (`MaliVenus.venusDxvk`).

### Sources

* Upstream DXVK 3.2.1, tag `v3.2.1` (2026-12-08):
  <https://github.com/doitsujin/dxvk/releases/tag/v3.2.1>
* Async fork `Ph42oN/dxvk-gplasync`, tag `v3.2.1-1` (2026-12-19), commit
  `0b53a846087a17d55362c4678dec830acd8fc419` ("Update to dxvk 3.2.1"):
  <https://gitlab.com/Ph42oN/dxvk-gplasync/-/tags/v3.2.1-1>
* Source archive:
  <https://gitlab.com/Ph42oN/dxvk-gplasync/-/archive/v3.2.1-1/dxvk-gplasync-v3.2.1-1.tar.gz>
  SHA-256 `252ad5e8a6d5d349298502ff86668a9ff833becad521436c0a6f24e6dd5272cb`
* Bionic package (WinlatorWCPHub `.wcp`, 6,027,604 bytes):
  <https://github.com/Arihany/WinlatorWCPHub/releases/download/DXVK-GPLASYNC/dxvk-gplasync-3.2.1-1.wcp>
  SHA-256 `fe126e690c8d5cb9f0a0a05a32164fa191975e9c644da51e79d235bdc3cc19bb`
  Its `profile.json` has `"type": "DXVK"`, `"versionName": "3.2.1-1-gplasync"`,
  `"versionCode": 0`, so `ContentsManager.getEntryName` gives `DXVK-3.2.1-1-gplasync-0` and the
  manifest id is `3.2.1-1-gplasync-0`.

### Changes needed

* `manifest.json`: add the `3.2.1-1-gplasync-0` entry (id, name, `.wcp` URL, `"variant": "bionic"`).
  No build or download script is needed; the app installs `.wcp` content through
  `ManifestInstaller` / `ContentsManager`. The app fetches the remote manifest from GameNative's
  master branch, so the entry becomes selectable there when that manifest is updated.
* `MaliVenus.kt`: `venusDxvk` keeps the configured build for DXVK 2.x and newer on Venus; DXVK
  1.x still gets `dxvk-1.11.1-sarek`. `XServerScreen.kt` passes the configured
  `dxwrapperConfig.version` to `venusDxvk`.
* No default change: `DefaultVersion.DXVK` and the container configs are untouched, and the new
  entry is placed after `2.7.1-1-gplasync-0` in the DXVK list.

### Check the hashes

```sh
curl -L -o dxvk-gplasync-v3.2.1-1.tar.gz \
  https://gitlab.com/Ph42oN/dxvk-gplasync/-/archive/v3.2.1-1/dxvk-gplasync-v3.2.1-1.tar.gz
sha256sum dxvk-gplasync-v3.2.1-1.tar.gz   # 252ad5e8...6dd5272cb

curl -L -o dxvk-gplasync-3.2.1-1.wcp \
  https://github.com/Arihany/WinlatorWCPHub/releases/download/DXVK-GPLASYNC/dxvk-gplasync-3.2.1-1.wcp
sha256sum dxvk-gplasync-3.2.1-1.wcp      # fe126e69...dc3cc19bb
```

### Venus notes

The Venus ICD is Mesa 26.2.5 built for Android API 35 (`tools/venus/build-icd.sh`), so it reports
Vulkan 1.3.354 (the earlier API 29 build reported 1.1.354 and DXVK 2.0+ skipped it). The DroidDeck
Mali compat layer shipped at `DROIDDECK_COMMIT` (`tools/venus/pins.env`) reports and emulates the
missing Mali features (`fillModeNonSolid`, `multiViewport`, `robustBufferAccess2`,
`shaderClipDistance`, `shaderCullDistance`, `textureCompressionBC`, `dualSrcBlend`, plus
`multiDrawIndirect`, `depthClipEnable` and `nullDescriptor`). DXVK 2.7.1 requires Vulkan 1.3,
`VK_KHR_maintenance5` (API 35 whitelist) and `VK_KHR_pipeline_library` (API 31 whitelist); DXVK
3.1.1 and 3.2.1 additionally require `VK_KHR_maintenance6`, `VK_KHR_load_store_op_none` (both API
35 whitelist) and `VK_EXT_depth_clip_enable`, so the API 35 ICD exposes the extensions both need.
Tested on a Pixel 9a (Mali-G715, Android 17) with Gamescope, Wrapper-gamenative and
DXVK-GPLASYNC 3.2.1-1 (`dxvk-3.2.1-1-gplasync-0`) on Mali Venus: `dxgi.log` showed
`DXVK: v3.2.1-1-gplasync` and `Found device: Virtio-GPU Venus (Mali-G715) (venus 26.2.5)`;
`d3d11.log` showed `D3D_FEATURE_LEVEL_11_0`, a 1280x720 swapchain, 32 cached shaders, 8 compiler
threads and no DXVK errors. DXVK 2.7.1 was not tested in that run.
