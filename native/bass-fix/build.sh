#!/usr/bin/env bash
set -euo pipefail

# Build the x64 BASS_ChannelUpdate retry shim. Needs Zig (zig cc); the repository uses
# the same Windows GNU target for the Wine Access helper rebuild.
#
#   native/bass-fix/build.sh [OUT_DIR]
#
# Copy OUT_DIR/x64/bass.dll to app/src/main/assets/voxdeck/bass-fix/x64/bass.dll.

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
OUT_DIR="${1:-$SCRIPT_DIR/out}"
ZIG_BIN="${ZIG:-zig}"
mkdir -p "$OUT_DIR/x64"

# Freestanding: only kernel32 is imported, no C runtime, no TLS directory. Entry point is
# DllMain itself (see bass_shim.c). bass_exports.def forwards every other BASS export
# to bass_real.dll, the game's own DLL copied beside the shim at install or launch time.
"$ZIG_BIN" cc -target x86_64-windows-gnu -shared -O2 -nostdlib -ffreestanding \
    -fno-builtin -fno-stack-protector -mno-stack-arg-probe \
    -Wall -Wextra -Werror -Wl,--entry,DllMain \
    -o "$OUT_DIR/x64/bass.dll" \
    "$SCRIPT_DIR/bass_shim.c" "$SCRIPT_DIR/bass_exports.def" -lkernel32

ls -lh "$OUT_DIR/x64"
