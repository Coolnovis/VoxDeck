#!/usr/bin/env bash
# Rebuild VoxDeck's Wine Access Windows helper binaries from source.
#
# The helper source is native/wine-access-android/, VoxDeck's Android port of
# Stormux wine-access (upstream https://git.stormux.org/storm/wine-access at
# commit f9aa0dabed8c30136799fa56b2e4ac936b1bb4db; see tools/wine-access/README.md
# and tools/wine-access/patches/0001-wine-access-android-helper.patch).
#
# The script:
#   1. builds android-wine-access.exe, wine-access-menu.dll,
#      wine-access-menu32.dll and wine-access-menu-host32.exe with mingw-w64
#      (same commands as native/wine-access-android/build.sh) or with Zig's
#      Clang/LLD MinGW driver (--toolchain zig);
#   2. compares each built file with tools/wine-access/binaries.sha256;
#   3. copies the built files to --output DIR and/or --stage into
#      app/src/main/assets/voxdeck/wine-access/ when the hashes match (or when
#      --allow-diff is given).
#
# Usage: tools/wine-access/rebuild-helper.sh [options]
#   --verify-only       Verify shipped binaries against binaries.sha256 and exit
#   --toolchain NAME    auto (default), mingw or zig
#   --zig PATH          Zig executable for zig mode (or set $ZIG)
#   --work DIR          Fresh build directory (must be absent or empty)
#   --output DIR        Copy the built binaries to DIR
#   --stage             Install the built binaries under app/src/main/assets/voxdeck/wine-access
#   --allow-diff        Exit 0 if the build succeeds but the hash differs
#   -h, --help          Show this help
#
# Exit status: 0 on success (and byte-for-byte match, or with --allow-diff);
# 1 on build or hash verification failure; 2 on usage or missing-tool errors.

set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
HERE="$ROOT/tools/wine-access"
HASH_FILE="$HERE/binaries.sha256"
SRC="$ROOT/native/wine-access-android"
ASSET_REL="app/src/main/assets/voxdeck/wine-access"
ASSET_DIR="$ROOT/$ASSET_REL"
FILES=(android-wine-access.exe wine-access-menu.dll wine-access-menu32.dll wine-access-menu-host32.exe)

usage() {
    awk 'NR > 1 { if ($0 !~ /^#/) exit; sub(/^# ?/, ""); print }' "${BASH_SOURCE[0]}"
}

log() { printf '== %s\n' "$*"; }
die() { printf 'ERROR: %s\n' "$*" >&2; exit 1; }

need_cmd() {
    command -v "$1" >/dev/null 2>&1 || die "required host command not found: $1"
}

sha256_of() { sha256sum "$1" | awk '{print $1}'; }

expected_sha() {
    local want="$1"
    awk -v want="$want" '
        length($0) >= 67 && substr($0, 1, 64) ~ /^[0-9a-f]+$/ && substr($0, 65, 2) == "  " {
            if (substr($0, 67) == want) { print substr($0, 1, 64); exit }
        }' "$HASH_FILE"
}

verify_staged() {
    ( cd "$ROOT" && sha256sum -c "$HASH_FILE" )
}

VERIFY_ONLY=0
ALLOW_DIFF=0
STAGE=0
TOOLCHAIN="auto"
ZIG_ARG=""
WORK_ARG=""
OUTPUT_ARG=""

while [[ $# -gt 0 ]]; do
    case "$1" in
        --verify-only) VERIFY_ONLY=1; shift ;;
        --allow-diff) ALLOW_DIFF=1; shift ;;
        --stage) STAGE=1; shift ;;
        --toolchain) [[ $# -ge 2 ]] || { echo "missing value for --toolchain" >&2; exit 2; }; TOOLCHAIN="$2"; shift 2 ;;
        --zig) [[ $# -ge 2 ]] || { echo "missing value for --zig" >&2; exit 2; }; ZIG_ARG="$2"; shift 2 ;;
        --work) [[ $# -ge 2 ]] || { echo "missing value for --work" >&2; exit 2; }; WORK_ARG="$2"; shift 2 ;;
        --output) [[ $# -ge 2 ]] || { echo "missing value for --output" >&2; exit 2; }; OUTPUT_ARG="$2"; shift 2 ;;
        -h|--help) usage; exit 0 ;;
        *) echo "unknown argument: $1" >&2; exit 2 ;;
    esac
done

[[ -f "$HASH_FILE" ]] || die "hash list not found: $HASH_FILE"
need_cmd sha256sum
need_cmd awk

if (( VERIFY_ONLY )); then
    verify_staged || die "staged binaries do not match $HASH_FILE"
    log "OK: shipped binaries match $HASH_FILE"
    exit 0
fi

setup_zig() {
    local z="${ZIG_ARG:-${ZIG:-}}"
    if [[ -z "$z" ]]; then
        z="$(command -v zig || true)"
    fi
    [[ -n "$z" && -x "$z" ]] || die "zig not found; set --zig PATH or ZIG, or use --toolchain mingw"
    ZIG_BIN="$(readlink -f "$z")"
    ZIG_LIB="$(dirname "$ZIG_BIN")/lib"
    [[ -d "$ZIG_LIB/libc/include/any-windows-any" && -d "$ZIG_LIB/libc/mingw" ]] \
        || die "zig MinGW headers not found under $ZIG_LIB/libc"
    ZIG_INC=(-isystem "$ZIG_LIB/libc/include/any-windows-any")
}

has_mingw_helper() {
    command -v x86_64-w64-mingw32-gcc >/dev/null 2>&1 &&
    command -v x86_64-w64-mingw32-g++ >/dev/null 2>&1 &&
    command -v i686-w64-mingw32-gcc >/dev/null 2>&1
}

if [[ "$TOOLCHAIN" == "auto" ]]; then
    if has_mingw_helper; then
        TOOLCHAIN="mingw"
    elif command -v zig >/dev/null 2>&1 || [[ -n "$ZIG_ARG" || -n "${ZIG:-}" ]]; then
        TOOLCHAIN="zig"
    else
        die "no mingw-w64 or zig toolchain found; install mingw-w64 or pass --toolchain zig --zig PATH"
    fi
fi

case "$TOOLCHAIN" in
    mingw)
        has_mingw_helper || die "mingw-w64 helper compilers are not on PATH (need x86_64-w64-mingw32-gcc/g++ and i686-w64-mingw32-gcc)"
        ;;
    zig)
        setup_zig
        ;;
    *)
        die "unknown toolchain: $TOOLCHAIN (expected auto, mingw or zig)"
        ;;
esac

KEEP_WORK=0
if [[ -n "$WORK_ARG" ]]; then
    WORK="$WORK_ARG"
    if [[ -e "$WORK" ]]; then
        [[ -d "$WORK" ]] || die "work path exists and is not a directory: $WORK"
        [[ -z "$(find "$WORK" -mindepth 1 -maxdepth 1 -print -quit)" ]] || die "work directory must be empty or absent: $WORK"
    else
        mkdir -p "$WORK"
    fi
    KEEP_WORK=1
else
    WORK="$(mktemp -d "${TMPDIR:-/tmp}/voxdeck-wine-access-helper.XXXXXX")"
fi
WORK="$(cd "$WORK" && pwd)"
OUT="$WORK/out"
mkdir -p "$OUT"
if (( KEEP_WORK )); then
    trap 'printf "Build directory kept at %s\n" "$WORK"' EXIT
else
    trap 'rm -rf "$WORK"' EXIT
fi

if [[ "$TOOLCHAIN" == "mingw" ]]; then
    CC64="x86_64-w64-mingw32-gcc"
    CC32="i686-w64-mingw32-gcc"
    CXX64="x86_64-w64-mingw32-g++"
    log "Toolchain: mingw-w64 ($("$CC64" --version | head -n 1))"
    log "Building wine-access-menu.dll (x64)"
    "$CC64" -std=c11 -O2 -Wall -Wextra -shared -static-libgcc \
        -o "$OUT/wine-access-menu.dll" \
        "$SRC/menu_hook.c" "$SRC/edit_hook.c" "$SRC/scintilla_hook.c" \
        "$SRC/notification_hook.c" "$SRC/bootstrapper_hook.c" \
        -luser32 -lcomctl32 -lgdi32 -loleaut32
    log "Building wine-access-menu32.dll (x86)"
    "$CC32" -std=c11 -O2 -Wall -Wextra -shared -static-libgcc -Wl,--kill-at \
        -o "$OUT/wine-access-menu32.dll" \
        "$SRC/menu_hook.c" "$SRC/edit_hook.c" \
        "$SRC/notification_hook.c" "$SRC/bootstrapper_hook.c" \
        -luser32 -lcomctl32 -loleaut32
    log "Building wine-access-menu-host32.exe (x86)"
    "$CC32" -std=c11 -O2 -Wall -Wextra -mwindows -static-libgcc \
        -o "$OUT/wine-access-menu-host32.exe" "$SRC/menu_host32.c" -luser32
    log "Building android-wine-access.exe (x64)"
    "$CXX64" -std=c++20 -O2 -Wall -Wextra -mwindows -static-libgcc -static-libstdc++ \
        -o "$OUT/android-wine-access.exe" \
        "$SRC/android_wine_access.cpp" "$SRC/bootstrapper_controls.cpp" \
        -lws2_32 -luser32 -lcomctl32 -loleacc -lshell32 -lole32 -loleaut32 -luuid
else
    log "Toolchain: zig $("$ZIG_BIN" version) ($ZIG_BIN)"
    log "Building wine-access-menu.dll (x64)"
    "$ZIG_BIN" cc -target x86_64-windows-gnu "${ZIG_INC[@]}" \
        -std=c11 -O2 -Wall -Wextra -shared \
        -o "$OUT/wine-access-menu.dll" \
        "$SRC/menu_hook.c" "$SRC/edit_hook.c" "$SRC/scintilla_hook.c" \
        "$SRC/notification_hook.c" "$SRC/bootstrapper_hook.c" \
        -luser32 -lcomctl32 -lgdi32 -loleaut32
    cat > "$WORK/wine-access-menu32.def" <<'EOF'
EXPORTS
WineAccessMenuHook=WineAccessMenuHook@12
WineAccessInputHook=WineAccessInputHook@12
EOF
    log "Building wine-access-menu32.dll (x86)"
    "$ZIG_BIN" cc -target x86-windows-gnu "${ZIG_INC[@]}" \
        -std=c11 -O2 -Wall -Wextra -shared \
        -o "$OUT/wine-access-menu32.dll" \
        "$SRC/menu_hook.c" "$SRC/edit_hook.c" \
        "$SRC/notification_hook.c" "$SRC/bootstrapper_hook.c" \
        "$WORK/wine-access-menu32.def" \
        -luser32 -lcomctl32 -loleaut32
    log "Building wine-access-menu-host32.exe (x86)"
    "$ZIG_BIN" cc -target x86-windows-gnu "${ZIG_INC[@]}" \
        -std=c11 -O2 -Wall -Wextra -Wl,--subsystem,windows \
        -o "$OUT/wine-access-menu-host32.exe" "$SRC/menu_host32.c" -luser32
    log "Building android-wine-access.exe (x64)"
    "$ZIG_BIN" c++ -target x86_64-windows-gnu "${ZIG_INC[@]}" \
        -std=c++20 -O2 -Wall -Wextra -Wl,--subsystem,windows \
        -o "$OUT/android-wine-access.exe" \
        "$SRC/android_wine_access.cpp" "$SRC/bootstrapper_controls.cpp" \
        -lws2_32 -luser32 -lcomctl32 -loleacc -lshell32 -lole32 -loleaut32 -luuid
fi

for f in "${FILES[@]}"; do
    [[ -f "$OUT/$f" ]] || die "build did not produce $OUT/$f"
done

log "Comparing built binaries with $HASH_FILE"
MISMATCH=0
for f in "${FILES[@]}"; do
    rel="$ASSET_REL/$f"
    want="$(expected_sha "$rel")"
    [[ -n "$want" ]] || die "no hash entry for $rel"
    got="$(sha256_of "$OUT/$f")"
    size="$(stat -c '%s' "$OUT/$f")"
    if [[ "$got" == "$want" ]]; then
        log "MATCH $f sha256 $got ($size bytes)"
    else
        log "MISMATCH $f: built $got ($size bytes), shipped $want"
        MISMATCH=1
    fi
done

if (( MISMATCH )) && (( ! ALLOW_DIFF )); then
    printf 'Hash differs from the shipped binary; use --allow-diff to accept it (see tools/wine-access/README.md).\n' >&2
    exit 1
fi

if [[ -n "$OUTPUT_ARG" ]]; then
    mkdir -p "$OUTPUT_ARG"
    for f in "${FILES[@]}"; do
        cp "$OUT/$f" "$OUTPUT_ARG/$f"
    done
    log "Wrote binaries to $OUTPUT_ARG"
fi

if (( STAGE )); then
    mkdir -p "$ASSET_DIR"
    for f in "${FILES[@]}"; do
        cp "$OUT/$f" "$ASSET_DIR/$f"
    done
    log "Staged binaries in $ASSET_REL"
fi

exit 0
