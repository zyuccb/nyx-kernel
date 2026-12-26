# Nyx 内核源码（chopin / Redmi Note 10 Pro）

本目录是 Nyx 内核相对上游的全部改动与可复现构建文件，遵循 GPL-3.0。

## 上游

- 内核基准：https://github.com/ChopinKernels/android_kernel_chopin_android_T
  - 分支：`T`
  - 基准 commit：`0647a49c9`（Linux 4.14.186）
- KernelSU 基座：**SukiSU-Nova builtin-new @ `5a3ec414`**（含 SUSFS 内联钩子）
- 管理器：Nyx `v1.0.5-nyx`（`com.nyx.manager`），源码在 `manager/`

## 文件

| 文件 | 说明 |
|---|---|
| `nyx-kernel-changes.patch` | 相对基准 commit 的完整改动（SukiSU-Nova builtin-new + SUSFS + NYX 身份绑定 + Chopin 编译兼容）；单文件、一次 `git apply` 即可 |
| `nyx_defconfig` | 实际使用的 `.config`，含 `CONFIG_KSU=y` 与 11 项 SUSFS 开关 |
| `build.sh` | 构建脚本（**只构建，不应用补丁**） |

## 应用顺序

`nyx-kernel-changes.patch` 已是合并后的单文件补丁，无需分步应用。补丁内部按以下顺序组织（各文件集合互不重叠，因此整体可一次 `git apply`）：

1. 旧 NYX 补丁中与 KernelSU/SUSFS 无关的基础编译修正（146 个文件中的 145 个；旧 `kernel/kallsyms.c` 运行时过滤已弃用）
2. `hxchipset/Kconfig` 修复
3. SukiSU-Nova builtin-new @ `5a3ec414` 驱动源码（139 个文件，到 `drivers/kernelsu/`）与 `drivers/{Makefile,Kconfig}` 接入
4. SUSFS + inline hooks（27 个文件）
5. Chopin/clang 环境适配（`hwconf_manager.c` 原型、`gen_kheaders.sh` 的 cpio 路径、`blk-crypto` 的 inline 修正）

## 构建

在**已应用补丁**的干净 Chopin 源码树根目录执行（`kernel-src/` 需已拷入源码树）：

```bash
git apply kernel-src/nyx-kernel-changes.patch
cp kernel-src/nyx_defconfig out/.config
TOOLCHAIN=/opt/kf-toolchain/bin ./kernel-src/build.sh
```

`build.sh` 不会再次应用补丁；`TOOLCHAIN` 可指向任意 clang 13 工具链目录（默认 `/opt/kf-toolchain/bin`），产物为 `out/arch/arm64/boot/Image.gz`。

> 该 4.14 内核的 `Makefile` 只有在 `CROSS_COMPILE` 非空时才会给 clang 追加 `--target=aarch64-linux-gnu`。`build.sh` 已传入 `CROSS_COMPILE=aarch64-linux-gnu-`；若编译在 `asm-offsets.s` 报 `register 'sp' unsuitable for global register variables on this target`，说明 clang 回退到了 x86_64 目标，请检查 `CROSS_COMPILE` 或交叉 binutils 安装。

构建身份通过驱动 Makefile 默认值写入，`build.sh` 同时显式传入同名变量：

- `KSU_PACKAGE_NAME=com.nyx.manager`
- `KSU_EXPECTED_SIZE=0x2fc`（764 字节，管理器签名证书 DER 长度）
- `KSU_EXPECTED_HASH=7655114327dbfcac06bdf4200d7a65d63a3e4f9c7964b6ffcc880ae3355f8fc9`
- `KSU_VERSION=41000`（Nova 默认在联网时按 GitHub commit 数算得 `30201`，低于 Nyx 管理器 `v1.0.5` 要求的 `32377`，故固定为 `41000`；这是 Nova 上游无网络时的 fallback 值）

若绕过 `build.sh` 直接 `make`，请传入同样的变量：

```bash
make O=out ARCH=arm64 CC=clang CROSS_COMPILE=aarch64-linux-gnu- CLANG_TRIPLE=aarch64-linux-gnu- \
  LD=ld.lld AR=llvm-ar NM=llvm-nm OBJCOPY=llvm-objcopy OBJDUMP=llvm-objdump STRIP=llvm-strip \
  CONFIG_NO_ERROR_ON_MISMATCH=y \
  KSU_PACKAGE_NAME=com.nyx.manager \
  KSU_EXPECTED_SIZE=0x2fc \
  KSU_EXPECTED_HASH=7655114327dbfcac06bdf4200d7a65d63a3e4f9c7964b6ffcc880ae3355f8fc9 \
  KSU_VERSION=41000 Image.gz
```

> 旧的 `KSU_MANAGER_PACKAGE` 变量对 Nova 基座**不生效**；Nova 使用 `KSU_PACKAGE_NAME`。

管理器签名绑定：证书 SHA-256 `7655114…f8fc9`，包名 `com.nyx.manager`。

## 验证状态

当前基座切换已完成补丁应用验证与配置静态核对；云编译/真机结果以仓库 Actions 与 Release 为准。
