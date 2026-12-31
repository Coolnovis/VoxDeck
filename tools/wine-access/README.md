# Wine Access helper and speech bridge rebuilds

VoxDeck's Android Wine Access helper lives in `native/wine-access-android/`. It
is an Android port of Stormux Wine Access:

- Upstream repository: <https://git.stormux.org/storm/wine-access>
- Base commit: `f9aa0dabed8c30136799fa56b2e4ac936b1bb4db` (2026-11-03,
  "Code review and fixes.")
- License: LGPL-2.1-or-later (`native/wine-access-android/LICENSE`)

The Android port keeps only the helper subset needed by VoxDeck (the Windows
helper, hook DLLs and 32-bit host). Upstream `main.cpp` is replaced by
`android_wine_access.cpp`, and VoxDeck adds `access_log.h` and
`test_wine_access.py`.

## Patches

- `patches/0001-wine-access-android-helper.patch` is the diff from upstream
  `f9aa0da` to the adapted helper sources in `native/wine-access-android/`:
  `android_wine_access.cpp`, `access_log.h`, `test_wine_access.py`, and the
  changes to `build.sh`, `bootstrapper_controls.cpp/.h`, `control_class.h`,
  `foreground_hooks.h`, `hook_exclusions.h`, `menu_host32.c` and
  `notification_hook.c`. It deletes upstream `main.cpp`.
  Apply it with `git apply` in a checkout of upstream commit `f9aa0da`; the
  resulting helper files match the files under `native/wine-access-android/`.

The speech bridge sources in `native/speech-bridge/` are VoxDeck code, not from
Wine Access. The x86 and x64 `sapi.dll` copies in
`app/src/main/assets/voxdeck/speech-bridge/` come from `native/sapi-bridge/`
and are not changed by these scripts.

## Shipped binaries

`binaries.sha256` lists the eight Windows binaries built for this line:

- `app/src/main/assets/voxdeck/wine-access/`: `android-wine-access.exe`,
  `wine-access-menu.dll`, `wine-access-menu32.dll`,
  `wine-access-menu-host32.exe`
- `app/src/main/assets/voxdeck/speech-bridge/x86/`:
  `nvdaControllerClient32.dll`, `Tolk.dll`
- `app/src/main/assets/voxdeck/speech-bridge/x64/`:
  `nvdaControllerClient64.dll`, `Tolk.dll`

## Rebuild scripts

Both scripts support `--verify-only`, `--toolchain auto|mingw|zig`,
`--zig PATH` (or `$ZIG`), `--work DIR`, `--output DIR`, `--stage`,
`--allow-diff` and `-h/--help`. `--verify-only` runs `sha256sum -c` on
`binaries.sha256` without building.

### `rebuild-helper.sh`

Builds the four Wine Access helper files from `native/wine-access-android/`
into a work directory, compares each output with the shipped hash, and can copy
them with `--output DIR` or `--stage` into the app assets.

- `--toolchain mingw` (default when the `mingw-w64` compilers are on `PATH`)
  runs the same commands as `native/wine-access-android/build.sh`.
- `--toolchain zig` uses Zig's bundled Clang/LLD MinGW driver and headers
  (tested with Zig 0.17.1). For 32-bit `wine-access-menu32.dll` the script
  generates a `.def` file that mirrors the mingw `-Wl,--kill-at` exports.
- `--toolchain auto` chooses mingw when available, otherwise zig.

### `rebuild-speech-bridges.sh`

Builds the four freestanding speech bridge DLLs (`nvdaControllerClient32.dll`,
`Tolk.dll`, `nvdaControllerClient64.dll`, `Tolk.dll`) from
`native/speech-bridge/`. The DLLs have no C runtime and no TLS callbacks; only
`kernel32` is imported and WinSock loads on the first speech call. `--output`
writes `DIR/x86/` and `DIR/x64/`; `--stage` replaces only those four DLLs in
`app/src/main/assets/voxdeck/speech-bridge/` and leaves `sapi.dll` alone.

- Mingw mode runs the commands from `native/speech-bridge/build.sh` with
  `-Wl,--kill-at` and `-Wl,--entry,_DllMain@12` for x86.
- Zig mode uses a generated `.def` file for the x86 NVDA exports and
  `--entry,DllMain@12`; x64 uses `--entry,DllMain`. Zig rejects
  `-Wl,--no-insert-timestamp`, so the script leaves it out in zig mode.

## Toolchain and reproducibility notes

- The CI workflow `.github/workflows/wine-access-build.yml` builds the four
  helper files with mingw-w64 GCC and compares them with the staged assets.
- On this branch the staged `android-wine-access.exe`,
  `wine-access-menu-host32.exe` and the four speech bridge DLLs were built with
  Zig 0.17.1 (Clang/LLD with MinGW headers). The staged `wine-access-menu.dll`
  and `wine-access-menu32.dll` are the earlier mingw-w64 GCC 13 builds from
  `native/wine-access-android/`.
- LLD writes a reproducible link hash and PDB debug directory that depend on
  the absolute output path and toolchain. A rebuild from the same source can
  therefore differ from a shipped binary by about 20 metadata bytes (PE header
  timestamp and debug directory) with identical section contents. The scripts
  report `MATCH` or `MISMATCH` for each file and exit 1 on a mismatch unless
  `--allow-diff` is given. Use `--verify-only` to check the exact shipped
  hashes.
