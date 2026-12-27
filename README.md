# Nyx

面向 **4.x 内核**（4.4 / 4.9 / 4.14 / 4.19）的自编译 root 方案：内核侧补丁 + 自编译管理器。

首个验证机型：Redmi Note 10 Pro 5G（`chopin` / `M2104K10AC`）/ MT6893 / Android 13 / Linux 4.14.186。Linux 4.19.325 的实验移植见下文。

## 目录

- `kernel/` — 4.14 内核侧源码（并入内核树 `drivers/kernelsu`）
- `manager/` — 管理器源码（Kotlin / Compose，包名 `com.nyx.manager`）
- `kernel-src-4.19/` — Linux 4.19.325 实验移植的整合补丁、参考 defconfig、AnyKernel3 脚本与说明
- `.github/workflows/kernel-419-build.yml` — 4.19 的 GitHub Actions 构建与打包

## 编译内核侧

```sh
# 把 kernel/ 放到内核树根，例如
ln -s ../KernelSU/kernel <kernel-tree>/drivers/kernelsu
# 打开配置
scripts/config --file out/.config -e KSU
make O=out ARCH=arm64 CC=clang ... Image.gz
```

## Linux 4.19.325 实验移植（chopin）

在 froyo `kernel_chopin_mt6893_4.19` 的 4.19.325 基座上接入 SukiSU-Nova（`builtin-new`，commit `5a3ec414`）和 SUSFS v2.4.0，面向保留 MIUI 14 / Android 13 的 boot-only 方案。

- 源码与构建说明：[`kernel-src-4.19/README.md`](kernel-src-4.19/README.md)
- 整合补丁：[`kernel-src-4.19/nyx-kernel-changes.patch`](kernel-src-4.19/nyx-kernel-changes.patch)
- 参考 defconfig：[`kernel-src-4.19/chopin_defconfig`](kernel-src-4.19/chopin_defconfig)
- 构建 workflow：[`.github/workflows/kernel-419-build.yml`](.github/workflows/kernel-419-build.yml)
- 刷机包命名：`Nyx_kernel_chopin_4.19.325_exp_v1.zip`（boot 分区；不含 vendor_boot / dtbo / vbmeta / vendor `.ko`）
- CI 构建记录：[Actions run 52158898350](https://github.com/zyuccb/nyx-kernel/actions/runs/52158898350)（全部步骤通过；仅编译/静态检查/打包，未上机）
- 实验版发布：[kernel-4.19-exp-v1](https://github.com/zyuccb/nyx-kernel/releases/tag/kernel-4.19-exp-v1)（刷机包、完整源码包、补丁、配置与检查脚本）

SUSFS 版本说明：这里用的是 SUSFS **v2.4.0**。v2.4.0 代码取自上游 GitLab [`simonpunk/susfs4ksu`](https://gitlab.com/simonpunk/susfs4ksu) 的 `gki-android12-5.10` @ `784ac9e`；官方 4.19 分支只维护到 v1.5.5，2.x 只维护 GKI，因此 4.19 版本是手工回移植（参考 [qiao 的 4.19 树](https://github.com/qiao-q-bot/kernel_oneplus_sdm845-4.19/commit/3885132c0066709c78a9c9b59d6c0d527b04717a)），只经过编译/静态检查，没有运行验证。

**状态：实验性，未刷机、未启动测试。** 构建/静态校验结果以 GitHub Actions 的运行记录及 `BUILD_INFO.txt` 为准。设备 bootloader 未解锁时不能刷入；不要把这个 4.19 移植当作已验证的日常内核。

已知边界：MIUI 自带的 10 个 4.14.186 vendor `.ko` 不能在 4.19 加载（8 个功能由 froyo 内建，`met` / `sla` 缺失）；基座保留 LTO / CFI / Shadow Call Stack；SUSFS 日志开启；SUSFS 的 `vendor/susfs.config` 片段不参与构建（生效配置为 `chopin_defconfig`）；KSU 管理器未随本次范围重编或联调，上游多签名兼容逻辑仍在，管理器身份未做运行时验证。

## 编译管理器

```sh
cd manager
./gradlew :app:assembleDebug
```

需要 JDK 21、Android SDK 36、build-tools 36.0.0。

## 4.x 兼容

非 GKI 路线，`kernel/` 内已有 3.10~4.19 的版本回退分支；chopin 4.14.186 实测编译通过。4.19.325 使用独立的 `kernel-src-4.19/` 源码交付和 CI 工作流，不改动 4.14 的 `kernel/` 与 `manager/`。

## 许可与来源

本项目为 GPL-3.0 分支，内核部分代码源自 KernelSU 及其分支（GPL-3.0）。保留原始版权声明，见 `kernel/LICENSE`；4.19 移植的组件版本与许可见 `kernel-src-4.19/README.md`。

## 状态

开发中，未在真机长时间验证。4.19.325 为实验移植，CI 编译/静态检查/打包已通过，未刷机、未启动验证。
