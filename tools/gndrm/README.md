# gndrm display daemon (`libgamenative_drm.so`)

VoxDeck ships the gndrm daemon in the app under two names: `libgamenative_drm.so` (non-Mali
GPUs) and `libgamenative_drm_mali.so` (Mali GPUs). Both files are the same binary.
`GameNativeDrm` loads the one that matches the GPU. The JNI class is
`app.gamenative.display.GameNativeDrm`; this branch adds `nativeGrabLayer` for one-shot Read
Screen capture on Gamescope.

## Source and patch

- **Repository:** https://github.com/GameNative/gamenative-drm.git
- **Commit:** `99d7ec0093e15d21538b92fe5424be100384b773` (`injector: type committed text
  through gamescope's input method (#92)`)
- **Crate:** `modules/gndrm-android` (cdylib `gamenative_drm`), workspace modules
  `modules/gndrm-uapi`, `modules/gndrm-daemon`, `modules/gndrm-android`
- **Patch:** `tools/gndrm/patches/0001-nativeGrabLayer.patch` — adds
  `Java_app_gamenative_display_GameNativeDrm_nativeGrabLayer` to `modules/gndrm-android/src/lib.rs`
  and the export allowlist, and `AscState::grab_last_frame` / `copy_last_buffer` to `asc.rs`. The
  call locks the layer's current AHardwareBuffer once, converts it to Android `ARGB_8888`, and
  crops it to the published source rectangle (the game area).
- **Pinned build workspace:** `tools/gndrm/Cargo.toml` and `tools/gndrm/Cargo.lock` are the
  standalone three-crate workspace manifest and lockfile used by the Mali daemon rebuild.

## Build command

Prerequisites: Rust 1.101.0 with the `aarch64-linux-android` target, Android NDK r27d
(`27.3.13750724`), `git`, `readelf`, `sha256sum`. Set `ANDROID_NDK_HOME` to the NDK directory.

```sh
export ANDROID_NDK_HOME=/path/to/android-ndk-r27d
tools/gndrm/rebuild-gndrm.sh --stage
```

The script clones the repository at the commit above, applies the patch, installs the pinned
manifest and lockfile, and runs this build:

```sh
CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER=$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android29-clang \
RUSTFLAGS='-C link-arg=-Wl,-z,max-page-size=16384 -C link-arg=-Wl,-z,common-page-size=16384' \
cargo build --release --locked --target aarch64-linux-android -p gndrm-android
```

Options: `--verify-only` checks the two checked-in libraries without a build; `--work DIR` keeps
the build tree in a fresh directory; `--output FILE` copies the rebuilt library to FILE;
`--allow-diff` reports a hash mismatch without failing.

## Output hashes

Both shipped copies are byte-for-byte the same output:

| File | Bytes | SHA-256 |
|---|---:|---|
| `app/src/main/jniLibs/arm64-v8a/libgamenative_drm.so` | 828,384 | `0cf196435838b5ecaade13cdb4af976a7461e8a16cf8ebaf0641809baa66d73d` |
| `app/src/main/jniLibs/arm64-v8a/libgamenative_drm_mali.so` | 828,384 | `0cf196435838b5ecaade13cdb4af976a7461e8a16cf8ebaf0641809baa66d73d` |

- All ELF `LOAD` segments are aligned to `0x4000` (16 KB page size).
- The dynamic symbol table has 22 JNI exports, including
  `Java_app_gamenative_display_GameNativeDrm_nativeGrabLayer`.
