#!/bin/bash
# NYX kernel build script for chopin (Redmi Note 10 Pro)
#
# Base:   ChopinKernels/android_kernel_chopin_android_T @ 0647a49c9 (Linux 4.14.186)
# Kernel: SukiSU-Nova main @ 4d2be92 (UAPI 7) + SUSFS kernel hooks
# Legacy builtin-new manual hook call sites are compiled out by the workflow overlay.
# Manager identity: official SukiSU-Nova (com.sukisu.nova)
#
# Usage (cwd MUST be the root of the clean Chopin source tree):
#
#   git apply kernel-src/nyx-kernel-changes.patch     # done by CI/manually
#   cp kernel-src/nyx_defconfig out/.config            # optional; script does it
#   TOOLCHAIN=/opt/kf-toolchain/bin ./kernel-src/build.sh
#
# This script ONLY builds.  It never applies the kernel patch.
# Output: out/arch/arm64/boot/Image.gz
set -euo pipefail

ROOT="$(pwd)"

# --- sanity: are we in the patched Chopin source tree? -----------------------
if [ ! -f "$ROOT/Makefile" ] || [ ! -d "$ROOT/arch/arm64" ]; then
    echo "ERROR: run this script from the root of the Chopin kernel source tree" >&2
    exit 1
fi
if [ ! -f "$ROOT/drivers/kernelsu/Kbuild" ] || [ ! -f "$ROOT/drivers/kernelsu/core/init.c" ]; then
    echo "ERROR: drivers/kernelsu/Kbuild or core/init.c missing; apply the NYX patch and KSU main overlay first" >&2
    exit 1
fi
if [ ! -f "$ROOT/fs/susfs.c" ]; then
    echo "ERROR: fs/susfs.c missing; apply kernel-src/nyx-kernel-changes.patch first" >&2
    exit 1
fi
if ! grep -q 'KSU_PACKAGE_NAME := com.sukisu.nova' "$ROOT/drivers/kernelsu/Kbuild"; then
    echo "ERROR: drivers/kernelsu/Kbuild has no official SukiSU-Nova identity; run the KSU main overlay" >&2
    exit 1
fi

# --- KSU main 4.14 compatibility patches --------------------------------------
# Additional 4.14-only source fixes for the overlaid SukiSU-Nova main KSU
# driver are kept as small patches under kernel-src/ (compat-*.patch).
for compat_patch in "$ROOT"/kernel-src/compat-*.patch; do
    [ -f "$compat_patch" ] || continue
    if patch -p1 -N -R --dry-run -s -d "$ROOT" < "$compat_patch" >/dev/null 2>&1; then
        echo "[nyx] compatibility patch already applied: $(basename "$compat_patch")"
    else
        patch -p1 -N -s -d "$ROOT" < "$compat_patch"
        echo "[nyx] applied compatibility patch: $(basename "$compat_patch")"
    fi
done

# --- toolchain ----------------------------------------------------------------
if [ -z "${TOOLCHAIN:-}" ] && [ -x /opt/kf-toolchain/bin/clang ]; then
    TOOLCHAIN=/opt/kf-toolchain/bin
fi
if [ -n "${TOOLCHAIN:-}" ]; then
    [ -x "$TOOLCHAIN/clang" ] || { echo "ERROR: no clang in TOOLCHAIN=$TOOLCHAIN" >&2; exit 1; }
    export PATH="$TOOLCHAIN:$PATH"
fi
command -v clang >/dev/null 2>&1 || { echo "ERROR: clang not found (set TOOLCHAIN to the clang bin dir)" >&2; exit 1; }
command -v ld.lld >/dev/null 2>&1 || { echo "ERROR: ld.lld not found (set TOOLCHAIN to the clang bin dir)" >&2; exit 1; }

# --- config -------------------------------------------------------------------
OUT="${OUT:-out}"
mkdir -p "$OUT"
if [ -f "$OUT/.config" ]; then
    echo "[nyx] using existing $OUT/.config"
else
    [ -f "$ROOT/kernel-src/nyx_defconfig" ] || { echo "ERROR: kernel-src/nyx_defconfig not found" >&2; exit 1; }
    cp -f "$ROOT/kernel-src/nyx_defconfig" "$OUT/.config"
    echo "[nyx] copied kernel-src/nyx_defconfig -> $OUT/.config"
fi

# Cross prefix is required by this 4.14 kernel's clang flags block:
# with CROSS_COMPILE empty the Makefile skips --target=aarch64-linux-gnu and
# clang falls back to the host x86_64 target (asm-offsets.s then fails with
# "register 'sp' unsuitable for global register variables on this target").
CROSS_COMPILE="${CROSS_COMPILE:-aarch64-linux-gnu-}"

MAKE_ARGS=(
    O="$OUT"
    ARCH=arm64
    CC=clang
    CROSS_COMPILE="$CROSS_COMPILE"
    CLANG_TRIPLE=aarch64-linux-gnu-
    LD=ld.lld
    AR=llvm-ar
    NM=llvm-nm
    OBJCOPY=llvm-objcopy
    OBJDUMP=llvm-objdump
    STRIP=llvm-strip
)

# Official SukiSU-Nova manager APK signing certificate (DER) binding.
# These match the defaults in KSU main's Kbuild; passing them here makes the
# build explicit and guards against stale patch state.
#   certificate DER size  : 860 bytes = 0x35c
#   certificate SHA-256   : 947ae944f3de4ed4c21a7e4f7953ecf351bfa2b36239da37a34111ad29993eef
#   manager package name  : com.sukisu.nova
# KSU_VERSION is pinned to 41000; the
# KSU main overlay also pins this value and removes Nova's online version query.
# The kernel-side UAPI version is 7 (needed by current Zygisk Next builds).
KSU_PACKAGE_NAME="${KSU_PACKAGE_NAME:-com.sukisu.nova}"
KSU_EXPECTED_SIZE="${KSU_EXPECTED_SIZE:-0x35c}"
KSU_EXPECTED_HASH="${KSU_EXPECTED_HASH:-947ae944f3de4ed4c21a7e4f7953ecf351bfa2b36239da37a34111ad29993eef}"
KSU_VERSION="${KSU_VERSION:-41000}"

echo "[nyx] clang: $(clang --version | head -n 1)"
echo "[nyx] CROSS_COMPILE=$CROSS_COMPILE CLANG_TRIPLE=aarch64-linux-gnu-"
echo "[nyx] manager identity: package=$KSU_PACKAGE_NAME size=$KSU_EXPECTED_SIZE hash=$KSU_EXPECTED_HASH"
echo "[nyx] KSU_VERSION=$KSU_VERSION"

make "${MAKE_ARGS[@]}" olddefconfig

make "${MAKE_ARGS[@]}" -k -j"${JOBS:-$(nproc)}" CONFIG_NO_ERROR_ON_MISMATCH=y \
    KSU_PACKAGE_NAME="$KSU_PACKAGE_NAME" \
    KSU_EXPECTED_SIZE="$KSU_EXPECTED_SIZE" \
    KSU_EXPECTED_HASH="$KSU_EXPECTED_HASH" \
    KSU_VERSION="$KSU_VERSION" \
    Image.gz

IMG="$OUT/arch/arm64/boot/Image.gz"
[ -s "$IMG" ] || { echo "ERROR: build finished without $IMG" >&2; exit 1; }
ls -l "$IMG"
md5sum "$IMG"
sha256sum "$IMG"
