#!/usr/bin/env bash
# Rebuild VoxDeck's gndrm display daemon (libgamenative_drm.so and
# libgamenative_drm_mali.so) from source.
#
# The script:
#   1. clones https://github.com/GameNative/gamenative-drm.git at commit
#      99d7ec0093e15d21538b92fe5424be100384b773;
#   2. applies the VoxDeck patches under tools/gndrm/patches in filename order:
#      0001-nativeGrabLayer.patch (one-shot layer copy for Read Screen on
#      Gamescope) and 0002-virtual-keyboard-modifiers.patch (announces
#      Ctrl/Shift/Alt to the Gamescope seat with zwp_virtual_keyboard_v1.modifiers);
#   3. installs the pinned standalone workspace manifest (tools/gndrm/Cargo.toml)
#      and lockfile (tools/gndrm/Cargo.lock) used by the daemon rebuild;
#   4. builds modules/gndrm-android for aarch64-linux-android with Rust 1.101.0
#      and NDK r27d (API 29 linker, 16 KB page alignment);
#   5. checks the output hash, 16 KB alignment and the nativeGrabLayer and
#      nativeKey exports, and optionally stages the library as both daemon names
#      in the app;
#   6. verifies the two checked-in libraries (--verify-only).
#
# Usage: tools/gndrm/rebuild-gndrm.sh [options]
#   --verify-only       Verify the checked-in libraries without fetching/building
#   --work DIR          Fresh build directory (must be absent or empty)
#   --output FILE       Write the rebuilt library to FILE
#   --stage             Install the rebuilt library as libgamenative_drm.so and
#                       libgamenative_drm_mali.so in app/src/main/jniLibs/arm64-v8a
#   --allow-diff        Exit 0 if the build succeeds but the hash differs
#   -h, --help          Show this help
#
# Environment: ANDROID_NDK_HOME must point to NDK 27.3.13750724 (or
# $ANDROID_HOME/ndk/27.3.13750724 must exist). cargo/rustc 1.101.0 with the
# aarch64-linux-android target must be on PATH (or reachable through RUSTUP_HOME
# and CARGO_HOME). Exit status: 0 on success and hash match; 1 on build or hash
# failure; 2 on usage or missing-tool errors.

set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
HERE="$ROOT/tools/gndrm"
PATCH_DIR="$HERE/patches"
MANIFEST="$HERE/Cargo.toml"
LOCK="$HERE/Cargo.lock"
REPO_URL="https://github.com/GameNative/gamenative-drm.git"
COMMIT="99d7ec0093e15d21538b92fe5424be100384b773"
EXPECTED_SHA256="14dc080217491092b09466fbdc4daabd1e91ce331e6f9eb363a590c88cc34125"
EXPECTED_SIZE=828688
JNI_EXPORT_COUNT=22
JNI_SYMBOLS=(
    Java_app_gamenative_display_GameNativeDrm_nativeGrabLayer
    Java_app_gamenative_display_GameNativeDrm_nativeKey
)
LIB_DIR="$ROOT/app/src/main/jniLibs/arm64-v8a"
LIB_NAMES=(libgamenative_drm.so libgamenative_drm_mali.so)

usage() {
    awk 'NR > 1 { if ($0 !~ /^#/) exit; sub(/^# ?/, ""); print }' "${BASH_SOURCE[0]}"
}

log() { printf '== %s\n' "$*"; }

die() { printf 'ERROR: %s\n' "$*" >&2; exit 1; }

need_cmd() {
    command -v "$1" >/dev/null 2>&1 || die "required host command not found: $1"
}

sha256_of() { sha256sum "$1" | awk '{print $1}'; }

size_of() { stat -c '%s' "$1"; }

check_alignment() {
    local so="$1" type align value n=0
    while read -r type align; do
        [[ "$type" == "LOAD" ]] || continue
        n=$((n + 1))
        if [[ "$align" =~ ^0x([0-9a-fA-F]+)$ ]]; then
            value=$((16#${BASH_REMATCH[1]}))
        else
            die "cannot read LOAD alignment in $so: $align"
        fi
        (( value >= 0x4000 )) || die "LOAD segment $n in $so is aligned to $align (< 16 KB)"
    done < <(readelf -lW "$so" | awk '$1 == "LOAD" { print $1, $NF }')
    (( n > 0 )) || die "no LOAD segments found in $so"
}

check_symbols() {
    local so="$1" count symbol
    for symbol in "${JNI_SYMBOLS[@]}"; do
        readelf --dyn-syms -W "$so" \
            | awk -v want="$symbol" '$NF == want { found = 1 } END { exit !found }' \
            || die "$so does not export $symbol"
    done
    count=$(readelf --dyn-syms -W "$so" \
        | awk '$NF ~ /^Java_app_gamenative_display_GameNativeDrm_/ { n++ } END { print n + 0 }')
    [[ "$count" == "$JNI_EXPORT_COUNT" ]] \
        || die "$so exports $count GameNativeDrm JNI functions, expected $JNI_EXPORT_COUNT"
}

verify_lib() {
    local so="$1" got_sha got_size
    [[ -f "$so" ]] || die "missing $so"
    got_sha=$(sha256_of "$so")
    got_size=$(size_of "$so")
    [[ "$got_size" == "$EXPECTED_SIZE" ]] \
        || die "$so is $got_size bytes, expected $EXPECTED_SIZE"
    [[ "$got_sha" == "$EXPECTED_SHA256" ]] \
        || die "$so sha256 is $got_sha, expected $EXPECTED_SHA256"
    check_alignment "$so"
    check_symbols "$so"
    log "OK $so ($got_size bytes, sha256 $got_sha, 16 KB aligned, $JNI_EXPORT_COUNT JNI exports)"
}

VERIFY_ONLY=0
ALLOW_DIFF=0
STAGE=0
WORK_ARG=""
OUTPUT_ARG=""

while [[ $# -gt 0 ]]; do
    case "$1" in
        --verify-only) VERIFY_ONLY=1; shift ;;
        --allow-diff) ALLOW_DIFF=1; shift ;;
        --stage) STAGE=1; shift ;;
        --work) [[ $# -ge 2 ]] || { echo "missing value for --work" >&2; exit 2; }; WORK_ARG="$2"; shift 2 ;;
        --output) [[ $# -ge 2 ]] || { echo "missing value for --output" >&2; exit 2; }; OUTPUT_ARG="$2"; shift 2 ;;
        -h|--help) usage; exit 0 ;;
        *) echo "unknown argument: $1" >&2; exit 2 ;;
    esac
done

if (( VERIFY_ONLY )); then
    for name in "${LIB_NAMES[@]}"; do
        verify_lib "$LIB_DIR/$name"
    done
    exit 0
fi

for cmd in git cargo rustc readelf sha256sum stat; do need_cmd "$cmd"; done
[[ -f "$MANIFEST" ]] || die "pinned manifest not found: $MANIFEST"
[[ -f "$LOCK" ]] || die "pinned lockfile not found: $LOCK"
shopt -s nullglob
PATCHES=("$PATCH_DIR"/*.patch)
shopt -u nullglob
(( ${#PATCHES[@]} > 0 )) || die "no patches found in $PATCH_DIR"

NDK="${ANDROID_NDK_HOME:-}"
if [[ -z "$NDK" ]]; then
    for base in "${ANDROID_HOME:-}" "$HOME/Android/Sdk"; do
        if [[ -n "$base" && -x "$base/ndk/27.3.13750724/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android29-clang" ]]; then
            NDK="$base/ndk/27.3.13750724"
            break
        fi
    done
fi
[[ -n "$NDK" ]] || die "no NDK found; set ANDROID_NDK_HOME to Android NDK 27.3.13750724"
CLANG="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android29-clang"
[[ -x "$CLANG" ]] || die "NDK linker not found: $CLANG"

log "rustc: $(rustc --version)"
log "cargo: $(cargo --version)"
log "NDK:   $NDK"

CLEAN_WORK=0
if [[ -n "$WORK_ARG" ]]; then
    WORK="$WORK_ARG"
    if [[ -d "$WORK" && -n "$(ls -A "$WORK" 2>/dev/null)" ]]; then
        die "--work directory is not empty: $WORK"
    fi
    mkdir -p "$WORK"
else
    WORK="$(mktemp -d "${TMPDIR:-/tmp}/voxdeck-gndrm.XXXXXX")"
    CLEAN_WORK=1
    trap 'rm -rf "$WORK"' EXIT
fi

SRC="$WORK/gamenative-drm"
log "fetching $REPO_URL at $COMMIT"
git clone -q --no-checkout "$REPO_URL" "$SRC"
git -C "$SRC" checkout -q "$COMMIT"
actual_commit="$(git -C "$SRC" rev-parse HEAD)"
[[ "$actual_commit" == "$COMMIT" ]] || die "checked out $actual_commit, expected $COMMIT"

for patch in "${PATCHES[@]}"; do
    log "applying $patch"
    git -C "$SRC" apply --check "$patch"
    git -C "$SRC" apply "$patch"
done
install -m 0644 "$MANIFEST" "$SRC/Cargo.toml"
install -m 0644 "$LOCK" "$SRC/Cargo.lock"

export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$CLANG"
export RUSTFLAGS="-C link-arg=-Wl,-z,max-page-size=16384 -C link-arg=-Wl,-z,common-page-size=16384"
# Some sandbox shells export ARGV0; keep rustup/cargo from mistaking it for argv[0].
unset ARGV0 2>/dev/null || true

log "building gndrm-android (release, aarch64-linux-android)"
(cd "$SRC" && cargo build --release --locked --target aarch64-linux-android -p gndrm-android)

SO="$SRC/target/aarch64-linux-android/release/libgamenative_drm.so"
[[ -f "$SO" ]] || die "cargo did not produce $SO"

BUILT_SHA=$(sha256_of "$SO")
BUILT_SIZE=$(size_of "$SO")
log "built $SO ($BUILT_SIZE bytes, sha256 $BUILT_SHA)"
check_alignment "$SO"
check_symbols "$SO"

if [[ "$BUILT_SHA" == "$EXPECTED_SHA256" && "$BUILT_SIZE" == "$EXPECTED_SIZE" ]]; then
    log "MATCH: sha256 $EXPECTED_SHA256"
else
    log "MISMATCH: expected $EXPECTED_SIZE bytes, sha256 $EXPECTED_SHA256"
    if (( ! ALLOW_DIFF )); then
        exit 1
    fi
fi

if [[ -n "$OUTPUT_ARG" ]]; then
    mkdir -p "$(dirname "$OUTPUT_ARG")"
    cp "$SO" "$OUTPUT_ARG"
    log "wrote $OUTPUT_ARG"
fi

if (( STAGE )); then
    mkdir -p "$LIB_DIR"
    for name in "${LIB_NAMES[@]}"; do
        cp "$SO" "$LIB_DIR/$name"
        log "staged $LIB_DIR/$name"
    done
fi

if (( CLEAN_WORK == 0 )); then
    log "build tree kept at $SRC"
fi
