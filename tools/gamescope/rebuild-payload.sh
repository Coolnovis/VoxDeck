#!/usr/bin/env bash
# Rebuild VoxDeck's Mali gamescope payload
# (app/src/main/assets/gamescope-gamenative-20261227.2-mali.tzst) from source.
#
# The script:
#   1. verifies the payload archive and every patch file against
#      tools/gamescope/payload-20261227.2-mali.sha256;
#   2. downloads/verifies the pinned sources and toolchain (Android NDK r27d,
#      Termux prefix tree, host wayland-scanner 1.26.0 for gamescope and 1.24.0
#      for Xwayland, glslangValidator 14.0.0, meson 1.13.1, ninja 1.13.2, ...);
#   3. clones GameNative/gamescope at f604d2dd7237775de5193321f9806aa455bdcf3f
#      with the pinned submodules;
#   4. applies patches 0001-0058, recreates the pinned temporary build commit
#      205b52e (shipped version tag 205b52e+), applies 0059 and wlroots W1-W4;
#   5. builds bin/gamescope for aarch64-linux-android API 28 with the pinned
#      options;
#   6. clones GameNative/xserver at 982632c4ed47c551dcb9566116cb1c9114d9ab7e
#      (see XW_COMMIT below), applies xserver patch X1, and builds
#      bin/Xwayland for aarch64-linux-android API 28 with host
#      wayland-scanner 1.24.0 and the pinned options;
#   7. extracts upstream GameNative payload 20261223.1, puts the built
#      bin/gamescope and bin/Xwayland in place, repacks with --mtime=@1798329600,
#      and compares every hash with the shipped payload.
#
# Both payload binaries are rebuilt from source; no prebuilt payload binary is
# reused.
#
# Usage: tools/gamescope/rebuild-payload.sh [options]
#   --verify-only       Verify hashes (archive, inner files, patches) and exit
#   --work DIR          Fresh build directory (must be absent or empty)
#   --cache DIR         Download cache (default: ${XDG_CACHE_HOME:-$HOME/.cache}/voxdeck-gamescope)
#   --output FILE       Write the rebuilt payload to FILE
#   --jobs N            Parallel build jobs (default: nproc)
#   --allow-diff        Exit 0 if the build succeeds but the hash differs
#   -h, --help          Show this help
#
# Exit status: 0 on success (and on a byte-for-byte match); 1 on verification
# failure or hash mismatch; 2 on usage or missing-host-tool errors.

set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
HASH_FILE="$ROOT/tools/gamescope/payload-20261227.2-mali.sha256"
PATCH_DIR="$ROOT/tools/gamescope/patches"
PAYLOAD_REL="app/src/main/assets/gamescope-gamenative-20261227.2-mali.tzst"
PAYLOAD="$ROOT/$PAYLOAD_REL"

GS_REPO_URL="https://github.com/GameNative/gamescope.git"
GS_COMMIT="f604d2dd7237775de5193321f9806aa455bdcf3f"
# The shipped bin/gamescope embeds the version tag "205b52e+ (clang 18.0.4)" from
# meson's `git describe --always --tags --dirty=+`. 205b52e is a temporary local
# commit ("base 0001-0058") on top of GS_COMMIT with patches 0001-0058 applied;
# 0059 left that build tree dirty (the "+"). The script recreates that exact
# commit (same tree, author/committer and date; checked by hash), then applies
# 0059, so a clean checkout embeds the same version tag.
GS_BUILD_COMMIT="205b52e8046670804911821e4029e396e9c24bed"
STB_PIN="5736b15f7ea0ffb08dd38af21067c314d6a3aae9"
XW_REPO_URL="https://github.com/GameNative/xserver.git"
XW_COMMIT="982632c4ed47c551dcb9566116cb1c9114d9ab7e"
XW_RUNTIME_PREFIX="/data/user/0/app.gamenative/files/gamescope"
PINNED_XW_DRI_PATH="/tmp/termuxfs/aarch64/data/data/com.termux/files/usr/lib/dri"
BASE_PAYLOAD_NAME="gamescope-gamenative-20261223.1.tzst"
BASE_PAYLOAD_URL="https://downloads.gamenative.app/gamescope-gamenative-20261223.1.tzst"
BASE_PAYLOAD_MIRROR="https://pub-9fcd5294bd0d4b85a9d73615bf98f3b5.r2.dev/gamescope-gamenative-20261223.1.tzst"
BASE_PAYLOAD_SHA256="9095c2449b454353d8f87d65e156839d884088b3ff287aa9bb7d6481b06f54f4"

# Paths compiled into the original binary (dead fallback strings, but they are
# part of the bytes). They are remapped to these exact strings during the build
# so a rebuild on another host still produces the same hash.
PINNED_NDK_PATH="/workspace/homes/3630e8b769e487be2966880f/tools/sdk/ndk/27.3.13750724"
PINNED_TERMUX_PREFIX="/workspace/homes/3630e8b769e487be2966880f/termuxfs/aarch64/data/data/com.termux/files/usr"
PINNED_HWDATA_PNP_IDS="$PINNED_TERMUX_PREFIX/share/hwdata/pnp.ids"

REPACK_MTIME="@1798329600"

usage() {
    awk 'NR > 1 { if ($0 !~ /^#/) exit; sub(/^# ?/, ""); print }' "${BASH_SOURCE[0]}"
}

log() { printf '== %s\n' "$*"; }
die() { printf 'ERROR: %s\n' "$*" >&2; exit 1; }

VERIFY_ONLY=0
ALLOW_DIFF=0
WORK_ARG=""
CACHE_ARG=""
OUTPUT_ARG=""
JOBS="$(nproc 2>/dev/null || echo 4)"

while [[ $# -gt 0 ]]; do
    case "$1" in
        --verify-only) VERIFY_ONLY=1; shift ;;
        --allow-diff) ALLOW_DIFF=1; shift ;;
        --work) [[ $# -ge 2 ]] || { echo "missing value for --work" >&2; exit 2; }; WORK_ARG="$2"; shift 2 ;;
        --cache) [[ $# -ge 2 ]] || { echo "missing value for --cache" >&2; exit 2; }; CACHE_ARG="$2"; shift 2 ;;
        --output) [[ $# -ge 2 ]] || { echo "missing value for --output" >&2; exit 2; }; OUTPUT_ARG="$2"; shift 2 ;;
        --jobs) [[ $# -ge 2 ]] || { echo "missing value for --jobs" >&2; exit 2; }; JOBS="$2"; shift 2 ;;
        -h|--help) usage; exit 0 ;;
        *) echo "unknown argument: $1" >&2; exit 2 ;;
    esac
done

[[ -f "$HASH_FILE" ]] || die "hash list not found: $HASH_FILE"

need_cmd() {
    command -v "$1" >/dev/null 2>&1 || die "required host command not found: $1"
}

sha256_of() { sha256sum "$1" | awk '{print $1}'; }

hash_from_list() {
    local want="$1"
    awk -v want="$want" '
        length($0) >= 67 && substr($0, 1, 64) ~ /^[0-9a-f]+$/ && substr($0, 65, 2) == "  " {
            p = substr($0, 67)
            if (p == want) { print substr($0, 1, 64); exit }
        }' "$HASH_FILE"
}

verify_repo_hashes() {
    local checked=0 failed=0 line h sep p got
    while IFS= read -r line || [[ -n "$line" ]]; do
        [[ ${#line} -ge 67 ]] || continue
        h="${line:0:64}"
        sep="${line:64:2}"
        p="${line:66}"
        [[ "$h" =~ ^[0-9a-f]{64}$ && "$sep" == "  " ]] || continue
        case "$p" in
            app/*|tools/*) ;;
            *) continue ;;
        esac
        if [[ -f "$ROOT/$p" ]]; then
            got="$(sha256_of "$ROOT/$p")"
            if [[ "$got" != "$h" ]]; then
                printf 'HASH MISMATCH %s: got %s, expected %s\n' "$p" "$got" "$h" >&2
                failed=1
            fi
        else
            printf 'MISSING repo file: %s\n' "$p" >&2
            failed=1
        fi
        checked=$((checked + 1))
    done < "$HASH_FILE"
    printf 'Verified %d repository files (payload archive, patches 0001-0059, wlroots patches W1-W4, xserver patch X1)\n' "$checked"
    return "$failed"
}

verify_payload_hashes() {
    local dir="$1" checked=0 failed=0 line h sep p got f
    while IFS= read -r line || [[ -n "$line" ]]; do
        [[ ${#line} -ge 67 ]] || continue
        h="${line:0:64}"
        sep="${line:64:2}"
        p="${line:66}"
        [[ "$h" =~ ^[0-9a-f]{64}$ && "$sep" == "  " ]] || continue
        case "$p" in
            app/*|tools/*) continue ;;
        esac
        f="$dir/$p"
        if [[ -f "$f" && ! -L "$f" ]]; then
            got="$(sha256_of "$f")"
            if [[ "$got" != "$h" ]]; then
                printf 'HASH MISMATCH payload %s: built %s, expected %s\n' "$p" "$got" "$h" >&2
                failed=1
            fi
        else
            printf 'MISSING payload file: %s\n' "$p" >&2
            failed=1
        fi
        checked=$((checked + 1))
    done < "$HASH_FILE"
    printf 'Verified %d payload file hashes\n' "$checked"
    return "$failed"
}

verify_payload_symlinks() {
    local dir="$1" checked=0 failed=0 line rest rel target got
    while IFS= read -r line || [[ -n "$line" ]]; do
        case "$line" in
            '# symlink '*)
                rest="${line#\# symlink }"
                case "$rest" in
                    *' -> '*) ;;
                    *) continue ;;
                esac
                rel="${rest%% -> *}"
                target="${rest#* -> }"
                if [[ -L "$dir/$rel" ]]; then
                    got="$(readlink "$dir/$rel")"
                    if [[ "$got" != "$target" ]]; then
                        printf 'SYMLINK MISMATCH %s: got -> %s, expected -> %s\n' "$rel" "$got" "$target" >&2
                        failed=1
                    fi
                else
                    printf 'MISSING payload symlink: %s -> %s\n' "$rel" "$target" >&2
                    failed=1
                fi
                checked=$((checked + 1))
                ;;
        esac
    done < "$HASH_FILE"
    printf 'Verified %d payload symlinks\n' "$checked"
    return "$failed"
}

verify_no_extra_files() {
    local dir="$1" exp act extra
    exp="$(mktemp)"
    act="$(mktemp)"
    awk '
        length($0) >= 67 && substr($0, 1, 64) ~ /^[0-9a-f]+$/ && substr($0, 65, 2) == "  " {
            p = substr($0, 67)
            if (p !~ /^(app|tools)\//) print p
        }' "$HASH_FILE" | LC_ALL=C sort > "$exp"
    ( cd "$dir" && find . -type f ! -type l -printf '%P\n' | LC_ALL=C sort ) > "$act"
    extra="$(comm -13 "$exp" "$act")"
    rm -f "$exp" "$act"
    if [[ -n "$extra" ]]; then
        while IFS= read -r line; do
            [[ -n "$line" ]] && printf 'EXTRA payload file: %s\n' "$line" >&2
        done <<< "$extra"
        return 1
    fi
    return 0
}

# ---------------------------------------------------------------------------
# Verify-only mode: no downloads, no build.
# ---------------------------------------------------------------------------
if [[ "$VERIFY_ONLY" -eq 1 ]]; then
    need_cmd tar
    need_cmd zstd
    need_cmd sha256sum
    need_cmd mktemp
    need_cmd awk
    need_cmd comm
    need_cmd find

    failed=0
    verify_repo_hashes || failed=1
    tmp_verify="$(mktemp -d "${TMPDIR:-/tmp}/voxdeck-payload-verify.XXXXXX")"
    trap 'rm -rf "$tmp_verify"' EXIT
    tar --zstd -xf "$PAYLOAD" -C "$tmp_verify"
    verify_payload_hashes "$tmp_verify" || failed=1
    verify_payload_symlinks "$tmp_verify" || failed=1
    verify_no_extra_files "$tmp_verify" || failed=1
    if [[ "$failed" -eq 0 ]]; then
        echo "OK: payload archive, payload contents, and patch files match $HASH_FILE"
        exit 0
    fi
    echo "FAILED: one or more hashes do not match $HASH_FILE" >&2
    exit 1
fi

# ---------------------------------------------------------------------------
# Build mode.
# ---------------------------------------------------------------------------
for cmd in bash git python3 curl tar xz zstd unzip make gcc g++ pkg-config ar patch sha256sum find awk sort comm file strings; do
    need_cmd "$cmd"
done

[[ "$(uname -s)" == "Linux" ]] || die "this build recipe is for Linux x86_64 hosts"
[[ "$(uname -m)" == "x86_64" ]] || die "this build recipe uses amd64 host tools (run on x86_64 Linux)"

if [[ -n "$WORK_ARG" ]]; then
    WORK="$WORK_ARG"
    if [[ -e "$WORK" ]]; then
        [[ -d "$WORK" ]] || die "work path exists and is not a directory: $WORK"
        if [[ -n "$(find "$WORK" -mindepth 1 -maxdepth 1 -print -quit)" ]]; then
            die "work directory must be empty or absent: $WORK"
        fi
    else
        mkdir -p "$WORK"
    fi
else
    WORK="$(mktemp -d "${TMPDIR:-/tmp}/voxdeck-gs-rebuild.XXXXXX")"
fi
WORK="$(cd "$WORK" && pwd)"

if [[ -n "$CACHE_ARG" ]]; then
    CACHE_DIR="$CACHE_ARG"
else
    CACHE_DIR="${XDG_CACHE_HOME:-${HOME:-/tmp}/.cache}/voxdeck-gamescope"
fi
mkdir -p "$CACHE_DIR"
CACHE_DIR="$(cd "$CACHE_DIR" && pwd)"
trap 'printf "Work directory kept at %s\n" "$WORK"' EXIT

log "Verifying repository hashes"
verify_repo_hashes || die "repository files do not match $HASH_FILE"

EXPECTED_ARCHIVE_SHA="$(hash_from_list "$PAYLOAD_REL")"
EXPECTED_GS_SHA="$(hash_from_list "bin/gamescope")"
EXPECTED_XW_SHA="$(hash_from_list "bin/Xwayland")"
[[ -n "$EXPECTED_ARCHIVE_SHA" && -n "$EXPECTED_GS_SHA" && -n "$EXPECTED_XW_SHA" ]] || die "hash list is missing archive/bin/gamescope/bin/Xwayland entries"

# --- downloaded artifacts ---------------------------------------------------
ART_NAMES=(
    "android-ndk-r27d-linux.zip"
    "termuxfs-aarch64.tar"
    "wayland-1.26.0.tar.xz"
    "wayland-1.24.0.tar.xz"
    "meson-1.13.1-py3-none-any.whl"
    "ninja-linux.zip"
    "libexpat1-dev.deb"
    "glslang-tools.deb"
    "spirv-tools.deb"
    "m4.deb"
    "bison.deb"
    "flex.deb"
    "libfl2.deb"
    "wayland-protocols-1.49.tar.xz"
    "libXres-1.2.2.tar.gz"
    "libxkbfile-1.1.3.tar.gz"
    "xcb-util-wm-0.4.2.tar.gz"
    "libfontenc-1.1.9.tar.gz"
    "xtrans-1.6.0.tar.xz"
    "libXfont2-2.0.9.tar.gz"
    "libxcvt-0.1.3.tar.xz"
    "mesa-26.2.6.tar.xz"
    "luajit.deb"
    "hwdata.deb"
)
ART_URLS=(
    "https://dl.google.com/android/repository/android-ndk-r27d-linux.zip"
    "https://github.com/GameNative/termux-on-gha/releases/download/build-20260218/termuxfs-aarch64.tar"
    "https://gitlab.freedesktop.org/wayland/wayland/-/releases/1.26.0/downloads/wayland-1.26.0.tar.xz"
    "https://gitlab.freedesktop.org/wayland/wayland/-/releases/1.24.0/downloads/wayland-1.24.0.tar.xz"
    "https://files.pythonhosted.org/packages/03/61/c3c6dffe016ccdbb39811912124207cbc184720c37db79fc16536c738038/meson-1.13.1-py3-none-any.whl"
    "https://github.com/ninja-build/ninja/releases/download/v1.13.2/ninja-linux.zip"
    "http://archive.ubuntu.com/ubuntu/pool/main/e/expat/libexpat1-dev_2.6.1-2build1_amd64.deb"
    "http://archive.ubuntu.com/ubuntu/pool/universe/g/glslang/glslang-tools_14.0.0-2_amd64.deb"
    "http://archive.ubuntu.com/ubuntu/pool/universe/s/spirv-tools/spirv-tools_2023.6~rc1-2_amd64.deb"
    "http://archive.ubuntu.com/ubuntu/pool/main/m/m4/m4_1.4.19-4build1_amd64.deb"
    "http://archive.ubuntu.com/ubuntu/pool/main/b/bison/bison_3.8.2+dfsg-1build2_amd64.deb"
    "http://archive.ubuntu.com/ubuntu/pool/main/f/flex/flex_2.6.4-8.2build1_amd64.deb"
    "http://archive.ubuntu.com/ubuntu/pool/main/f/flex/libfl2_2.6.4-8.2build1_amd64.deb"
    "https://gitlab.freedesktop.org/wayland/wayland-protocols/-/releases/1.49/downloads/wayland-protocols-1.49.tar.xz"
    "https://xorg.freedesktop.org/releases/individual/lib/libXres-1.2.2.tar.gz"
    "https://xorg.freedesktop.org/releases/individual/lib/libxkbfile-1.1.3.tar.gz"
    "https://xcb.freedesktop.org/dist/xcb-util-wm-0.4.2.tar.gz"
    "https://xorg.freedesktop.org/releases/individual/lib/libfontenc-1.1.9.tar.gz"
    "https://xorg.freedesktop.org/releases/individual/lib/xtrans-1.6.0.tar.xz"
    "https://xorg.freedesktop.org/releases/individual/lib/libXfont2-2.0.9.tar.gz"
    "https://xorg.freedesktop.org/releases/individual/lib/libxcvt-0.1.3.tar.xz"
    "https://archive.mesa3d.org/mesa-26.2.6.tar.xz"
    "https://packages-cf.termux.dev/apt/termux-main/pool/main/l/luajit/luajit_1:2.1.1795877850+gb82d612_aarch64.deb"
    "https://packages-cf.termux.dev/apt/termux-main/pool/main/h/hwdata/hwdata_0.414_all.deb"
)
ART_SHAS=(
    "601246087a682d1944e1e16dd85bc6e49560fe8b6d61255be2829178c8ed15d9"
    "b088df560c9395d7c2cc797d208d8a727d1f06fc70e5ea34eef6118ef64a7e42"
    "64176eaa46e4969903e286f8e5ef8331affc17fdf03ac9b58381d2b23162b7a3"
    "82892487a01ad67b334eca83b54317a7c86a03a89cfadacfef5211f11a5d0536"
    "a00d772ab99f1388b360f9641563927261b27856f61d0f34e3efee791967acf7"
    "5749cbc4e668273514150a80e387a957f933c6ed3f5f11e03fb30955e2bbead6"
    "2a0596d085e0e49688de2279430a27b719ef50ed01e74f896e84d110463197ad"
    "a00f6fa96097a804ccfed5085aed1f51e48e26b488cde4a245fd8b95a25d74a2"
    "cf3ec3659e7e823b6cd90436307f98a9414ef72736b922d7c3ba7edf55b8bff2"
    "30ea715845a1863abd55d11e47ab91513130bf347852d4cdeae69e9d98fa795c"
    "18f487c400da3e968a44ecb3783a443641bcd14e2b080ed9ed1167f4aa2c1612"
    "c5604f55827b50e3f568b4731b7799f86b147454c867be02bc141d9d8ce561ff"
    "098db71e672ded6e8194eec7132a2ca31dee49022848c7b0f77ce912d99cb445"
    "ec4c8f74942d6dff7ace8b4ce4764f0ef9ff618a935d974ea77edee2ad240b14"
    "8abce597ced4a7ab89032aee91f6f784d9960adc772b2b59f17e515cd4127950"
    "c4c2687729d1f920f165ebb96557a1ead2ef655809ab5eaa66a1ad36dc31050d"
    "dcecaaa535802fd57c84cceeff50c64efe7f2326bf752e16d2b77945649c8cd7"
    "941630531501bb6f7cf9fecadbb8da66f0cfe1d55d840808f7a3d3e2fdb89b2b"
    "faafea166bf2451a173d9d593352940ec6404145c5d1da5c213423ce4d359e92"
    "8564b4df365bc5a6cb0c15900dc688f6e8f47b00a8571c6708c916dfb85066ba"
    "a929998a8767de7dfa36d6da4751cdbeef34ed630714f2f4a767b351f2442e01"
    "b9436b3e1a8be76fbd4823dc884f90596ab7c6ac5e1867a305e66ffccfb31a92"
    "7861fb9cdbb32d18bfbe6f37b407bd2f49f8a0b2f1ed54364367a9a67a7f2897"
    "3155de0a2cbadebbd7a0c71ccb083b71f423e08547b668868095968073b09bf0"
)

fetch() {
    local name="$1" url="$2" sha="$3" dest tmp got
    dest="$CACHE_DIR/$name"
    if [[ -f "$dest" ]]; then
        got="$(sha256_of "$dest")"
        if [[ "$got" == "$sha" ]]; then
            return 0
        fi
        printf 'ERROR: cached %s has sha256 %s, expected %s\n' "$dest" "$got" "$sha" >&2
        return 1
    fi
    printf 'Downloading %s\n' "$name"
    tmp="$dest.part"
    if ! curl -fsSL --retry 5 --retry-delay 2 --connect-timeout 20 -o "$tmp" "$url"; then
        rm -f "$tmp"
        printf 'ERROR: download failed: %s\n' "$url" >&2
        return 1
    fi
    got="$(sha256_of "$tmp")"
    if [[ "$got" != "$sha" ]]; then
        rm -f "$tmp"
        printf 'ERROR: %s has sha256 %s, expected %s\n' "$url" "$got" "$sha" >&2
        return 1
    fi
    mv "$tmp" "$dest"
}

log "Fetching and verifying pinned archives in $CACHE_DIR"
for i in "${!ART_NAMES[@]}"; do
    fetch "${ART_NAMES[$i]}" "${ART_URLS[$i]}" "${ART_SHAS[$i]}" || die "could not fetch/verify ${ART_NAMES[$i]}"
done
if ! fetch "$BASE_PAYLOAD_NAME" "$BASE_PAYLOAD_URL" "$BASE_PAYLOAD_SHA256"; then
    log "Primary base payload URL failed; trying mirror"
    fetch "$BASE_PAYLOAD_NAME" "$BASE_PAYLOAD_MIRROR" "$BASE_PAYLOAD_SHA256" || die "could not fetch/verify $BASE_PAYLOAD_NAME"
fi
log "All pinned archives verified"

# --- host tools -------------------------------------------------------------
SRC_DIR="$WORK/src"
HOSTDEPS="$WORK/hostdeps"
HOSTTOOLS="$WORK/hosttools"
HOST_BIN="$WORK/host-bin"
NDK_ROOT_DIR="$WORK/ndk"
NDK_DIR="$NDK_ROOT_DIR/android-ndk-r27d"
TERMUX_ROOT="$WORK/termuxfs/aarch64"
TERMUX_PREFIX="$TERMUX_ROOT/data/data/com.termux/files/usr"
GS_SRC="$WORK/gamescope"
XW_SRC="$WORK/xserver"
mkdir -p "$SRC_DIR" "$HOSTDEPS" "$HOSTTOOLS" "$HOST_BIN" "$NDK_ROOT_DIR" "$WORK/out"

extract_deb() {
    local deb="$1" dest="$2" member
    member="$(ar t "$deb" | grep '^data\.tar' | head -n 1)"
    [[ -n "$member" ]] || die "no data.tar member in $deb"
    case "$member" in
        *.xz) ar p "$deb" "$member" | tar -xJ -C "$dest" ;;
        *.zst) ar p "$deb" "$member" | tar --zstd -x -C "$dest" ;;
        *.gz) ar p "$deb" "$member" | tar -xz -C "$dest" ;;
        *) die "unsupported deb compression member: $member" ;;
    esac
}

log "Extracting host tools from pinned Ubuntu 24.04 debs"
for deb in libexpat1-dev.deb glslang-tools.deb spirv-tools.deb m4.deb bison.deb flex.deb libfl2.deb; do
    extract_deb "$CACHE_DIR/$deb" "$HOSTDEPS"
done
[[ -x "$HOSTDEPS/usr/bin/glslangValidator" ]] || die "glslangValidator missing after deb extraction"
[[ -f "$HOSTDEPS/usr/include/expat.h" ]] || die "expat.h missing after deb extraction"

# Fix the extracted expat.pc to point at the extracted prefix (the deb has prefix=/usr).
mkdir -p "$HOSTDEPS/usr/lib/x86_64-linux-gnu/pkgconfig"
cat > "$HOSTDEPS/usr/lib/x86_64-linux-gnu/pkgconfig/expat.pc" <<EOF
prefix=$HOSTDEPS/usr
exec_prefix=\${prefix}
libdir=\${prefix}/lib/x86_64-linux-gnu
includedir=\${prefix}/include

Name: expat
Version: 2.6.1
Description: expat XML parser
URL: https://libexpat.github.io/
Libs: -L\${libdir} -lexpat
Libs.private: -lm
Cflags: -I\${includedir}
Cflags.private: -DXML_STATIC
EOF

log "Preparing meson 1.13.1 and ninja 1.13.2"
unzip -q -o "$CACHE_DIR/meson-1.13.1-py3-none-any.whl" -d "$WORK/meson"
cat > "$HOST_BIN/meson" <<EOF
#!/usr/bin/env bash
exec env PYTHONPATH="$WORK/meson" python3 -m mesonbuild.mesonmain "\$@"
EOF
chmod +x "$HOST_BIN/meson"
unzip -q -o "$CACHE_DIR/ninja-linux.zip" -d "$HOST_BIN"
chmod +x "$HOST_BIN/ninja"
[[ "$("$HOST_BIN/meson" --version)" == "1.13.1" ]] || die "meson version is not 1.13.1"
[[ "$("$HOST_BIN/ninja" --version)" == "1.13.2" ]] || die "ninja version is not 1.13.2"

export PATH="$HOST_BIN:$HOSTDEPS/usr/bin:$HOSTTOOLS/bin:$PATH"
export LD_LIBRARY_PATH="$HOSTDEPS/usr/lib/x86_64-linux-gnu${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}"
export PKG_CONFIG_PATH="$HOSTTOOLS/lib/x86_64-linux-gnu/pkgconfig:$HOSTDEPS/usr/lib/x86_64-linux-gnu/pkgconfig"

log "Building host wayland-scanner 1.26.0"
tar -xf "$CACHE_DIR/wayland-1.26.0.tar.xz" -C "$SRC_DIR"
(
    cd "$SRC_DIR/wayland-1.26.0"
    "$HOST_BIN/meson" setup "$WORK/wayland-build" \
        --prefix="$HOSTTOOLS" \
        --libdir=lib/x86_64-linux-gnu \
        -Dlibraries=false -Dscanner=true -Dtests=false \
        -Ddocumentation=false -Ddtd_validation=false > "$WORK/wayland-setup.log" 2>&1
    "$HOST_BIN/ninja" -C "$WORK/wayland-build" install > "$WORK/wayland-install.log" 2>&1
)
[[ -x "$HOSTTOOLS/bin/wayland-scanner" ]] || die "host wayland-scanner missing"
[[ -f "$HOSTTOOLS/lib/x86_64-linux-gnu/pkgconfig/wayland-scanner.pc" ]] || die "wayland-scanner.pc missing"

log "Building host wayland-scanner 1.24.0 for Xwayland"
tar -xf "$CACHE_DIR/wayland-1.24.0.tar.xz" -C "$SRC_DIR"
(
    cd "$SRC_DIR/wayland-1.24.0"
    "$HOST_BIN/meson" setup "$WORK/wayland-1.24-build" \
        --prefix="$WORK/xwayland-host" \
        --libdir=lib/x86_64-linux-gnu \
        -Dlibraries=false -Dscanner=true -Dtests=false \
        -Ddocumentation=false -Ddtd_validation=false > "$WORK/wayland-1.24-setup.log" 2>&1
    "$HOST_BIN/ninja" -C "$WORK/wayland-1.24-build" install > "$WORK/wayland-1.24-install.log" 2>&1
)
XW_HOST="$WORK/xwayland-host"
XW_HOST_PC="$XW_HOST/lib/x86_64-linux-gnu/pkgconfig"
[[ -x "$XW_HOST/bin/wayland-scanner" ]] || die "host wayland-scanner 1.24.0 missing"
[[ "$("$XW_HOST/bin/wayland-scanner" --version 2>&1)" == "wayland-scanner 1.24.0" ]] || die "Xwayland host wayland-scanner is not 1.24.0"
[[ -f "$XW_HOST_PC/wayland-scanner.pc" ]] || die "Xwayland wayland-scanner.pc missing"

mkdir -p "$HOSTTOOLS/lib/x86_64-linux-gnu/pkgconfig"
cat > "$HOSTTOOLS/lib/x86_64-linux-gnu/pkgconfig/xwayland.pc" <<'EOF'
prefix=/usr
bindir=${prefix}/bin

Name: xwayland
Description: Xwayland
Version: 24.1.15
xwayland=${bindir}/Xwayland
have_listenfd=false
have_no_touch_pointer_emulation=false
have_force_xrandr_emulation=false
have_terminate_delay=false
EOF
cat > "$HOSTTOOLS/lib/x86_64-linux-gnu/pkgconfig/hwdata.pc" <<EOF
prefix=$TERMUX_PREFIX
datadir=$TERMUX_PREFIX/share
pkgdatadir=$TERMUX_PREFIX/share/hwdata

Name: hwdata
Description: Hardware identification and configuration data
Version: 0.414
EOF
cat > "$WORK/native.ini" <<EOF
[built-in options]
pkg_config_path = ['$HOSTTOOLS/lib/x86_64-linux-gnu/pkgconfig', '$HOSTDEPS/usr/lib/x86_64-linux-gnu/pkgconfig']
EOF

log "Extracting Android NDK r27d"
if [[ ! -x "$NDK_DIR/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android28-clang" ]]; then
    unzip -q "$CACHE_DIR/android-ndk-r27d-linux.zip" -d "$NDK_ROOT_DIR"
fi
[[ -x "$NDK_DIR/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android28-clang" ]] || die "NDK toolchain not found under $NDK_DIR"
NDK_BIN="$NDK_DIR/toolchains/llvm/prebuilt/linux-x86_64/bin"

# --- gamescope source -------------------------------------------------------
log "Cloning GameNative/gamescope $GS_COMMIT"
GIT_TERMINAL_PROMPT=0 git init -q "$GS_SRC"
GIT_TERMINAL_PROMPT=0 git -C "$GS_SRC" remote add origin "$GS_REPO_URL"
GIT_TERMINAL_PROMPT=0 git -C "$GS_SRC" fetch -q --depth 1 origin "$GS_COMMIT"
GIT_TERMINAL_PROMPT=0 git -C "$GS_SRC" -c advice.detachedHead=false checkout -q --detach FETCH_HEAD
[[ "$(git -C "$GS_SRC" rev-parse HEAD)" == "$GS_COMMIT" ]] || die "gamescope checkout is not $GS_COMMIT"

log "Fetching gamescope submodules (recursive)"
if ! GIT_TERMINAL_PROMPT=0 git -C "$GS_SRC" -c advice.detachedHead=false submodule update --init --recursive --depth 1 > "$WORK/submodules.log" 2>&1; then
    log "Shallow submodule fetch failed; retrying without --depth 1"
    GIT_TERMINAL_PROMPT=0 git -C "$GS_SRC" -c advice.detachedHead=false submodule update --init --recursive >> "$WORK/submodules.log" 2>&1 || {
        tail -40 "$WORK/submodules.log" >&2
        die "could not fetch gamescope submodules"
    }
fi

declare -A SUBMODULE_PINS=(
    ["src/reshade"]="696b14cd6006ae9ca174e6164450619ace043283"
    ["src/reshade/deps/d3d12"]="de28d93dfa9ebf3e473127c1c657e1920a5345ee"
    ["src/reshade/deps/fpng"]="6926f5a0a78f22d42b074a0ab8032e07736babd4"
    ["src/reshade/deps/gl3w"]="3a33275633ce4be433332dc776e6a5b3bdea6506"
    ["src/reshade/deps/imgui"]="c6aa051629753f0ef0d26bf775a8b6a92aa213b2"
    ["src/reshade/deps/minhook"]="8fda4f5481fed5797dc2651cd91e238e9b3928c6"
    ["src/reshade/deps/openxr"]="dc1e23937fe45eabcce80f6588cf47449edb29d1"
    ["src/reshade/deps/spirv"]="c0df742ec0b8178ad58c68cff3437ad4b6a06e26"
    ["src/reshade/deps/stb"]="ae721c50eaf761660b4f90cc590453cdb0c2acd0"
    ["src/reshade/deps/utfcpp"]="6be08bbea14ffa0a5c594257fb6285a054395cd7"
    ["src/reshade/deps/utfcpp/extern/ftest"]="c4ad4af0946b73ce1a40cbc72205d15d196c7e06"
    ["src/reshade/deps/vma"]="a6bfc237255a6bac1513f7c1ebde6d8aed6b5191"
    ["src/reshade/deps/vulkan"]="7b3466a1f47a9251ac1113efbe022ff016e2f95b"
    ["subprojects/libdisplay-info"]="c67a3e9bedb05ab61c7443704a1a107e76254595"
    ["subprojects/libliftoff"]="8b08dc1c14fd019cc90ddabe34ad16596b0691f4"
    ["subprojects/openvr"]="ff87f683f41fe26cc9353dd9d9d7028357fd8e1a"
    ["subprojects/vkroots"]="5106d8a0df95de66cc58dc1ea37e69c99afc9540"
    ["subprojects/wlroots"]="d783533489e1f75d6886c2ab5c5960090ef268f8"
    ["third_party/glm"]="0af55ccecd98d4e5a8d1fad7de25ba429d60e863"
    ["thirdparty/SPIRV-Headers"]="d790ced752b5bfc06b6988baadef6eb2d16bdf96"
)
sub_count=0
for sub in "${!SUBMODULE_PINS[@]}"; do
    expected="${SUBMODULE_PINS[$sub]}"
    got="$(git -C "$GS_SRC/$sub" rev-parse HEAD 2>/dev/null || true)"
    [[ "$got" == "$expected" ]] || die "submodule $sub is $got, expected $expected"
    sub_count=$((sub_count + 1))
done
log "Verified $sub_count submodule pins"

# --- termux prefix ----------------------------------------------------------
log "Extracting Termux userland archive"
mkdir -p "$TERMUX_ROOT" "$WORK/termux-work/src" "$WORK/mesa-tarball"
tar -xf "$CACHE_DIR/termuxfs-aarch64.tar" -C "$TERMUX_ROOT"
cp "$CACHE_DIR/mesa-26.2.6.tar.xz" "$WORK/mesa-tarball/mesa-26.2.6.tar.xz"
for f in wayland-protocols-1.49.tar.xz libXres-1.2.2.tar.gz libxkbfile-1.1.3.tar.gz \
         xcb-util-wm-0.4.2.tar.gz libfontenc-1.1.9.tar.gz xtrans-1.6.0.tar.xz \
         libXfont2-2.0.9.tar.gz libxcvt-0.1.3.tar.xz; do
    cp "$CACHE_DIR/$f" "$WORK/termux-work/src/$f"
done
cp "$CACHE_DIR/luajit.deb" "$WORK/termux-work/src/luajit.deb"
cp "$CACHE_DIR/hwdata.deb" "$WORK/termux-work/src/hwdata.deb"
printf 'Package: luajit\nFilename: pool/main/l/luajit/luajit_1:2.1.1795877850+gb82d612_aarch64.deb\n\nPackage: hwdata\nFilename: pool/main/h/hwdata/hwdata_0.414_all.deb\n' \
    | gzip -n > "$WORK/termux-work/src/termux-Packages.gz"

log "Running upstream android/ci/termux-prefix.sh (log: $WORK/termux-prefix.log)"
if ! ANDROID_NDK_ROOT="$NDK_DIR" ANDROID_NDK_HOME="$NDK_DIR" \
     GN_MESA_TARBALL_DIR="$WORK/mesa-tarball" \
     bash "$GS_SRC/android/ci/termux-prefix.sh" \
        --root "$TERMUX_ROOT" --work "$WORK/termux-work" \
        --tar "$CACHE_DIR/termuxfs-aarch64.tar" > "$WORK/termux-prefix.log" 2>&1; then
    tail -80 "$WORK/termux-prefix.log" >&2
    die "termux-prefix.sh failed"
fi
[[ -f "$TERMUX_PREFIX/share/hwdata/pnp.ids" ]] || die "hwdata pnp.ids missing from termux prefix"
[[ -f "$TERMUX_PREFIX/lib/pkgconfig/luajit.pc" ]] || die "luajit.pc missing from termux prefix"

# --- patch train ------------------------------------------------------------
mapfile -t GS_PATCHES < <(find "$PATCH_DIR" -maxdepth 1 -type f -name '00[0-5][0-9]-*.patch' | LC_ALL=C sort)
[[ "${#GS_PATCHES[@]}" -eq 38 ]] || die "expected 38 patch files in $PATCH_DIR (0001..0059), found ${#GS_PATCHES[@]}"
mapfile -t WLR_PATCHES < <(find "$PATCH_DIR/wlroots" -maxdepth 1 -type f -name '*.patch' | LC_ALL=C sort)
[[ "${#WLR_PATCHES[@]}" -eq 4 ]] || die "expected 4 wlroots patch files, found ${#WLR_PATCHES[@]}"
mapfile -t XW_PATCHES < <(find "$PATCH_DIR/xserver" -maxdepth 1 -type f -name '*.patch' | LC_ALL=C sort)
[[ "${#XW_PATCHES[@]}" -eq 1 ]] || die "expected 1 xserver patch file, found ${#XW_PATCHES[@]}"

apply_patch_once() {
    local tree="$1" patch="$2" label
    label="$(basename "$patch")"
    if git -C "$tree" apply --check "$patch" 2>/dev/null; then
        git -C "$tree" apply "$patch"
        printf 'applied %s\n' "$label"
    elif git -C "$tree" apply -R --check "$patch" 2>/dev/null; then
        printf 'already applied: %s\n' "$label"
    else
        die "patch does not apply: $patch"
    fi
}

PATCH_0059=""
GS_PRE_PATCHES=()
for p in "${GS_PATCHES[@]}"; do
    if [[ "$(basename "$p")" == 0059-* ]]; then
        [[ -z "$PATCH_0059" ]] || die "multiple 0059 patches in $PATCH_DIR"
        PATCH_0059="$p"
    else
        GS_PRE_PATCHES+=("$p")
    fi
done
[[ -n "$PATCH_0059" ]] || die "0059 patch not found in $PATCH_DIR"
[[ "${#GS_PRE_PATCHES[@]}" -eq 37 ]] || die "expected 37 patches before 0059, found ${#GS_PRE_PATCHES[@]}"

log "Applying patch train 0001-0058 (${#GS_PRE_PATCHES[@]} files)"
for p in "${GS_PRE_PATCHES[@]}"; do
    apply_patch_once "$GS_SRC" "$p"
done
log "Applying wlroots patches W1-W4 (${#WLR_PATCHES[@]} files)"
for p in "${WLR_PATCHES[@]}"; do
    apply_patch_once "$GS_SRC/subprojects/wlroots" "$p"
done

log "Recreating pinned temporary build commit 205b52e (base 0001-0058)"
git -C "$GS_SRC" add -A -- src
git -C "$GS_SRC" add -u
GIT_AUTHOR_NAME=tmp GIT_AUTHOR_EMAIL=tmp@example.com \
GIT_AUTHOR_DATE="2026-12-27T18:53:32+00:00" \
GIT_COMMITTER_NAME=tmp GIT_COMMITTER_EMAIL=tmp@example.com \
GIT_COMMITTER_DATE="2026-12-27T18:53:32+00:00" \
    git -C "$GS_SRC" -c commit.gpgsign=false commit -q -m "base 0001-0058"
got_build_commit="$(git -C "$GS_SRC" rev-parse HEAD)"
[[ "$got_build_commit" == "$GS_BUILD_COMMIT" ]] || die "recreated build commit is $got_build_commit, expected $GS_BUILD_COMMIT (source tree differs from the pinned 0001-0058 tree)"
log "Verified recreated commit $got_build_commit (tree matches the original temporary commit)"
log "Applying patch 0059 (leaves the tree dirty so git describe emits 205b52e+)"
apply_patch_once "$GS_SRC" "$PATCH_0059"

# --- wlroots enum headers ---------------------------------------------------
log "Generating wlroots protocol enum headers with host wayland-scanner 1.26.0"
WLR_ENUM_DIR="$GS_SRC/subprojects/wlroots/include/wayland-protocols"
WP_XML_DIR="$TERMUX_PREFIX/share/wayland-protocols"
mkdir -p "$WLR_ENUM_DIR"
while IFS=: read -r xml name; do
    [[ -f "$WP_XML_DIR/$xml" ]] || die "missing wayland protocol XML: $WP_XML_DIR/$xml"
    "$HOSTTOOLS/bin/wayland-scanner" enum-header "$WP_XML_DIR/$xml" "$WLR_ENUM_DIR/$name-enum.h"
done <<'EOF'
stable/tablet/tablet-v2.xml:tablet-v2
stable/xdg-shell/xdg-shell.xml:xdg-shell
staging/color-management/color-management-v1.xml:color-management-v1
staging/color-representation/color-representation-v1.xml:color-representation-v1
staging/content-type/content-type-v1.xml:content-type-v1
staging/cursor-shape/cursor-shape-v1.xml:cursor-shape-v1
staging/ext-image-copy-capture/ext-image-copy-capture-v1.xml:ext-image-copy-capture-v1
staging/ext-workspace/ext-workspace-v1.xml:ext-workspace-v1
staging/tearing-control/tearing-control-v1.xml:tearing-control-v1
unstable/pointer-constraints/pointer-constraints-unstable-v1.xml:pointer-constraints-unstable-v1
EOF

# --- cross file, meson setup, build ----------------------------------------
log "Generating cross file"
CROSS_OUT="$GS_SRC/android/cross/aarch64-linux-android.txt"
sed -e "s|@NDK_BIN@|$NDK_BIN|g" -e "s|@TERMUXFS@|$TERMUX_PREFIX|g" \
    "$GS_SRC/android/cross/aarch64-linux-android.txt.in" > "$CROSS_OUT"
python3 - "$CROSS_OUT" "$NDK_DIR" "$PINNED_NDK_PATH" "$TERMUX_PREFIX" "$PINNED_TERMUX_PREFIX" \
        "$HOSTTOOLS/bin/wayland-scanner" "$HOSTDEPS/usr/bin/glslangValidator" <<'PY'
import sys
path, ndk, pinned_ndk, termux, pinned_termux, scanner, glslang = sys.argv[1:8]
s = open(path, encoding="utf-8").read()

def esc(v):
    return v.replace("\\", "\\\\").replace("'", "\\'")

extra = ("'-fmacro-prefix-map=%s=%s', '-fmacro-prefix-map=%s=%s', "
         % (esc(ndk), esc(pinned_ndk), esc(termux), esc(pinned_termux)))
s = s.replace("c_args   = [", "c_args   = [" + extra, 1)
s = s.replace("cpp_args = [", "cpp_args = [" + extra, 1)
s = s.replace("'/usr/bin/wayland-scanner'", "'%s'" % esc(scanner))
s = s.replace("'/usr/bin/glslangValidator'", "'%s'" % esc(glslang))
open(path, "w", encoding="utf-8").write(s)
if "@NDK_BIN@" in s or "@TERMUXFS@" in s:
    sys.exit("placeholders remain in cross file")
if "-fmacro-prefix-map=" not in s:
    sys.exit("macro prefix maps were not added to cross file")
PY

log "Configuring gamescope (meson setup, log: $WORK/meson-setup.log)"
BUILD_DIR="$GS_SRC/build-android"
if ! (
    cd "$GS_SRC"
    env -u PKG_CONFIG_LIBDIR "$HOST_BIN/meson" setup build-android \
        --cross-file android/cross/aarch64-linux-android.txt \
        --native-file "$WORK/native.ini" \
        --buildtype=release \
        -Ddrm_backend=enabled \
        -Dsdl2_backend=disabled \
        -Denable_openvr_support=false \
        -Denable_gamescope_wsi_layer=false \
        -Denable_tests=false \
        -Denable_zenity=false \
        -Dpipewire=disabled \
        -Dinput_emulation=disabled \
        -Davif_screenshots=disabled \
        -Drt_cap=disabled \
        -Dwlroots:backends= \
        -Dwlroots:session=disabled > "$WORK/meson-setup.log" 2>&1
); then
    tail -80 "$WORK/meson-setup.log" >&2
    die "meson setup failed"
fi

VERSION_HEADER="$BUILD_DIR/src/GamescopeVersion.h"
grep -Fq 'k_szGamescopeVersion[] = "205b52e+ (clang 18.0.4)"' "$VERSION_HEADER" \
    || die "unexpected version tag in $VERSION_HEADER (expected 205b52e+ (clang 18.0.4))"
log "Verified meson version tag: 205b52e+ (clang 18.0.4)"

got_stb="$(git -C "$GS_SRC/subprojects/stb" rev-parse HEAD 2>/dev/null || true)"
[[ "$got_stb" == "$STB_PIN" ]] || die "stb wrap is $got_stb, expected $STB_PIN"
log "Verified stb wrap pin $STB_PIN"

python3 - "$BUILD_DIR/build.ninja" "$TERMUX_PREFIX/share/hwdata/pnp.ids" "$PINNED_HWDATA_PNP_IDS" <<'PY'
import sys
path, old, new = sys.argv[1:4]
s = open(path, encoding="utf-8").read()
empty_rpath = s.count(" -Wl,-rpath, ")
s = s.replace(" -Wl,-rpath, ", " ")
hw = s.count(old) if old else 0
if old:
    s = s.replace(old, new)
open(path, "w", encoding="utf-8").write(s)
print("build.ninja: removed %d empty rpath argument(s), rewrote %d hwdata pnp.ids path(s)" % (empty_rpath, hw))
if old and old != new and hw == 0:
    print("WARNING: hwdata pnp.ids path was not found in build.ninja", file=sys.stderr)
PY
if grep -q -- "-fmacro-prefix-map=" "$BUILD_DIR/build.ninja"; then
    echo "build.ninja: compile-time build path remapping is active"
else
    echo "WARNING: no -fmacro-prefix-map flags found in build.ninja" >&2
fi

log "Building gamescope (ninja src/gamescope src/gamescopereaper, log: $WORK/build.log)"
if ! env -u PKG_CONFIG_LIBDIR "$HOST_BIN/ninja" -C "$BUILD_DIR" -j "$JOBS" \
        src/gamescope src/gamescopereaper > "$WORK/build.log" 2>&1; then
    tail -80 "$WORK/build.log" >&2
    die "ninja build failed"
fi

BUILT_GS="$BUILD_DIR/src/gamescope"
[[ -x "$BUILT_GS" ]] || die "built gamescope binary not found: $BUILT_GS"
BUILT_GS_SHA="$(sha256_of "$BUILT_GS")"
log "Built bin/gamescope sha256: $BUILT_GS_SHA"
log "Shipped bin/gamescope sha256: $EXPECTED_GS_SHA"

# --- Xwayland (GameNative/xserver + patch X1) ------------------------------
log "Cloning GameNative/xserver $XW_COMMIT"
GIT_TERMINAL_PROMPT=0 git init -q "$XW_SRC"
GIT_TERMINAL_PROMPT=0 git -C "$XW_SRC" remote add origin "$XW_REPO_URL"
GIT_TERMINAL_PROMPT=0 git -C "$XW_SRC" fetch -q --depth 1 origin "$XW_COMMIT"
GIT_TERMINAL_PROMPT=0 git -C "$XW_SRC" -c advice.detachedHead=false checkout -q --detach FETCH_HEAD
[[ "$(git -C "$XW_SRC" rev-parse HEAD)" == "$XW_COMMIT" ]] || die "xserver checkout is not $XW_COMMIT"

log "Applying xserver patch X1 (${#XW_PATCHES[@]} file)"
apply_patch_once "$XW_SRC" "${XW_PATCHES[0]}"

log "Preparing Xwayland deps overlay (xtrans 1.6.0, gbm.h)"
XW_OVERLAY="$XW_SRC/android/deps/prefix"
XW_XTRANS_TMP="$WORK/xserver-xtrans"
rm -rf "$XW_OVERLAY" "$XW_XTRANS_TMP"
mkdir -p "$XW_OVERLAY/include/X11/Xtrans" "$XW_OVERLAY/include" "$XW_OVERLAY/lib/pkgconfig" "$XW_XTRANS_TMP"
tar -xf "$CACHE_DIR/xtrans-1.6.0.tar.xz" -C "$XW_XTRANS_TMP" --strip-components=1
cp "$XW_XTRANS_TMP"/*.h "$XW_XTRANS_TMP"/*.c "$XW_OVERLAY/include/X11/Xtrans/"
sed -e "s|@prefix@|$XW_OVERLAY|" -e 's|@exec_prefix@|${prefix}|' \
    -e 's|@libdir@|${exec_prefix}/lib|' -e 's|@includedir@|${prefix}/include|' \
    -e 's|@PACKAGE_VERSION@|1.6.0|' -e 's|@fchown_define@||' -e 's|@sticky_bit_define@||' \
    "$XW_XTRANS_TMP/xtrans.pc.in" > "$XW_OVERLAY/lib/pkgconfig/xtrans.pc"
for p in "$XW_SRC"/android/patches-xtrans/*.patch; do
    if ! patch -d "$XW_OVERLAY/include/X11/Xtrans" -p0 -f -i "$p" > "$WORK/xserver-xtrans-patch.log" 2>&1; then
        cat "$WORK/xserver-xtrans-patch.log" >&2
        die "xtrans patch failed: $p"
    fi
done
find "$XW_OVERLAY" -name '*.orig' -delete
cp "$XW_SRC/android/deps/gbm.h" "$XW_OVERLAY/include/gbm.h"

log "Generating xserver cross file"
XW_CROSS="$XW_SRC/android/cross/aarch64-linux-android.txt"
sed -e "s|@NDK_BIN@|$NDK_BIN|g" -e "s|@DEPS@|$TERMUX_PREFIX|g" -e "s|@REPO_DIR@|$XW_SRC|g" \
    "$XW_SRC/android/cross/aarch64-linux-android.txt.in" > "$XW_CROSS"
if grep -q '@NDK_BIN@\|@DEPS@\|@REPO_DIR@' "$XW_CROSS"; then
    die "placeholders remain in xserver cross file"
fi

log "Configuring Xwayland (meson setup, log: $WORK/xwayland-meson-setup.log)"
XW_BUILD="$XW_SRC/build-android"
if ! (
    cd "$XW_SRC"
    env PKG_CONFIG_LIBDIR="$XW_HOST_PC:$HOSTDEPS/usr/lib/x86_64-linux-gnu/pkgconfig" \
        PKG_CONFIG_PATH="$XW_HOST_PC:$HOSTDEPS/usr/lib/x86_64-linux-gnu/pkgconfig" \
        "$HOST_BIN/meson" setup "$XW_BUILD" "$XW_SRC" \
        --cross-file "$XW_CROSS" \
        -Dprefix="$XW_RUNTIME_PREFIX" \
        -Dxvfb=false \
        -Dglamor=true -Dglx=true -Ddri3=true -Ddrm=true \
        -Dlisten_tcp=false \
        -Dlibdecor=false \
        -Dmitshm=true \
        -Dxdmcp=false -Dxdm-auth-1=false -Dsecure-rpc=false -Dlibunwind=false \
        -Dxinerama=false -Dxv=false -Dxres=true \
        -Dxace=false -Dxcsecurity=false \
        -Dxf86bigfont=false -Dscreensaver=false \
        -Dipv6=true \
        -Dsha1=libcrypto \
        -Dxkb_dir="$XW_RUNTIME_PREFIX/share/X11/xkb" \
        -Dxkb_bin_dir="$XW_RUNTIME_PREFIX/bin" \
        -Dxkb_output_dir="$XW_RUNTIME_PREFIX/tmp/xkb" \
        -Ddefault_font_path="$XW_RUNTIME_PREFIX/share/fonts" \
        > "$WORK/xwayland-meson-setup.log" 2>&1
); then
    tail -80 "$WORK/xwayland-meson-setup.log" >&2
    die "Xwayland meson setup failed"
fi

python3 - "$XW_BUILD/build.ninja" "$XW_BUILD/include/dix-config.h" \
        "$TERMUX_PREFIX/lib/dri" "$PINNED_XW_DRI_PATH" <<'PY'
import sys
ninja_path, config_path, old_dri, new_dri = sys.argv[1:5]
s = open(ninja_path, encoding="utf-8").read()
empty_rpath = s.count(" -Wl,-rpath, ")
s = s.replace(" -Wl,-rpath, ", " ")
open(ninja_path, "w", encoding="utf-8").write(s)
c = open(config_path, encoding="utf-8").read()
dri_count = c.count(old_dri) if old_dri else 0
if old_dri:
    c = c.replace(old_dri, new_dri)
open(config_path, "w", encoding="utf-8").write(c)
print("xserver build.ninja: removed %d empty rpath argument(s)" % empty_rpath)
print("xserver dix-config.h: rewrote %d DRI_DRIVER_PATH prefix occurrence(s) to %s" % (dri_count, new_dri))
if old_dri and old_dri != new_dri and dri_count == 0:
    sys.exit("DRI_DRIVER_PATH prefix not found in dix-config.h")
if empty_rpath == 0:
    sys.exit("no empty -Wl,-rpath, argument found in build.ninja")
PY

log "Building Xwayland (ninja, log: $WORK/xwayland-build.log)"
if ! env -u PKG_CONFIG_LIBDIR -u PKG_CONFIG_PATH "$HOST_BIN/ninja" -C "$XW_BUILD" -j "$JOBS" \
        > "$WORK/xwayland-build.log" 2>&1; then
    tail -80 "$WORK/xwayland-build.log" >&2
    die "Xwayland ninja build failed"
fi

BUILT_XW="$XW_BUILD/hw/xwayland/Xwayland"
[[ -x "$BUILT_XW" ]] || die "built Xwayland binary not found: $BUILT_XW"
BUILT_XW_SHA="$(sha256_of "$BUILT_XW")"
log "Built bin/Xwayland sha256: $BUILT_XW_SHA"
log "Shipped bin/Xwayland sha256: $EXPECTED_XW_SHA"

# --- assemble payload -------------------------------------------------------
STAGE="$WORK/payload-stage"
SHIPPED_EXTRACT="$WORK/payload-shipped"
if [[ -n "$OUTPUT_ARG" ]]; then
    OUT="$OUTPUT_ARG"
else
    OUT="$WORK/out/$(basename "$PAYLOAD_REL")"
fi
mkdir -p "$(dirname "$OUT")"
rm -rf "$STAGE" "$SHIPPED_EXTRACT"
mkdir -p "$STAGE" "$SHIPPED_EXTRACT"

log "Extracting upstream base payload $BASE_PAYLOAD_NAME"
tar --zstd -xf "$CACHE_DIR/$BASE_PAYLOAD_NAME" -C "$STAGE"
log "Extracting shipped payload as the reference for comparison"
tar --zstd -xf "$PAYLOAD" -C "$SHIPPED_EXTRACT"
GOT_SHIPPED_XW_SHA="$(sha256_of "$SHIPPED_EXTRACT/bin/Xwayland")"
[[ "$GOT_SHIPPED_XW_SHA" == "$EXPECTED_XW_SHA" ]] || die "shipped bin/Xwayland is $GOT_SHIPPED_XW_SHA, expected $EXPECTED_XW_SHA"
install -m 0755 "$BUILT_GS" "$STAGE/bin/gamescope"
install -m 0755 "$BUILT_XW" "$STAGE/bin/Xwayland"

log "Verifying assembled payload tree against the hash list"
PAYLOAD_OK=1
verify_payload_hashes "$STAGE" || PAYLOAD_OK=0
verify_payload_symlinks "$STAGE" || PAYLOAD_OK=0
verify_no_extra_files "$STAGE" || PAYLOAD_OK=0

# --- repack and compare -----------------------------------------------------
log "Repacking payload (mtime=$REPACK_MTIME, zstd -19 -q)"
if ! tar --sort=name --mtime="$REPACK_MTIME" --owner=0 --group=0 --numeric-owner \
        -C "$STAGE" -cf - bin lib share tmp | zstd -19 -q > "$OUT"; then
    die "payload repack failed"
fi

GOT_ARCHIVE_SHA="$(sha256_of "$OUT")"
OUT_SIZE="$(stat -c%s "$OUT")"
echo
echo "Rebuilt payload: $OUT ($OUT_SIZE bytes)"
echo "Rebuilt archive sha256: $GOT_ARCHIVE_SHA"
echo "Shipped archive sha256: $EXPECTED_ARCHIVE_SHA"
if [[ "$GOT_ARCHIVE_SHA" == "$EXPECTED_ARCHIVE_SHA" ]]; then
    log "MATCH: rebuilt payload is byte-for-byte identical to $PAYLOAD_REL"
    exit 0
fi

log "MISMATCH: rebuilt payload hash differs from the shipped payload"
TREE_DIFF=0
if ! python3 - "$STAGE" "$HASH_FILE" "$SHIPPED_EXTRACT" "$BUILT_GS" "$BUILT_XW" <<'PY'
import hashlib
import os
import re
import subprocess
import sys

stage, hashfile, shipped, built_gs, built_xw = sys.argv[1:6]

def sha(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()

expected = {}
for line in open(hashfile, encoding="utf-8"):
    if line.startswith("#") or len(line) < 67:
        continue
    h = line[:64]
    if line[64:66] != "  " or not re.fullmatch(r"[0-9a-f]{64}", h):
        continue
    p = line[66:].rstrip("\n")
    if p.startswith(("app/", "tools/")):
        continue
    expected[p] = h

actual = {}
for root, dirs, files in os.walk(stage):
    for name in files:
        p = os.path.join(root, name)
        if os.path.islink(p):
            continue
        rel = os.path.relpath(p, stage).replace(os.sep, "/")
        actual[rel] = p

diffs = []
for rel in sorted(expected):
    if rel not in actual:
        print("MISSING payload file: %s (expected %s)" % (rel, expected[rel]))
        diffs.append(rel)
        continue
    got = sha(actual[rel])
    if got != expected[rel]:
        exp_path = os.path.join(shipped, rel)
        exp_size = os.path.getsize(exp_path) if os.path.isfile(exp_path) else -1
        print("HASH MISMATCH %s: built %s (%d bytes), expected %s (%d bytes)" %
              (rel, got, os.path.getsize(actual[rel]), expected[rel], exp_size))
        diffs.append(rel)
for rel in sorted(set(actual) - set(expected)):
    print("EXTRA payload file: %s sha256 %s" % (rel, sha(actual[rel])))
    diffs.append(rel)

def manifest(root):
    m = {}
    for cur, dirs, files in os.walk(root):
        for name in dirs:
            p = os.path.join(cur, name)
            rel = os.path.relpath(p, root).replace(os.sep, "/")
            if os.path.islink(p):
                m[rel] = ("symlink", os.readlink(p))
            else:
                m[rel] = ("dir", oct(os.stat(p).st_mode & 0o777))
        for name in files:
            p = os.path.join(cur, name)
            rel = os.path.relpath(p, root).replace(os.sep, "/")
            if os.path.islink(p):
                m[rel] = ("symlink", os.readlink(p))
            else:
                m[rel] = ("file", oct(os.stat(p).st_mode & 0o777))
    return m

sm, em = manifest(stage), manifest(shipped)
for rel in sorted(set(sm) | set(em)):
    if sm.get(rel) != em.get(rel):
        print("TREE MISMATCH %s: built %s, shipped %s" % (rel, sm.get(rel), em.get(rel)))

for rel, shipped_bin, built_bin in (
    ("bin/gamescope", os.path.join(shipped, "bin/gamescope"), built_gs),
    ("bin/Xwayland", os.path.join(shipped, "bin/Xwayland"), built_xw),
):
    if not (os.path.isfile(shipped_bin) and os.path.isfile(built_bin)):
        continue
    a = open(shipped_bin, "rb").read()
    b = open(built_bin, "rb").read()
    if a != b:
        print("%s byte diff: built %d bytes, shipped %d bytes" % (rel, len(b), len(a)))
        n = min(len(a), len(b))
        idx = [i for i in range(n) if a[i] != b[i]]
        if idx:
            print("  %d differing byte(s) in the common prefix; first at offset %d (0x%x), last at %d (0x%x)" %
                  (len(idx), idx[0], idx[0], idx[-1], idx[-1]))
        if len(a) != len(b):
            print("  lengths differ by %d bytes" % (len(b) - len(a)))
        sa = set(re.findall(rb"[\x20-\x7e]{8,}", a))
        sb = set(re.findall(rb"[\x20-\x7e]{8,}", b))
        only_b = sorted(x.decode("ascii", "replace") for x in sb - sa)
        only_a = sorted(x.decode("ascii", "replace") for x in sa - sb)
        if only_b or only_a:
            print("  %d string(s) only in built binary, %d only in shipped binary; examples:" %
                  (len(only_b), len(only_a)))
            for x in only_b[:15]:
                print("    + " + x)
            for x in only_a[:15]:
                print("    - " + x)
        for label, data in (("built", b), ("shipped", a)):
            paths = sorted(set(m.group(0).decode("ascii", "replace")
                               for m in re.finditer(rb"/(?:workspace|tmp|home)/[\x21-\x7e]+", data)))
            print("  %s embedded build-host paths: %d" % (label, len(paths)))
            for x in paths[:12]:
                print("      " + x)
        for label, p in (("shipped", shipped_bin), ("built", built_bin)):
            try:
                out = subprocess.check_output(["readelf", "-p", ".comment", p],
                                              text=True, stderr=subprocess.DEVNULL)
                comments = []
                for line in out.splitlines():
                    if "[" in line:
                        comments.append(re.sub(r"^\s*\[\s*[0-9a-fA-F]+\]\s*", "", line).strip())
                print("  %s .comment: %s" % (label, " | ".join(comments) if comments else "(none)"))
            except Exception:
                pass

sys.exit(1 if diffs or sm != em else 0)
PY
then
    TREE_DIFF=1
fi

if [[ "$PAYLOAD_OK" -eq 1 && "$TREE_DIFF" -eq 0 ]]; then
    echo "All payload file hashes, symlinks and tree metadata match the hash list."
    echo "The archive differs only in the tar/zstd container: the pinned build used GNU tar 1.35"
    echo "with --sort=name --mtime=$REPACK_MTIME --owner=0 --group=0 --numeric-owner and zstd 1.5.5 -19 -q."
    echo "This host: $(tar --version | head -n 1); $(zstd --version 2>&1 | head -n 1)."
else
    echo "Why: bin/gamescope is built from GameNative/gamescope $GS_COMMIT plus patch train 0001-0059,"
    echo "and bin/Xwayland is built from GameNative/xserver $XW_COMMIT plus xserver patch X1"
    echo "(tools/gamescope/patches/xserver/0001-X1-runtime-payload-prefix.patch); a difference there"
    echo "means the source, patches, toolchain, or compile flags differ from the pinned build (compare the"
    echo "byte/string and .comment lines above). Other payload files come from the verified 20261223.1 base"
    echo "payload; a difference there means the base payload or hash list changed."
fi

if [[ "$ALLOW_DIFF" -eq 1 ]]; then
    exit 0
fi
exit 1
