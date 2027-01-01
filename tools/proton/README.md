# Proton 11.0-2 ARM64ec crypt32 certificate fd fix

## The bug

Wine thread `0188` aborts with `EXCEPTION_WINE_ASSERTION` right after it loads
builtin `rsaenh.dll`. Android bionic reports `fdsan: double-close of file
descriptor 239 detected` on that thread first.

The source is Wine's `crypt32` Unix library, `dlls/crypt32/unixlib.c`:

- `import_certs_from_file(fd)` calls `fdopen(fd, "r")` and then `fclose(fp)`,
  which consumes and closes `fd`. If `fdopen` fails, it returns without closing
  `fd` at all.
- `import_certs_from_path()` calls `import_certs_from_file(fd)` for a regular
  file, then falls through to its unconditional `close(fd)`.

So every regular certificate file is closed twice. Between the two closes
another thread can reuse that descriptor number. In this crash the reused
descriptor was the `FILE*` the Wine loader used to load `rsaenh.dll` on thread
`0188`; crypt32's stray `close(fd)` closed it, and when thread `0188` called
`fclose()` bionic fdsan reported the double-close and aborted.

Proof from the exact shipped component:

- Component `proton-11.0-2-arm64ec-13` comes from
  `https://downloads.gamenative.app/proton-11.0-2-arm64ec-13.wcp`
  (sha256 `2c53d73c0e2f762d39a1421e62c0ba1b4beda8c60b4af5253512edb7525918ad`).
- Its `lib/wine/aarch64-unix/crypt32.so` (sha256
  `808f06d3296c8fb121960a406ff8d3f86ade4186d4d5c2d45d4b97f5c75878ba`)
  disassembles so that the call to `fclose@plt` at `0x74b0` branches directly
  to the shared `close@plt` at `0x6e14`.
- Rebuilding the unpatched file from the pinned source with this directory's
  script reproduces the shipped `.text`, `.rodata`, `.plt` and data sections
  byte-for-byte (`.text` sha256
  `88d26fc814bfe58c167a1be50ad568a4773d801eedb0dcffe7aaf629f8fb678c`).

## The fix

The source patch is `crypt32-close-cert-fd.patch`, from
GameNative/proton-wine PR #211 (commit
`5e335343e8f13618028820bfa500f6fb19a8053e`):

- `import_certs_from_file()` closes `fd` when `fdopen()` fails.
- `import_certs_from_path()` returns after `import_certs_from_file()` succeeds,
  so the descriptor is closed once. Directory and invalid-type paths still
  close the descriptor they opened themselves.

Pinned source: `GameNative/proton-wine`, commit
`63a44331fa731813d55cea5f5e914c5995e4033b` (the `proton_11.0-2` commit that
built this component). See `pins.env` for URLs, hashes and the NDK version.

## Rebuild

```sh
tools/proton/rebuild-crypt32.sh
```

Requirements: Android NDK `27.3.13750724`, `curl`, `tar`, `patch`, `sha256sum`,
and coreutils. Set `ANDROID_NDK_ROOT` if the NDK is not in the repository's
usual toolchain location. The script downloads and verifies the pinned source
tarball, applies the patch, compiles `dlls/crypt32/unixlib.c` for
`aarch64-linux-android28`, strips it, verifies the fixed SHA-256
`05a9b64b2e87cc31a69a23d7976c9bd2d4b6c5c0b90c216912875404373842f8`, and writes
`app/src/main/assets/proton/crypt32.so`.

## Runtime delivery

`ProtonCrypt32Fix.applyIfNeeded()` runs at the start of `setupXEnvironment()`
before Wine starts. It replaces only `lib/wine/aarch64-unix/crypt32.so` whose
SHA-256 is the original vulnerable hash, and verifies the bundled asset against
the fixed hash before an atomic rename and `chmod 0755`. Other Proton versions
and mismatched files are left unchanged.

## Phone test

The fix shipped in test build 20261262 and ran on a Pixel 9a (Mali-G715, Android 17) with the
Hearthstone container on Gamescope, Wrapper-gamenative and DXVK-GPLASYNC 3.2.1-1. The session
ran a long time and ended cleanly, with no `fdsan` error and no new crash logcat buffer entries
(the newest entries were still the old 12-31 19:23 and 21:15 crashes). Exit-time noise was
separate from crypt32: Wine aborted on
`unimplemented function UIAutomationCore.DLL.UiaDisconnectAllProviders` (from Hearthstone.exe),
and gamescope printed `drmModeRmFB failed: Bad file descriptor` during teardown.

Before the phone test there was no tombstone for the 21:15 abort because Wine caught `SIGABRT`
and converted it to `EXCEPTION_WINE_ASSERTION`; the conclusion came from the log order, the exact
shipped binary, the matching source, and upstream PR #211's identical `rsaenh` + fdsan +
`0x80000101` signature.
