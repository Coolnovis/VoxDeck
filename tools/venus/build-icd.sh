#!/usr/bin/env bash
# Builds Mesa's Venus ICD (libvulkan_virtio.so) for VoxDeck's modern bionic container.
#
# DroidDeck builds the ICD with glibc (tools/venus/ci-build.sh runs Debian in Docker). VoxDeck's
# modern container is bionic, so the same Mesa source and DroidDeck's mesa-venus-vtest.patch
# plus VoxDeck's mesa-bionic-pthread.patch (keeps Mesa's pthread C11 emulation so the ICD still
# loads on Android 10 / API 29, where bionic has no native C11 threads) are built here with the NDK,
# against VoxDeck's bionic X11 libraries and the build-time X11 headers from
# zchwen-stack/Virtio-Venus-for-Android. The Android version script
# normally exports only HMI; it is extended with the vk_icd* entry points so the Khronos loader in
# imagefs loads the library as an ICD.
#
# The build targets Android API 35 (aarch64-linux-android35-clang, -Dplatform-sdk-version=35).
# Mesa's src/virtio/vulkan/vn_instance.h caps VN_MAX_API_VERSION under ANDROID_STRICT to Vulkan
# 1.1 below API 33, 1.3 from API 33 and 1.4 from API 36. API 35 makes the ICD report Vulkan
# 1.3.354 (VN_MAX_API_VERSION, min with the host/protocol 1.4.x and the 1.4.354 headers), and
# Mesa's Android strict extension whitelist exposes VK_KHR_maintenance5, VK_KHR_maintenance6 and
# VK_KHR_load_store_op_none from API 35; DXVK 2.x and 3.x require them (VK_KHR_pipeline_library
# is allowed from API 31). The old API 29 build reported Vulkan 1.1.354, so DXVK 2.0+ skipped
# the Venus device with "Device does not support Vulkan 1.3".
#
# The XCB libraries are linked against empty stub libraries that carry the imagefs SONAMEs
# (libxcb.so.1, ...); the symbols stay undefined and resolve from imagefs/usr/lib at runtime, so
# no imagefs extract is needed to build.
#
# Needs: ANDROID_NDK_HOME (VoxDeck's NDK 27.3.13750724), meson, ninja and a python3 with
# mako/pyyaml/packaging first on PATH, curl, tar, patch, git.
# usage: ANDROID_NDK_HOME=... [DROIDDECK_SRC=/path/to/droiddeck] tools/venus/build-icd.sh <out-dir>
set -euo pipefail
HERE=$(cd "$(dirname "$0")" && pwd)
# shellcheck source=pins.env
source "$HERE/pins.env"
OUT=${1:?usage: build-icd.sh <out-dir>}
WORK=${WORK:-$HERE/../../build/venus-icd-work}
NDK=${ANDROID_NDK_HOME:?set ANDROID_NDK_HOME to the NDK (VoxDeck pins 27.3.13750724)}
TC=$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin
[ -x "$TC/aarch64-linux-android35-clang" ] || { echo "NDK clang not found under $TC" >&2; exit 1; }
X11=$WORK/x11-headers
mkdir -p "$WORK" "$OUT"

if [ -z "${DROIDDECK_SRC:-}" ]; then
    DROIDDECK_SRC=$WORK/droiddeck
    "$HERE/fetch-droiddeck.sh" "$DROIDDECK_SRC"
fi

if [ ! -s "$WORK/x11-headers/xcb/xcb.h" ]; then
    curl -sSfL -o "$WORK/venus-helpers.tar.gz" \
        "https://github.com/$HELPERS_REPO/archive/$HELPERS_COMMIT.tar.gz"
    rm -rf "$WORK/venus-helpers" "$X11"
    mkdir -p "$WORK/venus-helpers"
    tar -xf "$WORK/venus-helpers.tar.gz" -C "$WORK/venus-helpers" --strip-components=1 \
        "Virtio-Venus-for-Android-$HELPERS_COMMIT/build-helpers/x11-headers"
    mv "$WORK/venus-helpers/build-helpers/x11-headers" "$X11"
    rm -rf "$WORK/venus-helpers" "$WORK/venus-helpers.tar.gz"
fi

MESA_PATCHES=("$DROIDDECK_SRC/tools/venus/mesa-venus-vtest.patch" "$HERE/mesa-bionic-pthread.patch")
PATCH_STAMP=$(cat "${MESA_PATCHES[@]}" | sha256sum | cut -d' ' -f1)
if [ -d "$WORK/mesa-$MESA_VERSION" ] && [ "$(cat "$WORK/mesa-$MESA_VERSION/.voxdeck-patched" 2>/dev/null)" != "$PATCH_STAMP" ]; then
    rm -rf "$WORK/mesa-$MESA_VERSION"
fi
if [ ! -d "$WORK/mesa-$MESA_VERSION" ]; then
    curl -sSfL -o "$WORK/mesa.tar.xz" "${MESA_TARBALL_URL:-https://archive.mesa3d.org/mesa-$MESA_VERSION.tar.xz}"
    if [ -n "${MESA_TARBALL_SHA256:-}" ]; then
        echo "$MESA_TARBALL_SHA256  $WORK/mesa.tar.xz" | sha256sum -c -
    fi
    tar -xf "$WORK/mesa.tar.xz" -C "$WORK"
    rm -f "$WORK/mesa.tar.xz"
fi
SRC=$WORK/mesa-$MESA_VERSION
if [ ! -f "$SRC/.voxdeck-patched" ]; then
    for p in "${MESA_PATCHES[@]}"; do
        patch -s -d "$SRC" -p1 < "$p"
    done
    python3 - "$SRC/src/vulkan/vulkan-android.sym" <<'PY'
import sys

path = sys.argv[1]
text = open(path).read()
anchor = "\t\tHMI;\n"
if "vk_icdGetInstanceProcAddr" not in text:
    if anchor not in text:
        sys.exit("unexpected vulkan-android.sym layout")
    text = text.replace(
        anchor,
        anchor
        + "\t\tvk_icdGetInstanceProcAddr;\n"
        + "\t\tvk_icdGetPhysicalDeviceProcAddr;\n"
        + "\t\tvk_icdNegotiateLoaderICDInterfaceVersion;\n",
    )
    open(path, "w").write(text)
PY
    echo "$PATCH_STAMP" > "$SRC/.voxdeck-patched"
fi

# Empty shared libraries with the runtime SONAMEs from VoxDeck's imagefs/usr/lib.
STUBS=$WORK/stubs
mkdir -p "$STUBS"
echo "int voxdeck_xcb_stub;" > "$STUBS/stub.c"
make_stub() {
    local soname=$1 linkname=$2
    "$TC/aarch64-linux-android35-clang" -shared -fPIC -Wl,-soname,"$soname" -o "$STUBS/$soname" "$STUBS/stub.c"
    ln -sf "$soname" "$STUBS/$linkname"
}
make_stub libxcb.so.1 libxcb.so
make_stub libxcb-randr.so.0 libxcb-randr.so
make_stub libX11-xcb.so.1 libX11-xcb.so
make_stub libxcb-dri3.so.0 libxcb-dri3.so
make_stub libxcb-present.so.0 libxcb-present.so
make_stub libxcb-xfixes.so.0 libxcb-xfixes.so
make_stub libxcb-sync.so.1 libxcb-sync.so
make_stub libxcb-shm.so.0 libxcb-shm.so
make_stub libxshmfence.so.1 libxshmfence.so

PC=$WORK/pc
mkdir -p "$PC"
mk() {
    local name=$1 ver=$2 libs=$3
    cat > "$PC/$name.pc" <<EOF
prefix=/usr
exec_prefix=\${prefix}
includedir=$X11
Name: $name
Description: bionic x11 build headers for VoxDeck's Venus ICD
Version: $ver
Cflags: -I\${includedir}
Libs: -L$STUBS $libs
EOF
}
mk xcb 1.16.1 "-lxcb"
mk xcb-randr 1.16.1 "-lxcb-randr"
mk x11-xcb 1.8.1 "-lX11-xcb"
mk xcb-dri3 1.16.1 "-lxcb-dri3"
mk xcb-present 1.16.1 "-lxcb-present"
mk xcb-xfixes 1.16.1 "-lxcb-xfixes"
mk xcb-sync 1.16.1 "-lxcb-sync"
mk xcb-shm 1.16.1 "-lxcb-shm"
mk xshmfence 1.3.2 "-lxshmfence"

cat > "$WORK/cross.ini" <<EOF
[binaries]
ar = '$TC/llvm-ar'
c = '$TC/aarch64-linux-android35-clang'
cpp = ['$TC/aarch64-linux-android35-clang++', '-fno-exceptions', '-fno-unwind-tables', '-fno-asynchronous-unwind-tables']
strip = '$TC/llvm-strip'
pkg-config = '/usr/bin/pkg-config'
[built-in options]
c_args = ['-idirafter', '$X11']
cpp_args = ['-idirafter', '$X11']
c_link_args = ['-Wl,-z,max-page-size=16384', '-Wl,--no-as-needed']
cpp_link_args = ['-static-libstdc++', '-Wl,-z,max-page-size=16384', '-Wl,--no-as-needed']
[properties]
pkg_config_libdir = '$PC'
[host_machine]
system = 'android'
cpu_family = 'aarch64'
cpu = 'armv8'
endian = 'little'
EOF

rm -rf "$WORK/out"
meson setup "$WORK/out" "$SRC" --cross-file "$WORK/cross.ini" --buildtype release -Db_ndebug=true --strip \
    -Db_lundef=false \
    --force-fallback-for=libdrm \
    -Dplatforms=android,x11 -Dplatform-sdk-version=35 -Dandroid-stub=true \
    -Dandroid-libbacktrace=disabled -Dandroid-libperfetto=disabled \
    -Dvulkan-drivers=virtio -Dgallium-drivers= -Dllvm=disabled \
    -Dglx=disabled -Degl=disabled -Dgbm=disabled -Dopengl=false -Dgles1=disabled -Dgles2=disabled \
    -Dzstd=disabled -Dxmlconfig=disabled -Dvideo-codecs= \
    -Dvulkan-layers= -Dtools= -Dbuild-tests=false -Dvalgrind=disabled -Dlibunwind=disabled \
    -Dallow-fallback-for=libdrm -Dlibdrm:default_library=static -Dxlib-lease=disabled
ninja -C "$WORK/out" src/virtio/vulkan/libvulkan_virtio.so
"$TC/llvm-strip" --strip-unneeded -o "$OUT/libvulkan_virtio.so" "$WORK/out/src/virtio/vulkan/libvulkan_virtio.so"
echo "built $OUT/libvulkan_virtio.so (Mesa $MESA_VERSION + DroidDeck $DROIDDECK_COMMIT + mesa-bionic-pthread.patch)"
