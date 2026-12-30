#!/usr/bin/env bash
# Rebuild VoxDeck's freestanding Windows speech bridge DLLs from source.
#
# Source: native/speech-bridge/ (VoxDeck code, not from Wine Access). The
# DLLs have no C runtime and no TLS callbacks; only kernel32 is imported and
# WinSock loads on the first speech call.
#
# The script:
#   1. builds nvdaControllerClient32.dll, Tolk.dll, nvdaControllerClient64.dll
#      and Tolk.dll with mingw-w64 (same commands as
#      native/speech-bridge/build.sh) or with Zig's Clang/LLD MinGW driver
#      (--toolchain zig);
#   2. compares each built file with tools/wine-access/binaries.sha256;
#   3. copies the built files to --output DIR (DIR/x86 and DIR/x64) and/or
#      --stage into app/src/main/assets/voxdeck/speech-bridge/{x86,x64}/ when
#      the hashes match (or when --allow-diff is given). sapi.dll is not touched.
#
# Usage: tools/wine-access/rebuild-speech-bridges.sh [options]
#   --verify-only       Verify shipped binaries against binaries.sha256 and exit
#   --toolchain NAME    auto (default), mingw or zig
#   --zig PATH          Zig executable for zig mode (or set $ZIG)
#   --work DIR          Fresh build directory (must be absent or empty)
#   --output DIR        Copy built DLLs to DIR/x86 and DIR/x64
#   --stage             Install the built DLLs under app/src/main/assets/voxdeck/speech-bridge
#   --allow-diff        Exit 0 if the build succeeds but the hash differs
#   -h, --help          Show this help
#
# Exit status: 0 on success (and byte-for-byte match, or with --allow-diff);
# 1 on build or hash verification failure; 2 on usage or missing-tool errors.

set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
HERE="$ROOT/tools/wine-access"
HASH_FILE="$HERE/binaries.sha256"
SRC="$ROOT/native/speech-bridge"
ASSET_REL="app/src/main/assets/voxdeck/speech-bridge"
ASSET_DIR="$ROOT/$ASSET_REL"
FILES=(x86/nvdaControllerClient32.dll x86/Tolk.dll x64/nvdaControllerClient64.dll x64/Tolk.dll)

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
    # -ffreestanding stops zig from adding this path, so pass it explicitly.
    ZIG_INC=(-isystem "$ZIG_LIB/libc/include/any-windows-any")
}

has_mingw_speech() {
    command -v i686-w64-mingw32-gcc >/dev/null 2>&1 &&
    command -v x86_64-w64-mingw32-gcc >/dev/null 2>&1
}

if [[ "$TOOLCHAIN" == "auto" ]]; then
    if has_mingw_speech; then
        TOOLCHAIN="mingw"
    elif command -v zig >/dev/null 2>&1 || [[ -n "$ZIG_ARG" || -n "${ZIG:-}" ]]; then
        TOOLCHAIN="zig"
    else
        die "no mingw-w64 or zig toolchain found; install mingw-w64 or pass --toolchain zig --zig PATH"
    fi
fi

case "$TOOLCHAIN" in
    mingw)
        has_mingw_speech || die "mingw-w64 compilers are not on PATH (need i686-w64-mingw32-gcc and x86_64-w64-mingw32-gcc)"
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
    WORK="$(mktemp -d "${TMPDIR:-/tmp}/voxdeck-speech-bridge.XXXXXX")"
fi
WORK="$(cd "$WORK" && pwd)"
OUT="$WORK/out"
mkdir -p "$OUT/x86" "$OUT/x64"
if (( KEEP_WORK )); then
    trap 'printf "Build directory kept at %s\n" "$WORK"' EXIT
else
    trap 'rm -rf "$WORK"' EXIT
fi

if [[ "$TOOLCHAIN" == "mingw" ]]; then
    CC32="i686-w64-mingw32-gcc"
    CC64="x86_64-w64-mingw32-gcc"
    CFLAGS=(-std=c11 -O2 -Wall -Wextra -Werror -shared -nostdlib -ffreestanding -fno-builtin -fno-stack-protector -mno-stack-arg-probe -Wl,--no-insert-timestamp)
    log "Toolchain: mingw-w64 ($("$CC32" --version | head -n 1))"
    log "Building x86 speech bridge DLLs"
    "$CC32" "${CFLAGS[@]}" -Wl,--entry,_DllMain@12 -Wl,--kill-at \
        -o "$OUT/x86/nvdaControllerClient32.dll" "$SRC/nvda_bridge.c" -lkernel32
    "$CC32" "${CFLAGS[@]}" -Wl,--entry,_DllMain@12 -Wl,--kill-at \
        -o "$OUT/x86/Tolk.dll" "$SRC/tolk_bridge.c" -lkernel32
    log "Building x64 speech bridge DLLs"
    "$CC64" "${CFLAGS[@]}" -Wl,--entry,DllMain \
        -o "$OUT/x64/nvdaControllerClient64.dll" "$SRC/nvda_bridge.c" -lkernel32
    "$CC64" "${CFLAGS[@]}" -Wl,--entry,DllMain \
        -o "$OUT/x64/Tolk.dll" "$SRC/tolk_bridge.c" -lkernel32
else
    CFLAGS=(-std=c11 -O2 -Wall -Wextra -Werror -shared -nostdlib -ffreestanding -fno-builtin -fno-stack-protector -mno-stack-arg-probe)
    cat > "$WORK/nvda32.def" <<'EOF'
EXPORTS
nvdaController_testIfRunning=nvdaController_testIfRunning@0
nvdaController_speakText=nvdaController_speakText@4
nvdaController_cancelSpeech=nvdaController_cancelSpeech@0
nvdaController_brailleMessage=nvdaController_brailleMessage@4
nvdaController_speakSsml=nvdaController_speakSsml@16
nvdaController_setOnSsmlMarkReachedCallback=nvdaController_setOnSsmlMarkReachedCallback@4
nvdaController_getProcessId=nvdaController_getProcessId@4
EOF
    log "Toolchain: zig $("$ZIG_BIN" version) ($ZIG_BIN)"
    log "Building x86 speech bridge DLLs"
    "$ZIG_BIN" cc -target x86-windows-gnu "${ZIG_INC[@]}" "${CFLAGS[@]}" \
        -Wl,--entry,DllMain@12 \
        -o "$OUT/x86/nvdaControllerClient32.dll" "$SRC/nvda_bridge.c" "$WORK/nvda32.def" -lkernel32
    "$ZIG_BIN" cc -target x86-windows-gnu "${ZIG_INC[@]}" "${CFLAGS[@]}" \
        -Wl,--entry,DllMain@12 \
        -o "$OUT/x86/Tolk.dll" "$SRC/tolk_bridge.c" -lkernel32
    log "Building x64 speech bridge DLLs"
    "$ZIG_BIN" cc -target x86_64-windows-gnu "${ZIG_INC[@]}" "${CFLAGS[@]}" \
        -Wl,--entry,DllMain \
        -o "$OUT/x64/nvdaControllerClient64.dll" "$SRC/nvda_bridge.c" -lkernel32
    "$ZIG_BIN" cc -target x86_64-windows-gnu "${ZIG_INC[@]}" "${CFLAGS[@]}" \
        -Wl,--entry,DllMain \
        -o "$OUT/x64/Tolk.dll" "$SRC/tolk_bridge.c" -lkernel32
fi

for f in "${FILES[@]}"; do
    [[ -f "$OUT/$f" ]] || die "build did not produce $OUT/$f"
done

log "Comparing built DLLs with $HASH_FILE"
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
    mkdir -p "$OUTPUT_ARG/x86" "$OUTPUT_ARG/x64"
    for f in "${FILES[@]}"; do
        cp "$OUT/$f" "$OUTPUT_ARG/$f"
    done
    log "Wrote DLLs to $OUTPUT_ARG"
fi

if (( STAGE )); then
    mkdir -p "$ASSET_DIR/x86" "$ASSET_DIR/x64"
    for f in "${FILES[@]}"; do
        cp "$OUT/$f" "$ASSET_DIR/$f"
    done
    log "Staged DLLs in $ASSET_REL"
fi

exit 0
