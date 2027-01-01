#!/usr/bin/env python3
"""Adapt the NYX 4.14 tree to the SukiSU-Nova main KSU.

The old NYX combined patch carried builtin-new manual hook call sites
(execve/faccessat/stat/setresuid/read/input/reboot).  SukiSU-Nova main
hooks those with kprobes/kretprobes and the sys_enter tracepoint instead,
so those legacy call sites must be compiled out while the SUSFS inline
hooks remain active.  The guarded code is kept in the tree for reference
and is selected by an intentionally undefined symbol.

The SukiSU-Nova main KTS build file also computes its version via a
Forgejo API.  Our source is unpacked from a tarball (no git metadata) and
the build runner has no guarantee of reaching that API, so pin the driver
version/manager identity explicitly.
"""
import os
import re
import sys
from pathlib import Path

if len(sys.argv) != 2:
    raise SystemExit("usage: ksu-main-fixup.py <kernel-source-root>")

root = Path(sys.argv[1]).resolve()
commit = os.environ.get("KSU_SRC_COMMIT", "4d2be92086794b33afad813e7e032dab99a97623")
version = os.environ.get("KSU_VERSION", "41000")
version_full = os.environ.get("KSU_VERSION_FULL", f"v4.1.0-{commit[:8]}@main")
package = os.environ.get("KSU_PACKAGE_NAME", "com.nyx.manager")
expected_size = os.environ.get("KSU_EXPECTED_SIZE", "0x2fc")
expected_hash = os.environ.get(
    "KSU_EXPECTED_HASH",
    "7655114327dbfcac06bdf4200d7a65d63a3e4f9c7964b6ffcc880ae3355f8fc9",
)
legacy = "CONFIG_KSU_LEGACY_MANUAL_HOOKS"


def fail(message):
    raise SystemExit(f"KSU-main fixup: {message}")


def disable_blanket_guards(relpath):
    """Disable every exact CONFIG_KSU_SUSFS guard in a legacy-hook file."""
    path = root / relpath
    if not path.is_file():
        fail(f"missing {relpath}")
    text = path.read_text(encoding="utf-8")
    new_text, count = re.subn(
        r"CONFIG_KSU_SUSFS(?!_[A-Za-z0-9_])", legacy, text
    )
    if count == 0:
        fail(f"no CONFIG_KSU_SUSFS guards found in {relpath}")
    path.write_text(new_text, encoding="utf-8")
    print(f"{relpath}: compiled out {count} legacy manual-hook guard(s)")


# These files only use CONFIG_KSU_SUSFS to guard builtin-new manual hooks.
# Keep the code present but compile it out: SukiSU-Nova main does these via
# runtime kprobes/tracepoints.
for relpath in (
    "drivers/input/input.c",
    "fs/exec.c",
    "fs/open.c",
    "fs/read_write.c",
    "kernel/reboot.c",
    "kernel/sys.c",
):
    disable_blanket_guards(relpath)

# fs/stat.c also contains real SUSFS kstat guards under
# CONFIG_KSU_SUSFS_SUS_KSTAT, plus an include block used by that code.
# Only disable the three legacy KSU manual-hook blocks here.
stat_path = root / "fs/stat.c"
if not stat_path.is_file():
    fail("missing fs/stat.c")
stat = stat_path.read_text(encoding="utf-8")
stat_patterns = [
    (
        r"#ifdef CONFIG_KSU_SUSFS(\s+if \(static_branch_unlikely\(&ksu_is_init_rc_hook_enabled\)\))",
        "vfs_statx_fd init_rc hook",
    ),
    (
        r"#ifdef CONFIG_KSU_SUSFS(\s+struct filename \*fname = NULL;\s*\n#endif)",
        "vfs_statx fname declaration",
    ),
    (
        r"#ifdef CONFIG_KSU_SUSFS(\s+fname = getname_flags)",
        "vfs_statx legacy sucompat block",
    ),
]
for pattern, label in stat_patterns:
    stat, count = re.subn(
        pattern,
        "#ifdef " + legacy + r"\1",
        stat,
        count=1,
    )
    if count != 1:
        fail(f"fs/stat.c pattern failed ({label}); count={count}")
stat_path.write_text(stat, encoding="utf-8")
remaining = len(re.findall(r"CONFIG_KSU_SUSFS(?!_[A-Za-z0-9_])", stat))
print(f"fs/stat.c: compiled out 3 legacy manual-hook block(s); kept include guard(s): {remaining}")

# 2. Pin the KSU version/identity and remove the Forgejo/git version queries.
kbuild_path = root / "drivers/kernelsu/Kbuild"
if not kbuild_path.is_file():
    fail("missing drivers/kernelsu/Kbuild")
kbuild = kbuild_path.read_text(encoding="utf-8")
kbuild_lines = kbuild.splitlines(keepends=True)
start = next(
    (i for i, line in enumerate(kbuild_lines) if line.startswith("RELEASE_API_BASE :=")),
    None,
)
print_line = next(
    (
        i
        for i, line in enumerate(kbuild_lines)
        if "$(info -- $(REPO_NAME) version:" in line
    ),
    None,
)
if start is None or print_line is None or print_line <= start:
    fail("unexpected KSU Kbuild version block")
new_block = [
    "# Pinned by the NYX kernel build: (source tarball has no git metadata\n",
    "# and the Forgejo API may not be reachable from the runner).\n",
    f"KSU_VERSION      := {version}\n",
    f"KSU_VERSION_FULL := {version_full}\n",
    kbuild_lines[print_line],
]
kbuild = "".join(kbuild_lines[:start] + new_block + kbuild_lines[print_line + 1 :])
kbuild, n_pkg = re.subn(
    r"KSU_PACKAGE_NAME \?= com\.sukisu\.nova(?:\.pr)?",
    f"KSU_PACKAGE_NAME := {package}",
    kbuild,
)
kbuild, n_size = re.subn(
    r"KSU_EXPECTED_SIZE \?= 0x[0-9a-fA-F]+",
    f"KSU_EXPECTED_SIZE := {expected_size}",
    kbuild,
)
kbuild, n_hash = re.subn(
    r"KSU_EXPECTED_HASH \?= [0-9a-fA-F]+",
    f"KSU_EXPECTED_HASH := {expected_hash}",
    kbuild,
)
if (n_pkg, n_size, n_hash) != (2, 1, 1):
    fail(
        "unexpected manager identity assignments in Kbuild: "
        f"package={n_pkg} size={n_size} hash={n_hash}"
    )
kbuild_path.write_text(kbuild, encoding="utf-8")
print(
    f"KSU identity pinned: version={version} package={package} "
    f"size={expected_size} full={version_full}"
)

# 3. Keep the SUSFS Kconfig menu (main no longer carries it) so the NYX
#    kernel-side susfs code and config survive olddefconfig.
kconfig_path = root / "drivers/kernelsu/Kconfig"
if not kconfig_path.is_file():
    fail("missing drivers/kernelsu/Kconfig")
kconfig = kconfig_path.read_text(encoding="utf-8")
if 'menu "KernelSU - SUSFS"' not in kconfig:
    fragment_path = Path(__file__).with_name("ksu-susfs-kconfig.txt")
    if not fragment_path.is_file():
        fail("missing ksu-susfs-kconfig.txt next to this script")
    fragment = fragment_path.read_text(encoding="utf-8").rstrip() + "\n"
    idx = kconfig.rfind("endmenu")
    if idx < 0:
        fail("KSU Kconfig has no endmenu")
    kconfig = kconfig[:idx] + "\n" + fragment + "\n" + kconfig[idx:]
    kconfig_path.write_text(kconfig, encoding="utf-8")
    print("injected SUSFS Kconfig menu")
else:
    print("SUSFS Kconfig menu already present")

# 4. 4.14 compatibility shims required by the current SukiSU-Nova main tree.
#
# main assumes syscall_fn_t exists on arm64 (it is only typedef'd for x86_64
# and riscv in hook/syscall_hook.h) and assumes a kernel that has
# MODULE_IMPORT_NS (added in 5.0+) even when built in.  4.14 has neither.
syshook_path = root / "drivers/kernelsu/hook/syscall_hook.h"
if syshook_path.is_file():
    syshook = syshook_path.read_text(encoding="utf-8")
    if "#elif defined(__aarch64__)" not in syshook:
        marker_riscv = "#elif defined(__riscv)\n"
        if marker_riscv not in syshook:
            fail("unexpected syscall_hook.h architecture branches")
        syshook = syshook.replace(
            marker_riscv,
            "#elif defined(__aarch64__)\n"
            "typedef long (*syscall_fn_t)(const struct pt_regs *);\n"
            + marker_riscv,
            1,
        )
        syshook_path.write_text(syshook, encoding="utf-8")
        print("added 4.14 arm64 syscall_fn_t compatibility typedef")
else:
    fail("missing drivers/kernelsu/hook/syscall_hook.h")

init_path = root / "drivers/kernelsu/core/init.c"
if init_path.is_file():
    init_source = init_path.read_text(encoding="utf-8")
    if "#ifndef MODULE_IMPORT_NS" not in init_source:
        marker_import = (
            "#if LINUX_VERSION_CODE >= KERNEL_VERSION(6, 13, 0)\n"
            "MODULE_IMPORT_NS(\""
        )
        if marker_import not in init_source:
            fail("unexpected MODULE_IMPORT_NS block in core/init.c")
        init_source = init_source.replace(
            marker_import,
            "#ifndef MODULE_IMPORT_NS\n"
            "#define MODULE_IMPORT_NS(ns)\n"
            "#endif\n\n"
            + marker_import,
            1,
        )
        init_path.write_text(init_source, encoding="utf-8")
        print("added MODULE_IMPORT_NS fallback for pre-5.0 kernels")
else:
    fail("missing drivers/kernelsu/core/init.c")

uapi_path = root / "drivers/kernelsu/include/uapi/supercall.h"
if uapi_path.is_file():
    uapi_text = uapi_path.read_text(encoding="utf-8", errors="replace")
    m = re.search(r"KERNEL_SU_UAPI_VERSION\s*(?:=|:)\s*([0-9]+)", uapi_text)
    if m:
        print(f"KSU UAPI version: {m.group(1)}")

print(f"KSU-main fixup complete for commit {commit}")
