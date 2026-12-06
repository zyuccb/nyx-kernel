# Nyx

面向 **4.x 内核**（4.4 / 4.9 / 4.14 / 4.19）的自编译 root 方案：内核侧补丁 + 自编译管理器。

首个验证机型：Redmi Note 10 Pro (chopin) / MT6891Z / Android 13 / Linux 4.14.186。

## 目录

- `kernel/` — 内核侧源码（并入内核树 `drivers/kernelsu`）
- `manager/` — 管理器源码（Kotlin / Compose，包名 `com.nyx.manager`）

## 编译内核侧

```sh
# 把 kernel/ 放到内核树根，例如
ln -s ../KernelSU/kernel <kernel-tree>/drivers/kernelsu
# 打开配置
scripts/config --file out/.config -e KSU
make O=out ARCH=arm64 CC=clang ... Image.gz
```

## 编译管理器

```sh
cd manager
./gradlew :app:assembleDebug
```

需要 JDK 21、Android SDK 36、build-tools 36.0.0。

## 4.x 兼容

非 GKI 路线，`kernel/` 内已有 3.10~4.19 的版本回退分支；chopin 4.14.186 实测编译通过。

## 许可与来源

本项目为 GPL-3.0 分支，内核部分代码源自 KernelSU 及其分支（GPL-3.0）。保留原始版权声明，见 `kernel/LICENSE`。

## 状态

开发中，未在真机长时间验证。
