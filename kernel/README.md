# Nyx 内核源码（chopin / Redmi Note 10 Pro）

本目录是 Nyx 内核相对上游的全部改动与可复现构建文件，遵循 GPL-3.0。

## 上游

- 仓库：https://github.com/ChopinKernels/android_kernel_chopin_android_T
- 分支：`T`
- 基准 commit：`0647a49c9`

## 文件

| 文件 | 说明 |
|---|---|
| `nyx-kernel-changes.patch` | 相对基准 commit 的完整改动（KernelSU + SUSFS + 编译兼容） |
| `nyx_defconfig` | 实际使用的 `.config`，含 `CONFIG_KSU=y` 与 11 项 SUSFS 开关 |
| `build.sh` | 构建脚本 |

## 完整源码包

release 里的 `nyx-kernel-src.tar.gz` 是打好补丁、带 `.config` 的完整源码树，解开即可构建：

```
sha256: b8cab481d20a0e453b5f89def0cd6813e1d0ba65c4198feaf5711eb92d0a0b99
size:   383,803,545 bytes
```

## 构建

```bash
TOOLCHAIN=/path/to/proton-clang/bin ./kernel/build.sh
```

产物：

```
out/arch/arm64/boot/Image.gz
```

已发布版本的校验值：

```
md5 4cbf5f7a7b13823e35794445dc47b900
```

管理器签名绑定：证书 SHA-256 `7655114…f8fc9`，包名 `com.nyx.manager`。
