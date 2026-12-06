#!/bin/bash
# Nyx kernel build script for chopin (Redmi Note 10 Pro)
# toolchain: proton-clang (clang 14) + aarch64-linux-gnu binutils
set -e
cd "$(dirname "$0")/.."

TOOLCHAIN=${TOOLCHAIN:-/root/proton-clang/bin}
export PATH="$TOOLCHAIN:$PATH"

mkdir -p out
cp kernel/nyx_defconfig out/.config

MAKE_COMMON="O=out ARCH=arm64 CC=clang LD=ld.lld AR=llvm-ar NM=llvm-nm \
OBJCOPY=llvm-objcopy OBJDUMP=llvm-objdump STRIP=llvm-strip \
CROSS_COMPILE=aarch64-linux-gnu- CROSS_COMPILE_ARM32=arm-linux-gnueabi-"

make $MAKE_COMMON olddefconfig
make $MAKE_COMMON -j"$(nproc)" Image.gz \
  KSU_EXPECTED_SIZE=764 \
  KSU_EXPECTED_HASH=7655114327dbfcac06bdf4200d7a65d63a3e4f9c7964b6ffcc880ae3355f8fc9 \
  KSU_MANAGER_PACKAGE=com.nyx.manager

ls -l out/arch/arm64/boot/Image.gz
md5sum out/arch/arm64/boot/Image.gz
