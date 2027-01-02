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
import shutil
import sys
from pathlib import Path

if len(sys.argv) != 2:
    raise SystemExit("usage: ksu-main-fixup.py <kernel-source-root>")

root = Path(sys.argv[1]).resolve()
commit = os.environ.get("KSU_SRC_COMMIT", "4d2be92086794b33afad813e7e032dab99a97623")
version = os.environ.get("KSU_VERSION", "41000")
version_full = os.environ.get("KSU_VERSION_FULL", f"v4.1.0-{commit[:8]}@main")
package = os.environ.get("KSU_PACKAGE_NAME", "com.sukisu.nova")
expected_size = os.environ.get("KSU_EXPECTED_SIZE", "0x35c")
expected_hash = os.environ.get(
    "KSU_EXPECTED_HASH",
    "947ae944f3de4ed4c21a7e4f7953ecf351bfa2b36239da37a34111ad29993eef",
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

# 2b. Link in the SUSFS <-> SELinux helper block that builtin-new carried.
if "kernelsu-objs += selinux/susfs_compat.o" not in kbuild:
    obj_anchor = "kernelsu-objs += selinux/selinux.o\n"
    if obj_anchor not in kbuild:
        fail("unexpected KSU Kbuild selinux objects")
    kbuild = kbuild.replace(
        obj_anchor, obj_anchor + "kernelsu-objs += selinux/susfs_compat.o\n", 1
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

# 3a. Restore the SUSFS SELinux SID helpers (the VFS hooks and fs/susfs.c
#     expect these symbols from the old builtin-new SELinux implementation).
selinux_h_path = root / "drivers/kernelsu/selinux/selinux.h"
if not selinux_h_path.is_file():
    fail("missing drivers/kernelsu/selinux/selinux.h")
selinux_h = selinux_h_path.read_text(encoding="utf-8")
selinux_h_decls = r"""
#ifdef CONFIG_KSU_SUSFS
extern u32 susfs_ksu_sid;
extern u32 susfs_init_sid;
extern u32 susfs_zygote_sid;
extern u32 susfs_zygote_next_sid;
extern u32 susfs_priv_app_sid;

bool susfs_is_sid_equal(const struct cred *cred, u32 sid2);
u32 susfs_get_sid_from_name(const char *secctx_name);
u32 susfs_get_current_sid(void);
void susfs_set_batch_sid(void);
bool susfs_is_current_zygote_domain(void);
bool susfs_is_current_zygote_next_domain(void);
bool susfs_is_current_ksu_domain(void);
bool susfs_is_current_init_domain(void);
#endif
"""
if "susfs_is_current_ksu_domain" not in selinux_h:
    anchor_h = "extern u32 ksu_file_sid;\n"
    if anchor_h not in selinux_h:
        fail("unexpected selinux.h anchor")
    selinux_h = selinux_h.replace(
        anchor_h, selinux_h_decls + "\n" + anchor_h, 1
    )
    selinux_h_path.write_text(selinux_h, encoding="utf-8")
    print("declared SUSFS SELinux helpers in selinux.h")
else:
    print("SUSFS SELinux declarations already present")

selinux_c_path = root / "drivers/kernelsu/selinux/selinux.c"
if not selinux_c_path.is_file():
    fail("missing drivers/kernelsu/selinux/selinux.c")
selinux_c = selinux_c_path.read_text(encoding="utf-8")
cache_tail = (
    '    } else {\n'
    '        pr_info("Cached ksu_file SID: %u\\n", ksu_file_sid);\n'
    '    }\n'
    '}\n'
)
cache_repl = (
    '    } else {\n'
    '        pr_info("Cached ksu_file SID: %u\\n", ksu_file_sid);\n'
    '    }\n'
    '#ifdef CONFIG_KSU_SUSFS\n'
    '    susfs_set_batch_sid();\n'
    '#endif\n'
    '}\n'
)
if "susfs_set_batch_sid();" not in selinux_c:
    if cache_tail not in selinux_c:
        fail("unexpected cache_sid tail in selinux.c")
    selinux_c = selinux_c.replace(cache_tail, cache_repl, 1)
    selinux_c_path.write_text(selinux_c, encoding="utf-8")
    print("refreshed SUSFS SIDs in cache_sid()")
else:
    print("SUSFS SID refresh already present in selinux.c")

rules_c_path = root / "drivers/kernelsu/selinux/rules.c"
if not rules_c_path.is_file():
    fail("missing drivers/kernelsu/selinux/rules.c")
rules_c = rules_c_path.read_text(encoding="utf-8")
if "susfs_set_batch_sid();" not in rules_c:
    anchor_r = "    selinux_xfrm_notify_policyload();\n"
    if anchor_r not in rules_c:
        fail("unexpected reset_avc_cache anchor in rules.c")
    rules_c = rules_c.replace(
        anchor_r,
        anchor_r
        + "#ifdef CONFIG_KSU_SUSFS\n"
        + "    susfs_set_batch_sid();\n"
        + "#endif\n",
        1,
    )
    rules_c_path.write_text(rules_c, encoding="utf-8")
    print("refreshed SUSFS SIDs after SELinux policy reload")
else:
    print("SUSFS SID refresh already present in rules.c")

# 3a2. seccomp_cache.h accidentally shares kernel_compat.h's include guard.
#     Because the 4.14 build force-includes kernel_compat.h, that would hide
#     ksu_seccomp_allow_cache() from setuid_hook.c.  Give it its own guard.
seccomp_h_path = root / "drivers/kernelsu/infra/seccomp_cache.h"
if not seccomp_h_path.is_file():
    fail("missing drivers/kernelsu/infra/seccomp_cache.h")
seccomp_h = seccomp_h_path.read_text(encoding="utf-8")
if "__KSU_H_KERNEL_COMPAT" in seccomp_h:
    seccomp_h = seccomp_h.replace(
        "__KSU_H_KERNEL_COMPAT", "__KSU_H_SECCOMP_CACHE"
    )
    seccomp_h_path.write_text(seccomp_h, encoding="utf-8")
    print("fixed seccomp_cache.h include guard conflict")
else:
    print("seccomp_cache.h include guard already fixed")

# 3b. Materialize 4.14 compatibility helpers in the KSU header and force
#     include it for every KSU kernel object.  SukiSU-Nova main is written for
#     kernels with the 5.x nofault/maccess helpers and LSM helpers; the NYX
#     4.14 kernel has none of those.  This mirrors the working builtin-new
#     compat layer but avoids its user_arg_ptr / KPM / old-KSU pieces.
compat_path = root / "drivers/kernelsu/kernel_compat.h"
if not compat_path.is_file():
    fail("missing drivers/kernelsu/kernel_compat.h")
compat = compat_path.read_text(encoding="utf-8")
compat_block = r"""
/* ---- NYX 4.14 compatibility backports for SukiSU-Nova main ---- */
#include <linux/compat.h>
#include <linux/cred.h>
#include <linux/dcache.h>
#include <linux/limits.h>
#include <linux/mount.h>
#include <linux/slab.h>
#include <linux/string.h>
#include <linux/uaccess.h>

#if LINUX_VERSION_CODE < KERNEL_VERSION(5, 0, 0)
#ifndef __pte_to_phys
#define __pte_to_phys(pte) __pfn_to_phys(pte_pfn(pte))
#endif
#ifndef __flush_icache_range
#define __flush_icache_range(start, end) flush_icache_range(start, end)
#endif
#endif

#if LINUX_VERSION_CODE < KERNEL_VERSION(4, 18, 0)
#define kvcalloc(n, size, flags) ({ kvmalloc_array((n), (size), (flags) | __GFP_ZERO); })
#endif

#if LINUX_VERSION_CODE < KERNEL_VERSION(5, 2, 0) && !defined(strscpy_pad)
static ssize_t ksu_strscpy_pad(char *dest, const char *src, size_t count)
{
	ssize_t written = strscpy(dest, src, count);
	if (written < 0 || written == count - 1)
		return written;
	memset(dest + written + 1, 0, count - written - 1);
	return written;
}
#define strscpy_pad ksu_strscpy_pad
#endif

#if LINUX_VERSION_CODE < KERNEL_VERSION(5, 7, 0) && !defined(TWA_RESUME)
#define TWA_RESUME 1
#endif

#if LINUX_VERSION_CODE < KERNEL_VERSION(4, 16, 0) && !defined(__poll_t)
#define __poll_t unsigned __bitwise
#endif

#if LINUX_VERSION_CODE < KERNEL_VERSION(5, 1, 0) && !defined(CONFIG_LSM)
#ifndef selinux_inode
#define selinux_inode(inode) ((inode)->i_security)
#endif
#ifndef selinux_cred
#define selinux_cred(cred) ((cred)->security)
#endif
#endif

#if LINUX_VERSION_CODE < KERNEL_VERSION(4, 15, 0)
__weak void groups_sort(struct group_info *group_info) { }
#endif

#ifndef in_compat_syscall
#define in_compat_syscall() is_compat_task()
#endif

#ifndef untagged_addr
#ifdef CONFIG_ARM64
static __always_inline __s64 ksu_sign_extend64(__u64 value, int index)
{
	__u8 shift = 63 - index;
	return (__s64)(value << shift) >> shift;
}
#define untagged_addr(addr) ksu_sign_extend64((__u64)addr, 55)
#else
#define untagged_addr(addr) (addr)
#endif
#endif

#if LINUX_VERSION_CODE < KERNEL_VERSION(5, 8, 0)
__weak long copy_from_kernel_nofault(void *dst, const void *src, size_t size)
{
	mm_segment_t old_fs = get_fs();
	set_fs(KERNEL_DS);
	pagefault_disable();
	long ret = __copy_from_user_inatomic(dst,
		(__force const void __user *)src, size);
	pagefault_enable();
	set_fs(old_fs);
	return ret ? -EFAULT : 0;
}

__weak long copy_to_kernel_nofault(void *dst, const void *src, size_t size)
{
	mm_segment_t old_fs = get_fs();
	set_fs(KERNEL_DS);
	pagefault_disable();
	long ret = __copy_to_user_inatomic((__force void __user *)dst, src, size);
	pagefault_enable();
	set_fs(old_fs);
	return ret ? -EFAULT : 0;
}

__weak long strncpy_from_user_nofault(char *dst, const void __user *unsafe_addr,
				      long count)
{
	mm_segment_t old_fs = get_fs();
	long ret;

	if (unlikely(count <= 0))
		return 0;

	set_fs(USER_DS);
	pagefault_disable();
	ret = strncpy_from_user(dst, unsafe_addr, count);
	pagefault_enable();
	set_fs(old_fs);

	if (ret >= count) {
		ret = count;
		dst[ret - 1] = '\0';
	} else if (ret > 0) {
		ret++;
	}
	return ret;
}

static __always_inline long ksu_copy_from_user_nofault(void *dst,
		const void __user *src, size_t size)
{
	mm_segment_t old_fs = get_fs();
	set_fs(USER_DS);
	pagefault_disable();
	long ret = __copy_from_user_inatomic(dst, src, size);
	pagefault_enable();
	set_fs(old_fs);
	return ret ? -EFAULT : 0;
}
#define copy_from_user_nofault ksu_copy_from_user_nofault

static __always_inline long ksu_copy_to_user_nofault(void __user *dst,
		const void *src, size_t size)
{
	mm_segment_t old_fs = get_fs();
	set_fs(USER_DS);
	pagefault_disable();
	long ret = __copy_to_user_inatomic(dst, src, size);
	pagefault_enable();
	set_fs(old_fs);
	return ret ? -EFAULT : 0;
}
#define copy_to_user_nofault ksu_copy_to_user_nofault
#endif

#if LINUX_VERSION_CODE < KERNEL_VERSION(5, 9, 0)
extern long do_mount(const char *, const char __user *, const char *,
		     unsigned long, void *);
__weak int path_mount(const char *dev_name, struct path *path,
		      const char *type_page, unsigned long flags, void *data_page)
{
	char *buf = kmalloc(PATH_MAX, GFP_KERNEL);
	char *realpath;
	long ret;

	if (!buf)
		return -ENOMEM;

	realpath = d_path(path, buf, PATH_MAX);
	if (IS_ERR(realpath) || realpath == buf) {
		kfree(buf);
		return -ENOENT;
	}

	mm_segment_t old_fs = get_fs();
	set_fs(KERNEL_DS);
	ret = do_mount(dev_name, (const char __user *)realpath, type_page,
		       flags, data_page);
	set_fs(old_fs);
	kfree(buf);
	return ret;
}
#endif
"""
if "NYX 4.14 compatibility backports" not in compat:
    marker_compat = "/*\n * ksu_copy_from_user_retry"
    if marker_compat not in compat:
        fail("unexpected kernel_compat.h layout")
    compat = compat.replace(marker_compat, compat_block + "\n" + marker_compat, 1)
    compat_path.write_text(compat, encoding="utf-8")
    print("added 4.14 compatibility helpers to kernel_compat.h")
else:
    print("4.14 compatibility helpers already present")

# Force include for every kernel object in drivers/kernelsu (the preinit
# runner uses its own KSU_RUNNER_CFLAGS and is intentionally unaffected).
if "-include $(KSU_KERNEL_DIR)/kernel_compat.h" not in kbuild:
    include_anchor = "ccflags-y += -I$(KSU_KERNEL_DIR) -I$(KSU_KERNEL_DIR)/include\n"
    if include_anchor not in kbuild:
        fail("unexpected KSU Kbuild include flags")
    kbuild = kbuild.replace(
        include_anchor,
        include_anchor
        + "# NYX 4.14: make the nofault/LSM compat helpers visible everywhere.\n"
        + "ccflags-y += -include $(KSU_KERNEL_DIR)/kernel_compat.h\n",
        1,
    )
    kbuild_path.write_text(kbuild, encoding="utf-8")
    print("force-included kernel_compat.h in KSU Kbuild")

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

# 4.14 LSM hooks still use list_head, while SukiSU-Nova main assumes the
# hlist_head layout used by 5.x+. Replace only this file with a 4.14-compatible
# variant that patches entries already registered by SELinux.
lsm_src = Path(__file__).with_name("lsm_hook_4.14.c")
lsm_dst = root / "drivers/kernelsu/hook/lsm_hook.c"
if not lsm_src.is_file():
    fail("missing lsm_hook_4.14.c next to this script")
if not lsm_dst.is_file():
    fail("missing drivers/kernelsu/hook/lsm_hook.c")
shutil.copyfile(lsm_src, lsm_dst)
print("installed 4.14 list_head LSM hook compatibility layer")

susfs_compat_src = Path(__file__).with_name("susfs_selinux_compat.c")
susfs_compat_dst = root / "drivers/kernelsu/selinux/susfs_compat.c"
if not susfs_compat_src.is_file():
    fail("missing susfs_selinux_compat.c next to this script")
if not susfs_compat_dst.parent.is_dir():
    fail("missing drivers/kernelsu/selinux directory")
shutil.copyfile(susfs_compat_src, susfs_compat_dst)
print("installed SUSFS SELinux helper compatibility file")

fw_src = Path(__file__).with_name("file_wrapper_4.14.c")
fw_dst = root / "drivers/kernelsu/infra/file_wrapper.c"
if not fw_src.is_file():
    fail("missing file_wrapper_4.14.c next to this script")
if not fw_dst.is_file():
    fail("missing drivers/kernelsu/infra/file_wrapper.c")
shutil.copyfile(fw_src, fw_dst)
print("installed 4.14 file_operations wrapper compatibility layer")

uapi_path = root / "drivers/kernelsu/include/uapi/supercall.h"
if uapi_path.is_file():
    uapi_text = uapi_path.read_text(encoding="utf-8", errors="replace")
    m = re.search(r"KERNEL_SU_UAPI_VERSION\s*(?:=|:)\s*([0-9]+)", uapi_text)
    if m:
        print(f"KSU UAPI version: {m.group(1)}")

print(f"KSU-main fixup complete for commit {commit}")
