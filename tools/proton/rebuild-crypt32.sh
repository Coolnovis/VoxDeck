#!/usr/bin/env bash
# Rebuild Proton 11.0-2 ARM64ec's aarch64-unix crypt32.so from pinned source
# and install it as the VoxDeck asset app/src/main/assets/proton/crypt32.so.
#
# The compile line mirrors the flags GameNative's build-step-arm64ec.sh uses
# for Wine unix libraries, scoped to the one affected source file so the
# rebuild is fast and reproducible. With the patch removed, this build
# reproduces the shipped crypt32.so's code and data sections byte-for-byte.
set -euo pipefail

script_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
repo_root="$(cd "$script_dir/../.." && pwd)"
# shellcheck source=pins.env
. "$script_dir/pins.env"

work_dir="${WORK_DIR:-/tmp/voxdeck-proton-crypt32}"
src_dir="$work_dir/src"
build_dir="$work_dir/build"
tarball="${PROTON_TARBALL_CACHE:-$work_dir/proton-wine-$PROTON_COMMIT.tar.gz}"
out_asset="$repo_root/app/src/main/assets/proton/crypt32.so"

find_ndk() {
    local candidate
    for candidate in \
        "${ANDROID_NDK_ROOT:-}" \
        "${ANDROID_NDK_HOME:-}" \
        "$repo_root/toolchain/android-sdk/ndk/$ANDROID_NDK_VERSION" \
        "$repo_root/../toolchain/android-sdk/ndk/$ANDROID_NDK_VERSION" \
        "$HOME/Android/Sdk/ndk/$ANDROID_NDK_VERSION"; do
        if [ -n "$candidate" ] && [ -x "$candidate/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android28-clang" ]; then
            printf '%s\n' "$candidate"
            return 0
        fi
    done
    return 1
}

ndk="$(find_ndk || true)"
if [ -z "$ndk" ]; then
    echo "error: Android NDK $ANDROID_NDK_VERSION not found; set ANDROID_NDK_ROOT" >&2
    exit 1
fi
ndk_bin="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin"
cc="$ndk_bin/aarch64-linux-android28-clang"
strip="$ndk_bin/llvm-strip"
readelf="$ndk_bin/llvm-readelf"
for tool in "$cc" "$strip" "$readelf"; do
    [ -x "$tool" ] || { echo "error: missing NDK tool $tool" >&2; exit 1; }
done

mkdir -p "$work_dir"

if [ ! -f "$tarball" ]; then
    echo "Downloading $PROTON_TARBALL_URL"
    curl -fsSL --retry 3 -o "$tarball.part" "$PROTON_TARBALL_URL"
    mv "$tarball.part" "$tarball"
fi
echo "$PROTON_TARBALL_SHA256  $tarball" | sha256sum -c -

rm -rf "$src_dir" "$build_dir"
mkdir -p "$src_dir" "$build_dir/include/gnutls" "$build_dir/ntdll"
tar -xzf "$tarball" -C "$src_dir" --strip-components=1
(cd "$src_dir" && patch -p1 --batch --forward < "$script_dir/crypt32-close-cert-fd.patch")

# Wine's configure normally generates config.h and uses the Termux gnutls
# headers. crypt32/unixlib.c only needs these gnutls declarations; it resolves
# the functions from libgnutls.so at runtime through dlopen/dlsym.
: > "$build_dir/include/config.h"
cat > "$build_dir/include/gnutls/pkcs12.h" <<'EOF'
#ifndef CRYPT32_GNUTLS_STUB_H
#define CRYPT32_GNUTLS_STUB_H
#include <stddef.h>
typedef struct gnutls_pkcs12_int *gnutls_pkcs12_t;
typedef struct gnutls_x509_privkey_int *gnutls_x509_privkey_t;
typedef struct gnutls_x509_crt_int *gnutls_x509_crt_t;
typedef struct gnutls_x509_crl_int *gnutls_x509_crl_t;
typedef struct { unsigned char *data; unsigned int size; } gnutls_datum_t;
#define GNUTLS_E_SUCCESS 0
#define GNUTLS_E_SHORT_MEMORY_BUFFER (-51)
#define GNUTLS_X509_FMT_DER 0
#define GNUTLS_PK_RSA 1
extern int gnutls_global_init(void);
extern void gnutls_global_deinit(void);
extern void gnutls_global_set_log_function(void (*)(int, const char *));
extern void gnutls_global_set_log_level(int);
extern void gnutls_perror(int);
extern int gnutls_pkcs12_init(gnutls_pkcs12_t *);
extern void gnutls_pkcs12_deinit(gnutls_pkcs12_t);
extern int gnutls_pkcs12_import(gnutls_pkcs12_t, const gnutls_datum_t *, int, unsigned int);
extern int gnutls_x509_crt_export(gnutls_x509_crt_t, int, void *, size_t *);
extern int gnutls_x509_privkey_export_rsa_raw2(gnutls_x509_privkey_t, gnutls_datum_t *, gnutls_datum_t *, gnutls_datum_t *, gnutls_datum_t *, gnutls_datum_t *, gnutls_datum_t *, gnutls_datum_t *, gnutls_datum_t *);
#endif
EOF

# Link-time ntdll.so stub: the real ntdll.so in the Proton tree supplies these
# symbols at runtime; the DT_NEEDED entry must say ntdll.so as in the shipped file.
cat > "$build_dir/ntdll/ntdll_stub.c" <<'EOF'
void *__wine_dbg_get_channel_flags(void) { return 0; }
void __wine_dbg_header(void) {}
void __wine_dbg_output(void) {}
void *__wine_dbg_strdup(void) { return 0; }
EOF
"$cc" -shared -fPIC -nostdlib -Wl,-soname,ntdll.so \
    "$build_dir/ntdll/ntdll_stub.c" -o "$build_dir/ntdll/ntdll.so"

"$cc" -shared -fPIC -O2 -g0 -fno-strict-aliasing -fvisibility=hidden \
    -Wno-declaration-after-statement -Wno-implicit-function-declaration -Wno-int-conversion \
    -D__WINESRC__ -DWINE_UNIX_LIB -D_WIN64 -D_CRYPT32_ -DGNUTLS_PK_RSA=1 \
    -DSONAME_LIBGNUTLS='"libgnutls.so"' -DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES \
    -I"$build_dir/include" -I"$src_dir/include" -I"$src_dir/dlls/crypt32" \
    "$src_dir/dlls/crypt32/unixlib.c" \
    -Wl,-soname,crypt32.so -Wl,-Bsymbolic -Wl,-z,now -Wl,-z,max-page-size=16384 \
    -Wl,-rpath,/data/data/com.termux/files/usr/lib \
    -L"$build_dir/ntdll" -Wl,--no-as-needed -l:ntdll.so -ldl -lc \
    -o "$build_dir/crypt32.so"

"$strip" --strip-all "$build_dir/crypt32.so"

actual_sha="$(sha256sum "$build_dir/crypt32.so" | awk '{print $1}')"
if [ "$actual_sha" != "$CRYPT32_FIXED_SHA256" ]; then
    echo "error: rebuilt crypt32.so sha256 is $actual_sha, expected $CRYPT32_FIXED_SHA256" >&2
    exit 1
fi
"$readelf" -d "$build_dir/crypt32.so" | grep -q 'Library soname: \[crypt32.so\]'
"$readelf" -d "$build_dir/crypt32.so" | grep -q 'Shared library: \[ntdll.so\]'
"$readelf" --dyn-syms "$build_dir/crypt32.so" | grep -q '__wine_unix_call_funcs'
"$readelf" --dyn-syms "$build_dir/crypt32.so" | grep -q '__wine_unix_call_wow64_funcs'

mkdir -p "$(dirname "$out_asset")"
install -m 0644 "$build_dir/crypt32.so" "$out_asset"
echo "Built $out_asset"
echo "  sha256 $actual_sha"
echo "  size   $(stat -c %s "$out_asset") bytes"
