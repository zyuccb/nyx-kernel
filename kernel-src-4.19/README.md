# Nyx Kernel 4.19.325 — chopin 实验移植

> **状态：实验性源码 / CI 构建产物，未刷机、未启动测试。**
> 目标设备：Redmi Note 10 Pro 5G（`chopin` / `M2104K10AC`，MT6893），MIUI 14.0.8.0.TKPCNXM / Android 13，原厂内核 4.14.186。
> 本目录提供 Linux 4.19.325 的整合补丁、参考 defconfig、AnyKernel3 脚本和 GitHub Actions 构建配方；**只构建、不写分区、不做真机测试**。
> 如果设备 bootloader 仍为锁定状态，本包**不能**刷入；先解锁是刷机前提，本仓库不包含解锁或刷写步骤。

## 固定版本与交付物

| 组件 | 固定值 |
|---|---|
| 基座源码 | `froyoandroid/kernel_chopin_mt6893_4.19`，`backported` 分支，commit `191213e926ce2ac7480bf71c43c7d5d459a4c8f7`（Linux 4.19.325） |
| 基座源包 | codeload tar.gz，SHA256 `8a4aadb09342176a628116067f35deb4b72ef8645a1321abe12900123deb2b6a` |
| KSU | `SukiSU-Nova/SukiSU-Nova`，`builtin-new` 分支，commit `5a3ec4145059ed2c4f22c70a16a28a616e104c33` |
| KSU 版本 | `KSU_VERSION=41000`；`KSU_VERSION_FULL=v4.1.0-5a3ec414@builtin-new` |
| KSU 管理器身份 | `com.nyx.manager`，期望 APK 大小 `0x2fc`，期望签名哈希 `7655114327dbfcac06bdf4200d7a65d63a3e4f9c7964b6ffcc880ae3355f8fc9` |
| SUSFS | v2.4.0（`SUSFS_VERSION "v2.4.0"`；4.19 补丁 26 个文件，适配到 froyo 4.19.325） |
| 工具链 | AOSP clang r596125，SHA256 `454685862def8a53d05c4e0e55a0bbd93f2d3f55e51d0f58cc682bc4fbc51d0b` |
| AnyKernel3 | `froyoandroid/AnyKernel3`，commit `1b69e9cc2d7baf7287a8dcf7544ab5506822d7a1` |
| 刷机包 | `Nyx_kernel_chopin_4.19.325_exp_v1.zip` |

本目录文件：

- `nyx-kernel-changes.patch` — 从上述基座到整合树的完整补丁（173 个文件，36,239 行；SHA256 `9bb1223762a61dbcc0f945e8d3277a32c24d8c13f2f18cf1fe0facd71f5e2c53`）。**包含** `drivers/kernelsu/` 的完整 KSU 源码、SUSFS 文件以及全部内核钩子改动。
- `chopin_defconfig` — 打补丁后 `arch/arm64/configs/chopin_defconfig` 的参考副本；实际构建读取的是补丁后的内核树文件。
- `anykernel.sh` — Nyx 定制 AnyKernel3 安装脚本。
- `scripts/check-dtb-labels.py`、`scripts/required-dtb-labels.txt` — 校验 froyo base DTB 对 stock chopin DTBO 的 60 个 fixup 标签闭包。
- `scripts/check-package.py` — 校验最终 zip 的根布局、标记文件、AnyKernel3 脚本参数和禁止项。
- `../.github/workflows/kernel-419-build.yml` — 构建与打包 workflow。

先在干净基座上执行 `git apply --check` 验证补丁，再 `git apply`；项目中的 CI 也按这个顺序执行。补丁生成方式是基座树 `git diff --binary --full-index`，与 froyo 基座逐文件比对一致。

## 整合内容

### SukiSU-Nova

- KSU 源码作为 `drivers/kernelsu/` 进入内核树；`drivers/Kconfig` 增加 `source "drivers/kernelsu/Kconfig"`，`drivers/Makefile` 增加 `obj-$(CONFIG_KSU) += kernelsu/`。
- 版本与身份固定：`KSU_VERSION=41000`、`KSU_VERSION_FULL=v4.1.0-5a3ec414@builtin-new`、`KSU_PACKAGE_NAME=com.nyx.manager`、`KSU_EXPECTED_SIZE=0x2fc`、`KSU_EXPECTED_HASH` 见上表。
- 为了构建可复现，KSU `Makefile` 原来通过 `git` / `curl` 在构建时计算完整版本号的逻辑已移除，改为固定字符串；构建过程不访问 GitHub API。
- KSU 的 LSM hooks 由 KSU 自身注册（`CONFIG_KSU_LSM_SECURITY_HOOKS=y`），没有在 `security/security.c` 重复添加全局 LSM 注册。
- 保留 KSU 的 `selinux_hide` 功能和 **SELinux 隐藏相关逻辑**（包括 `security/selinux/hooks.c` 中 `ksu_selinux_hide_running` 的判定）；没有删除或绕过这些修改。
- 基座钩子集中在内核调用点：`fs/exec.c`、`fs/open.c`、`fs/read_write.c`、`fs/stat.c`、`kernel/reboot.c`、`kernel/sys.c`、`drivers/input/input.c`，以及 KSU 的 Kconfig/Makefile 接入。没有照搬 4.14 的旧 syscall-table 钩子。
- 本目录不包含管理器 APK，本次范围也没有重编管理器。管理器侧身份参数沿用 Nyx 的 `com.nyx.manager` / `41000` / `0x2fc` / 上表哈希；**KSU 与管理器之间没有做真机联调**，APK 的 v2 签名大小/哈希也没有在本地验签。
- 上游 SukiSU-Nova 的 `is_manager_apk` 仍接受若干其他管理器签名（如 dummy.keystore、suksisu2、KOWX712、midori01），`dynamic_sig_fallback` 也可能在 Nyx 未安装时给匹配签名的 APK 加冕；这是上游实现，本次未修改。若后续需要“只认 Nyx”，应在管理器/内核策略层单独收敛。

### SUSFS v2.4.0

- 采用 SUSFS v2.4.0 的 4.19 补丁并适配 froyo 4.19.325；纯 SUSFS 改动，不包含 KSU 驱动或 KSU 的 `ksu_handle_*` 调用点（KSU 调用点由上面的 KSU 钩子补齐）。
- 新增 `fs/susfs.c`、`include/linux/susfs.h`、`include/linux/susfs_def.h`；修改 `fs/*`、`kernel/kallsyms.c`、`kernel/sys.c`、`mm/memory.c`、`security/selinux/*` 等 26 个文件。
- SUSFS 的 SELinux 内部包装（`security/selinux/{avc,hooks,selinuxfs,ss/*}.c`）保留；没有为了编译而剥离。
- SUSFS 的相关开关见 `CONFIG_KSU_SUSFS*` 配置。
- `arch/arm64/configs/vendor/susfs.config` 由 SUSFS 4.19 补丁带入；froyo 的构建流程不读取它，保留它是为了补丁完整性。真正生效的是 `chopin_defconfig` 中的同组选项。

### 配置

在 froyo `chopin_defconfig` 中追加：

- `CONFIG_KSU=y`
- `CONFIG_KSU_LSM_SECURITY_HOOKS=y`
- `CONFIG_KSU_FEATURE_ADBROOT=y`
- `CONFIG_KSU_HEURISTIC_IN_TREE_BUILD=y`
- `CONFIG_KSU_SUSFS=y`
- `CONFIG_KSU_SUSFS_INLINE_HOOK=y`
- `CONFIG_KSU_SUSFS_{SUS_PATH,SUS_MOUNT,SUS_KSTAT}=y`
- `CONFIG_KSU_SUSFS_{SPOOF_UNAME,ENABLE_LOG,HIDE_KSU_SUSFS_SYMBOLS,SPOOF_CMDLINE_OR_BOOTCONFIG,OPEN_REDIRECT,SUS_MAP,PRIORITY_UID_FILTER}=y`

其他配置决定：

- `CONFIG_LOCALVERSION=""`，构建出的 `kernel.release` 是 `4.19.325`。
- 显式保留 `CONFIG_ZRAM=y`。MIUI 的 `/vendor/etc/fstab.enableswap` 使用 `zram0`；验证过 froyo 的实际解析配置已经由 MediaTek Kconfig `select ZRAM`，显式行只是把 MIUI 依赖写明。
- **不需要额外添加 SELinux 配置**：froyo 的 MediaTek Kconfig 已让 `CONFIG_SECURITY=y`、`CONFIG_SECURITY_NETWORK=y`、`CONFIG_SECURITY_SELINUX=y`；KSU 的 `depends on SECURITY_SELINUX` 已满足。
- `CONFIG_KSU_SUSFS_ENABLE_LOG=y` 沿用 4.14 的配置，SUSFS 日志不会关闭；这不是隐身配置。
- 基座的 LTO / CFI / Shadow Call Stack 配置保留（`CONFIG_LTO=y`、`CONFIG_LTO_CLANG=y`、`CONFIG_CFI=y`、`CONFIG_CFI_CLANG=y`、`CONFIG_CFI_CLANG_SHADOW=y`、`CONFIG_SHADOW_CALL_STACK=y`）。CI 通过只能证明编译链接；运行期 CFI/SCS 兼容性未验证。
- KPM 保持关闭：defconfig 显式写入 `# CONFIG_KPM is not set`，低于 5.10 的树里它也不参与编译。

## 启动链与刷机包

- 设备真实启动链：`boot_a` 内含 base DTB，stock `dtbo_a` 是 CHOPIN overlay；`vendor_boot_a` 是 64 MiB 全零、无 header，不参与启动。最终包不包含 `vendor_boot`、`dtbo`、`vbmeta` 镜像。
- base 使用 froyo 构建的 `mediatek/mt6893.dtb`（名为 `dtb` 放在 zip 根），stock DTBO 保持原样，boot 内 stock ramdisk 由 AnyKernel3 保留；只替换 boot 分区的 kernel + base DTB。
- AnyKernel3 脚本只调用 `split_boot` 和 `flash_boot`，**不调用** `write_boot`，不安装模块、不改 stock DTBO/vbmeta。`PATCH_VBMETA_FLAG=auto` 只影响 repack 时 boot 镜像头的 AVB 标志，不写 vbmeta 分区。
- zip 根必须有空文件 `vendor_v3_setup`：froyo 的 `vendor_boot_a` 分区存在，若没有该标记，AnyKernel3 会把根目录 `dtb` 自动搬到 `vendor_boot-files/`，造成“新内核 + stock base DTB”的假成功。脚本用根标记避免了该分支。
- 包内只有 `Image.gz`、`dtb`、`anykernel.sh`、`vendor_v3_setup`、`META-INF/`、`tools/` 等 AnyKernel3 安装所需文件；**没有 `vendor_boot.img`、`dtbo.img`、`vbmeta.img`、`*.ko`**。
- `supported.versions=13`、`device.name1=chopin`、`do.modules=0`。`supported.versions` 由 AnyKernel3 读取系统 `ro.build.version.release`，不是 boot header 的旧 `os_version`。
- `scripts/check-dtb-labels.py` 在 froyo base DTB 上验证 stock chopin overlay 的 60/60 fixup 标签；`scripts/check-package.py` 检查最终 zip 结构。

## MIUI 14 / vendor 模块边界

- `/vendor/lib/modules/` 的 10 个 `.ko` 都是 4.14.186 构建、带 4.14 modversions，**不能**在 4.19 加载；不能通过打包或 `--force` 绕过。最终 zip 不含任何 `.ko`。
- froyo 4.19 树内已内建 8 个对应驱动/组件（BT、connfem、conninfra、FM、GPS、WMT/WiFi 适配、WLAN、FPSGO）；`met.ko` 和 `sla.ko` 没有 4.19 对应实现，属于已知功能缺口（主要是性能监控/网络统计类），预计不是首个阻止启动的因素，但未验证。
- MIUI 启动仍会尝试加载 vendor 的 4.14 `.ko`；`do.modules=0` 只能阻止我们的包安装模块，不能阻止 vendor init 的加载逻辑。相关失败日志属于预期观察项。
- 内建化会改变设备节点/驱动的初始化时机；与 MIUI HAL/固件的实际匹配没有真机验证。

## 构建与检查

workflow 从 froyo 固定 commit 下载源码、校验 SHA256、应用 `nyx-kernel-changes.patch`，使用 AOSP clang r596125 构建 `Image.gz dtbs`，然后校验：

- `out/.config` 中的 KSU/SUSFS/ZRAM 选项和 `CONFIG_LOCALVERSION=""`；
- `out/include/config/kernel.release == 4.19.325`；
- `vmlinux` 内的 KSU 包名与期望哈希字符串；
- 构建日志中的 `KSU_VERSION` 与固定 `KSU_VERSION_FULL`；
- froyo base DTB 对 stock overlay 的 60 个标签；
- AnyKernel3 zip 结构、标记文件和禁止项。

构建产物包含 `Image.gz`、`mt6893.dtb`、`chopin-4.19.config`（解析后的 `.config`）、`build.log`、补丁、脚本、说明、`BUILD_INFO.txt`，以及可选的 `Nyx_kernel_chopin_4.19.325_exp_v1.zip`。`BUILD_INFO.txt` 记录源 commit、SHA、工具链、workflow 运行号和 `boot_tested=no`。

本地复现命令（与 workflow 相同）：

```sh
make O=out ARCH=arm64 CC="ccache clang" LLVM=1 LLVM_IAS=1 \
  CROSS_COMPILE=aarch64-linux-gnu- CROSS_COMPILE_ARM32=arm-linux-gnueabi- \
  KCFLAGS="-Wno-strict-prototypes -Wno-implicit-int" chopin_defconfig
make -j"$(nproc)" O=out ARCH=arm64 CC="ccache clang" LLVM=1 LLVM_IAS=1 \
  CROSS_COMPILE=aarch64-linux-gnu- CROSS_COMPILE_ARM32=arm-linux-gnueabi- \
  KCFLAGS="-Wno-strict-prototypes -Wno-implicit-int" Image.gz dtbs
```

## 已验证与未验证

已做（不涉及刷机）：

- 合并补丁从 froyo 基座的干净树 `git apply --check` 通过，应用后与整合树逐文件一致；
- 用 smoke 构建产物对最终 AnyKernel3 根布局和 `scripts/check-package.py` 做过本地 dry-run（只验证结构，不是最终内核）；
- GitHub Actions 对最终树执行编译/链接、配置、KSU 身份字符串、固定 `KSU_VERSION_FULL`、DTB 标签闭包和 zip 结构检查；结果以 Actions 运行记录和 `BUILD_INFO.txt` 为准。

**未做：** 刷入设备、启动、KSU 管理器验签/联调（真机日志 `Found manager base.apk ... is_manager: 1` / `Crowning manager`）、SUSFS 隐藏效果、LTO/CFI/SCS 运行期验证、MIUI 14 HAL/充电/WiFi/蓝牙/GPS/相机等真机功能测试。这个 4.19 移植不能因为 CI 编译通过就视为可日常使用。

## 许可

- 本项目为 GPL-3.0 分支；基座内核按 Linux 内核的 GPL-2.0 许可分发，SukiSU-Nova 与 SUSFS 保留各自 GPL 许可与版权声明。KSU 源码的 `LICENSE` 在 `drivers/kernelsu/LICENSE`；其余保留原文件头版权声明。
