#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
OUT_DIR="${1:-$SCRIPT_DIR/out}"
mkdir -p "$OUT_DIR/x86" "$OUT_DIR/x64"

# No C runtime, no TLS callbacks, no msvcrt or ws2_32 import. Only kernel32 is imported
# and ws2_32 is loaded on the first speech call. The entry point is DllMain itself, so
# Wine's ARM64EC loader does not run MinGW CRT/TLS callbacks under the loader lock.
CFLAGS="-std=c11 -O2 -Wall -Wextra -Werror -shared -nostdlib -ffreestanding -fno-builtin -fno-stack-protector -mno-stack-arg-probe -Wl,--no-insert-timestamp"

echo "Building 32-bit Windows PE speech bridge DLLs..."
i686-w64-mingw32-gcc $CFLAGS -Wl,--entry,_DllMain@12 -Wl,--kill-at \
    -o "$OUT_DIR/x86/nvdaControllerClient32.dll" \
    "$SCRIPT_DIR/nvda_bridge.c" -lkernel32

i686-w64-mingw32-gcc $CFLAGS -Wl,--entry,_DllMain@12 -Wl,--kill-at \
    -o "$OUT_DIR/x86/Tolk.dll" \
    "$SCRIPT_DIR/tolk_bridge.c" -lkernel32

echo "Building 64-bit Windows PE speech bridge DLLs..."
x86_64-w64-mingw32-gcc $CFLAGS -Wl,--entry,DllMain \
    -o "$OUT_DIR/x64/nvdaControllerClient64.dll" \
    "$SCRIPT_DIR/nvda_bridge.c" -lkernel32

x86_64-w64-mingw32-gcc $CFLAGS -Wl,--entry,DllMain \
    -o "$OUT_DIR/x64/Tolk.dll" \
    "$SCRIPT_DIR/tolk_bridge.c" -lkernel32

ls -lh "$OUT_DIR/x86" "$OUT_DIR/x64"
